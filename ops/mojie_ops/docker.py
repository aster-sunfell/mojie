"""Compose environments, application health checks and the maintenance gateway."""

import copy
import json
import os
import re
import shutil
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

from . import backup, database, storage
from .common import atomic_write, execute, read_json, write_json
from .release import DIGEST, SERVICES, release_id


def compose_command(compose_file, env_file, project=None) -> list[str]:
    command = ["docker", "compose", "--env-file", str(env_file), "-f", str(compose_file)]
    if project is not None:
        command.extend(["-p", project])
    return command


def resolve_config(command: list[str], env=None) -> dict:
    return json.loads(execute([*command, "config", "--format", "json"], env=env).stdout)


def validate_initial_storage(resolved, project):
    volumes = resolved.get("volumes", {})
    if set(volumes) != {"mojie_pgdata", "mojie_objects"}:
        raise RuntimeError("Initial environment must use the two default data volumes")
    for name, volume in volumes.items():
        if (
            volume.get("external")
            or volume.get("driver_opts")
            or volume.get("driver", "local") != "local"
            or volume.get("name", project + "_" + name) != project + "_" + name
        ):
            raise RuntimeError("Initial environment must use independent default local volumes")
    for service, destination, volume in (
        ("postgres", "/var/lib/postgresql", "mojie_pgdata"),
        ("seaweedfs", "/data", "mojie_objects"),
    ):
        mounts = [
            v
            for v in resolved["services"][service].get("volumes", [])
            if v["target"] == destination
        ]
        if (
            len(mounts) != 1
            or mounts[0].get("type") != "volume"
            or mounts[0].get("source") != volume
        ):
            raise RuntimeError("Initial environment has an unsupported data mount")


def http_json(port, path):
    with urllib.request.urlopen(f"http://127.0.0.1:{port}{path}", timeout=10) as response:
        return json.load(response)


