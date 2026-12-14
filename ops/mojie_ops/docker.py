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
from .config import compose_command, resolve_config
from .release import DIGEST, SERVICES, release_id

# These are the mounts the updater is allowed to copy and restore.
DATA_MOUNTS = {
    "postgres": ("/var/lib/postgresql", "mojie_pgdata"),
    "seaweedfs": ("/data", "mojie_objects"),
}


def validate_initial_storage(resolved, project):
    volumes = resolved.get("volumes", {})
    if set(volumes) != {name for _, name in DATA_MOUNTS.values()}:
        raise RuntimeError("Initial environment must use the two default data volumes")
    for name, volume in volumes.items():
        if (
            volume.get("external")
            or volume.get("driver_opts")
            or volume.get("driver", "local") != "local"
            or volume.get("name", project + "_" + name) != project + "_" + name
        ):
            raise RuntimeError("Initial environment must use independent default local volumes")
    for service, (destination, volume) in DATA_MOUNTS.items():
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

    def application_env(self, port: int) -> dict:
        return dict(
            os.environ,
            MOJIE_CONTROL_DIR=str(self.control),
            MOJIE_HTTP_PORT=str(port),
            MOJIE_HTTP_BIND="127.0.0.1",
        )

    def next_port(self, current: dict) -> int:
        return next(p for p in self.config["applicationPorts"] if p != current["port"])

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

    def write_upstream(self, record):
        atomic_write(
            self.control / "upstream.conf",
            f'set $mojie_upstream "http://127.0.0.1:{record["port"]}";\n',
            0o644,
        )

    def switch(self, record):
        self.write_upstream(record)
        gateway = self.config["gatewayContainer"]
        execute(["docker", "exec", gateway, "nginx", "-t"])
        execute(["docker", "exec", gateway, "nginx", "-s", "reload"])

    def prepare(self, release, current):
        if "seaweedfs" not in read_json(current["compose"])["services"]:
            raise RuntimeError(
                "Register an object-storage deployment before enabling automatic upgrades"
            )
        for image in release["images"].values():
            execute(["docker", "pull", image])
        # Installed Compose is trusted local configuration, never taken from an artifact.
        port = self.next_port(current)
        env = self.application_env(port)
        command = compose_command(self.config["composeFile"], self.config["envFile"])
        resolved = resolve_config(command, env)
        for service in DATA_MOUNTS:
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
                volumes["seaweedfs"] + ":/files:ro",
                "alpine:3.22",
                "du",
                "-sk",
                "/pg",
                "/files",
            ]
        ).stdout.decode()
        required = sum(int(line.split()[0]) for line in sizes.splitlines()) * 1024 * 4
        minimum = self.config["minFreeBytes"]
        if shutil.disk_usage(self.root).free < required + minimum:
            raise RuntimeError("Insufficient disk space for backup and restored candidate")
        docker_root = (
            execute(["docker", "info", "--format", "{{.DockerRootDir}}"]).stdout.decode().strip()
        )
        if shutil.disk_usage(docker_root).free < required + minimum:
            raise RuntimeError("Insufficient Docker storage for restored candidate")
        token = release_id(release) + "-" + uuid.uuid4().hex[:8]
        return self.make_record(resolved, "mojie-r" + token, port, release["images"], token)

    def make_record(self, resolved, project, port, images, token):
        validate_initial_storage(resolved, resolved["name"])
        # Compose owns the bind and port declarations. Reject drift before freezing writers.
        backend = resolved["services"]["backend"]
        marker = Path(backend["environment"]["MOJIE_MAINTENANCE_FILE"])
        mounts = [v for v in backend["volumes"] if v["target"] == str(marker.parent)]
        if (
            not marker.is_absolute()
            or marker.name != "maintenance"
            or len(mounts) != 1
            or mounts[0].get("type") != "bind"
            or not mounts[0].get("read_only")
            or Path(mounts[0]["source"]).resolve() != self.control.resolve()
        ):
            raise RuntimeError("Backend must mount the managed control directory read-only")
        ports = resolved["services"]["nginx"].get("ports", [])
        if (
            len(ports) != 1
            or ports[0].get("host_ip") != "127.0.0.1"
            or ports[0].get("published") != str(port)
            or ports[0].get("protocol") != "tcp"
        ):
            raise RuntimeError("Web must publish only the selected loopback port")
        resolved = copy.deepcopy(resolved)
        directory = self.root / "releases" / token
        directory.mkdir(parents=True, exist_ok=False, mode=0o700)
        resolved.pop("name", None)
        # Always use per-project data volumes. External/shared data is disallowed.
        resolved["volumes"] = {name: {} for name in resolved["volumes"]}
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
        path = directory / "compose.json"
        write_json(path, resolved)
        return {"project": project, "port": port, "compose": str(path), "directory": str(directory)}

    def volumes(self, record):
        result = {}
        for service, (destination, _) in DATA_MOUNTS.items():
            data = json.loads(
                execute(["docker", "inspect", self.container(record, service)]).stdout
            )[0]
            result[service] = next(
                m["Name"]
                for m in data["Mounts"]
                if m["Destination"] == destination and m["Type"] == "volume"
            )
        return result

    def has_legacy_runs(self, record):
        return self.sql(record, "SELECT to_regclass('tb_agent_run') IS NOT NULL") == "t"

    def drain(self, current):
        count_active = database.active_work_query(self.has_legacy_runs(current))
        deadline = time.monotonic() + self.config["drainTimeoutSeconds"]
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
        services = SERVICES.values()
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
        self.command(record, "start", *DATA_MOUNTS, *SERVICES.values())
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
        port = self.config["gatewayPort"]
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


def register(driver: DockerDriver, project: str, port=None):
    config = driver.config
    root = driver.root
    if port is None:
        port = config["applicationPorts"][0]
    if (root / "state.json").exists():
        raise RuntimeError("An active deployment is already registered")
    if (
        not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,62}", project)
        or port not in config["applicationPorts"]
    ):
        raise ValueError("Invalid initial project or application port")
    driver.control.mkdir(parents=True, exist_ok=True, mode=0o755)
    env = driver.application_env(port)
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
            marker = resolved["services"]["backend"]["environment"]["MOJIE_MAINTENANCE_FILE"]
            if not any(
                m["Destination"] == str(Path(marker).parent)
                and m["Type"] == "bind"
                and not m["RW"]
                and Path(m["Source"]).resolve() == driver.control.resolve()
                for m in info["Mounts"]
            ):
                raise RuntimeError("Running backend must use the managed read-only control mount")
    status = http_json(port, "/api/v1/system/maintenance")["data"]
    if type(status.get("activeWrites")) is not int:
        raise RuntimeError("First deploy an application version with maintenance support")
    for service, (path, volume) in DATA_MOUNTS.items():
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
    driver.write_upstream(record)
    write_json(
        root / "state.json",
        {"phase": "COMMITTED", "current": record, "currentRunNumber": 0, "failedReleases": []},
    )