class DockerDriver:
    def __init__(self, config):
        self.config = config
        self.root = Path(config["root"])
        self.control = self.root / "control"
        self.gateway = config.get("gatewayContainer", "mojie-gateway")

    def compose(self, record):
        return ["docker", "compose", "-f", record["compose"], "-p", record["project"]]

    def command(self, record, *args, **kwargs):
        return execute([*self.compose(record), *args], **kwargs)

    def container(self, record, service):
        value = self.command(record, "ps", "-a", "-q", service).stdout.decode().strip()
        if not value or "\n" in value:
            raise RuntimeError("Missing or ambiguous service container: " + service)
        return value

    def sql(self, record, query):
        return database.sql(self.container(record, "postgres"), query)

    def gate(self, active):
        if active:
            atomic_write(self.control / "maintenance", "maintenance\n", 0o644)
        else:
            (self.control / "maintenance").unlink(missing_ok=True)
            fd = os.open(self.control, os.O_RDONLY | os.O_DIRECTORY)
            try:
                os.fsync(fd)
            finally:
                os.close(fd)
        write_json(
            self.control / "public-status.json",
            {"data": {"active": active, "retryAfterSeconds": 5}},
            0o644,
        )

    def switch(self, record):
        atomic_write(
            self.control / "upstream.conf",
            f'set $mojie_upstream "http://127.0.0.1:{record["port"]}";\n',
            0o644,
        )
        execute(["docker", "exec", self.gateway, "nginx", "-t"])
        execute(["docker", "exec", self.gateway, "nginx", "-s", "reload"])

    def prepare(self, release, current):
        if "seaweedfs" not in read_json(current["compose"])["services"]:
            raise RuntimeError(
                "Register an object-storage deployment before enabling automatic upgrades"
            )
        for image in release["images"].values():
            execute(["docker", "pull", image])
        # Installed Compose is trusted local configuration, never taken from an artifact.
        env = dict(os.environ, MOJIE_CONTROL_DIR=str(self.control))
        command = compose_command(self.config["composeFile"], self.config["envFile"])
        resolved = resolve_config(command, env)
        for service in ("postgres", "seaweedfs"):
            execute(["docker", "pull", resolved["services"][service]["image"]])
        execute(["docker", "pull", "alpine:3.22"])
        volumes = self.volumes(current)
        sizes = execute(
            [
                "docker",
                "run",
                "--rm",
                "--network",
                "none",
                "-v",
                volumes["postgres"] + ":/pg:ro",
                "-v",
                volumes["objects"] + ":/files:ro",
                "alpine:3.22",
                "du",
                "-sk",
                "/pg",
                "/files",
            ]
        ).stdout.decode()
        required = sum(int(line.split()[0]) for line in sizes.splitlines()) * 1024 * 4
        minimum = self.config.get("minFreeBytes", 1024**3)
        if shutil.disk_usage(self.root).free < required + minimum:
            raise RuntimeError("Insufficient disk space for backup and restored candidate")
        docker_root = (
            execute(["docker", "info", "--format", "{{.DockerRootDir}}"]).stdout.decode().strip()
        )
        if shutil.disk_usage(docker_root).free < required + minimum:
            raise RuntimeError("Insufficient Docker storage for restored candidate")
        token = release_id(release) + "-" + uuid.uuid4().hex[:8]
        port = next(
            p for p in self.config.get("applicationPorts", [18088, 18089]) if p != current["port"]
        )
        return self.make_record(resolved, "mojie-r" + token, port, release["images"], token)

    def make_record(self, resolved, project, port, images, token):
        if "seaweedfs" not in resolved["services"]:
            raise RuntimeError("Install the current production Compose configuration")
        resolved = copy.deepcopy(resolved)
        directory = self.root / "releases" / token
        directory.mkdir(parents=True, exist_ok=False, mode=0o700)
        resolved.pop("name", None)
        # Always use per-project data volumes. External/shared data is disallowed.
        resolved["volumes"] = {"mojie_pgdata": {}, "mojie_objects": {}}
        for network in resolved.get("networks", {}).values():
            if network.get("external"):
                raise RuntimeError("Managed deployment disallows shared external networks")
            network.pop("name", None)
        for service in resolved["services"].values():
            service["restart"] = "no"
        for name, image in images.items():
            service = SERVICES[name]
            if service not in resolved["services"]:
                raise RuntimeError("Installed Compose does not support this release: " + service)
            resolved["services"][service]["image"] = image
        backend = resolved["services"]["backend"]
        backend["environment"]["MOJIE_MAINTENANCE_FILE"] = "/run/mojie-control/maintenance"
        backend["volumes"] = [v for v in backend["volumes"] if v["target"] != "/run/mojie-control"]
        backend["volumes"].append(
            {
                "type": "bind",
                "source": str(self.control),
                "target": "/run/mojie-control",
                "read_only": True,
                "bind": {"selinux": "z", "create_host_path": True},
            }
        )
        resolved["services"]["nginx"]["ports"] = [
            {"target": 80, "published": str(port), "host_ip": "127.0.0.1", "protocol": "tcp"}
        ]
        path = directory / "compose.json"
        write_json(path, resolved)
        return {"project": project, "port": port, "compose": str(path), "directory": str(directory)}

    def volumes(self, record):
        result = {}
        for service, key, destination in (
            ("postgres", "postgres", "/var/lib/postgresql"),
            ("seaweedfs", "objects", "/data"),
        ):
            data = json.loads(
                execute(["docker", "inspect", self.container(record, service)]).stdout
            )[0]
            result[key] = next(
                m["Name"]
                for m in data["Mounts"]
                if m["Destination"] == destination and m["Type"] == "volume"
            )
        return result

    def has_legacy_runs(self, record):
        return self.sql(record, "SELECT to_regclass('tb_agent_run') IS NOT NULL") == "t"

    def drain(self, current):
        count_active = database.active_work_query(self.has_legacy_runs(current))
        deadline = time.monotonic() + self.config.get("drainTimeoutSeconds", 360)
        while True:
            status = http_json(current["port"], "/api/v1/system/maintenance")["data"]
            if status.get("active") is not True or type(status.get("activeWrites")) is not int:
                raise RuntimeError("Old backend does not acknowledge the shared maintenance marker")
            active = int(self.sql(current, count_active))
            if active == 0 and status["activeWrites"] == 0:
                return
            if time.monotonic() >= deadline:
                raise RuntimeError("Drain timed out; existing work is not interrupted")
            time.sleep(2)

    def freeze(self, current):
        services = ("backend", "nginx")
        self.command(current, "stop", "-t", "60", *services)
        for service in services:
            info = json.loads(
                execute(["docker", "inspect", self.container(current, service)]).stdout
            )[0]
            if info["State"]["Running"]:
                raise RuntimeError("A writer did not stop")

    def fingerprint(self, record):
        queries = database.fingerprint_queries(self.has_legacy_runs(record))
        return {name: self.sql(record, query) for name, query in queries.items()}

    def backup(self, current):
        output = Path(current["directory"]) / ("backup-" + uuid.uuid4().hex[:8])
        return str(backup.backup(self.compose(current), output, keep_stopped=True))

    def restore(self, candidate, directory):
        backup.restore(self.compose(candidate), Path(directory))

    def verify_files(self, candidate, directory):
        storage.verify(self.compose(candidate), Path(directory))

    def start(self, record):
        self.command(
            record, "up", "-d", "--no-build", "--pull", "never", "--wait", "--wait-timeout", "180"
        )

    def resume(self, record):
        # Start existing old containers; do not recreate them on a drain timeout.
        self.command(record, "start", "postgres", "seaweedfs", "backend", "nginx")
        deadline = time.monotonic() + 180
        while True:
            try:
                self.verify(record)
                return
            except Exception:
                if time.monotonic() >= deadline:
                    raise RuntimeError("Old environment did not recover") from None
                time.sleep(2)

    def stop(self, record):
        # Containers and volumes are retained for recovery and inspection.
        self.command(record, "stop", "-t", "60")
        running = self.command(record, "ps", "--status", "running", "-q").stdout.strip()
        if running:
            raise RuntimeError("Cannot safely start another environment while this one is running")

    def verify(self, record, expected=None):
        if http_json(record["port"], "/api/v1/health").get("data", {}).get("status") != "UP":
            raise RuntimeError("Backend is not UP")
        if (
            http_json(record["port"], "/api/v1/system/maintenance").get("data", {}).get("active")
            is not True
        ):
            raise RuntimeError("Candidate does not acknowledge maintenance")
        with urllib.request.urlopen(f"http://127.0.0.1:{record['port']}/", timeout=10) as response:
            if response.status != 200 or b"<html" not in response.read().lower():
                raise RuntimeError("Web frontend is not available")
        failed = self.sql(record, "SELECT count(*) FROM flyway_schema_history WHERE NOT success")
        if failed != "0":
            raise RuntimeError("Flyway contains failed migrations")
        if expected is not None and self.fingerprint(record) != expected:
            raise RuntimeError("User content changed during migration or startup")
        protected = self.sql(record, "SELECT to_regclass('tb_user') IS NOT NULL") == "t"
        for path in ("/api/v1/projects?limit=1", "/api/v1/system/capabilities"):
            try:
                http_json(record["port"], path)
            except urllib.error.HTTPError as error:
                if (
                    not protected
                    or error.code != 401
                    or json.load(error).get("code") != "UNAUTHENTICATED"
                ):
                    raise
            else:
                if protected:
                    raise RuntimeError("Protected API accepted an anonymous request")

    def verify_gateway(self, record):
        port = self.config.get("gatewayPort", 8088)
        if http_json(port, "/api/v1/system/maintenance").get("data", {}).get("active") is not True:
            raise RuntimeError("Gateway status does not match maintenance")
        maintenance_page = False
        try:
            urllib.request.urlopen(f"http://127.0.0.1:{port}/", timeout=10)
        except urllib.error.HTTPError as error:
            if error.code == 503 and "墨界正在维护" in error.read().decode():
                maintenance_page = True
        if not maintenance_page:
            raise RuntimeError("Gateway did not serve its independent maintenance page")
        deadline = time.monotonic() + 15
        while True:
            try:
                with urllib.request.urlopen(
                    f"http://127.0.0.1:{port}/__mojie_deploy_probe", timeout=3
                ) as response:
                    if (
                        response.headers.get("X-Mojie-Upstream")
                        == f"http://127.0.0.1:{record['port']}"
                        and json.load(response).get("data", {}).get("status") == "UP"
                    ):
                        return
            except (urllib.error.URLError, TimeoutError, json.JSONDecodeError):
                # A reload is asynchronous; an old worker can briefly route to
                # the stopped upstream. Keep maintenance on until routing settles.
                pass
            if time.monotonic() >= deadline:
                raise RuntimeError("Gateway did not route to the selected healthy environment")
            time.sleep(0.2)


def register(config, driver, project, port):
    root = Path(config["root"])
    if (root / "state.json").exists():
        raise RuntimeError("An active deployment is already registered")
    if not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,62}", project) or port not in config.get(
        "applicationPorts", [18088, 18089]
    ):
        raise ValueError("Invalid initial project or application port")
    driver.control.mkdir(parents=True, exist_ok=True, mode=0o755)
    env = dict(
        os.environ,
        MOJIE_CONTROL_DIR=str(driver.control),
        MOJIE_HTTP_PORT=str(port),
        MOJIE_HTTP_BIND="127.0.0.1",
    )
    compose = compose_command(config["composeFile"], config["envFile"], project)
    resolved = resolve_config(compose, env)
    validate_initial_storage(resolved, project)
    images = {}
    prefix = "ghcr.io/" + config["repository"].lower()
    containers = []
    for name, service in SERVICES.items():
        command = [*compose, "ps", "-a", "-q", service]
        container = execute(command, env=env).stdout.decode().strip()
        info = json.loads(execute(["docker", "inspect", container]).stdout)[0]
        containers.append(container)
        image = json.loads(execute(["docker", "image", "inspect", info["Image"]]).stdout)[0]
        images[name] = next(
            ref
            for ref in image.get("RepoDigests", [])
            if re.fullmatch(re.escape(prefix + "-" + name + "@") + DIGEST, ref)
        )
        if service == "backend":
            source = next(
                m["Source"] for m in info["Mounts"] if m["Destination"] == "/run/mojie-control"
            )
            if Path(source).resolve() != driver.control.resolve():
                raise RuntimeError(
                    "Backend must mount the managed control directory before registration"
                )
    status = http_json(port, "/api/v1/system/maintenance")["data"]
    if type(status.get("activeWrites")) is not int:
        raise RuntimeError("First deploy an application version with maintenance support")
    for service, path, volume in [
        ("postgres", "/var/lib/postgresql", "mojie_pgdata"),
        ("seaweedfs", "/data", "mojie_objects"),
    ]:
        container = execute([*compose, "ps", "-q", service], env=env).stdout.decode().strip()
        mounts = json.loads(execute(["docker", "inspect", container]).stdout)[0]["Mounts"]
        if not any(
            m["Destination"] == path
            and m["Type"] == "volume"
            and m.get("Name") == project + "_" + volume
            for m in mounts
        ):
            raise RuntimeError("Running service has an unexpected data volume: " + service)
        containers.append(container)
    record = driver.make_record(resolved, project, port, images, "initial-" + uuid.uuid4().hex[:8])
    for container in containers:
        execute(["docker", "update", "--restart", "no", container])
    driver.gate(True)
    atomic_write(
        driver.control / "upstream.conf", f'set $mojie_upstream "http://127.0.0.1:{port}";\n', 0o644
    )
    write_json(
        root / "state.json",
        {"phase": "COMMITTED", "current": record, "currentRunNumber": 0, "failedReleases": []},
    )
