"""Restore and deployment drills in disposable Compose projects."""

import base64
import io
import json
import os
import shutil
import socket
import tempfile
import urllib.error
import urllib.request
import uuid
import zipfile
from pathlib import Path

from .common import ROOT, execute, read_json, write_json
from .deployment import Deployment
from .docker import DockerDriver, compose_command, resolve_config, validate_initial_storage


def verify_restore(backup: Path, env_file: Path, compose_file: Path) -> None:
    project = "mojie-restore-" + uuid.uuid4().hex[:12]
    with tempfile.TemporaryDirectory() as work:
        spec = resolve_config(compose_command(compose_file, env_file, project))
        validate_initial_storage(spec, project)
        path = Path(work) / "compose.json"
        write_json(path, spec)
        record = {"project": project, "compose": str(path)}
        driver = DockerDriver({"root": work})
        try:
            driver.restore(record, backup)
            print("Verified database restore and all object hashes in " + project)
        finally:
            driver.command(record, "down", "-v")


def free_port():
    with socket.socket() as connection:
        connection.bind(("127.0.0.1", 0))
        return connection.getsockname()[1]


def verify_deployment(backend: str, web: str, output: Path) -> None:
    if not __debug__:
        raise RuntimeError("Deployment checks require Python assertions enabled")
    root = Path(tempfile.mkdtemp(prefix="mojie-rollback-check-"))
    (root / "control").mkdir(mode=0o755)
    ports = [free_port(), free_port()]
    gateway_port = free_port()
    token = uuid.uuid4().hex[:10]
    records = []
    config = {
        "root": str(root),
        "applicationPorts": ports,
        "gatewayPort": gateway_port,
        "gatewayContainer": "mojie-verify-gateway-" + token,
        "drainTimeoutSeconds": 10,
    }
    key_file = root / "provider.keys"
    key_file.write_text("1=" + base64.b64encode(os.urandom(32)).decode() + "\n")
    key_file.chmod(0o644)
    env = dict(
        os.environ,
        MOJIE_PROVIDER_KEY_FILE=str(key_file),
        MOJIE_IMAGE_TAG="verify",
        MOJIE_S3_ACCESS_KEY="fixture",
        MOJIE_S3_SECRET_KEY=uuid.uuid4().hex,
        MOJIE_DB_PASSWORD="isolated_test_only",
        MOJIE_CURSOR_SIGNING_KEY="isolated-test-cursor-key",
        MOJIE_CONTROL_DIR=str(root / "control"),
        MOJIE_BACKEND_IMAGE=backend,
        MOJIE_WEB_IMAGE=web,
    )
    resolved = resolve_config(
        ["docker", "compose", "-f", str(ROOT / "deploy/compose.prod.yaml")], env
    )

    class LocalDriver(DockerDriver):
        fail_start = True
        fail_gateway = False

        def prepare(self, release, current):
            port = next(p for p in ports if p != current["port"])
            identity = "verify-" + token + "-" + uuid.uuid4().hex[:6]
            record = self.make_record(
                resolved, "mojie-" + identity, port, {"backend": backend, "web": web}, identity
            )
            records.append(record)
            return record

        def start(self, record):
            if (
                self.fail_start
                and record["project"].startswith("mojie-verify-")
                and record != initial
            ):
                raise RuntimeError("Injected candidate startup failure")
            super().start(record)

        def verify_gateway(self, record):
            super().verify_gateway(record)
            if self.fail_gateway:
                self.fail_gateway = False
                raise RuntimeError("Injected failure after a real gateway switch")

    driver = LocalDriver(config)
    initial = driver.make_record(
        resolved, "mojie-verify-old-" + token, ports[0], {"backend": backend, "web": web}, "initial"
    )
    records.append(initial)
    report: dict = {
        "root": str(root),
        "scope": "Disposable Docker environments; local fixture images, no GitHub attestation verification",
        "checks": [],
    }
    gateway_started = False
    try:
        driver.gate(True)
        driver.start(initial)
        driver.verify(initial)
        gateway_config = (
            (ROOT / "deploy/gateway/default.conf.template")
            .read_text()
            .replace("${MOJIE_GATEWAY_BIND}", "127.0.0.1")
            .replace("${MOJIE_GATEWAY_PORT}", str(gateway_port))
        )
        (root / "gateway.conf").write_text(gateway_config)
        shutil.copy(ROOT / "web/public/maintenance.html", root / "maintenance.html")
        (root / "control/upstream.conf").write_text(
            f'set $mojie_upstream "http://127.0.0.1:{ports[0]}";\n'
        )
        execute(
            [
                "docker",
                "run",
                "-d",
                "--name",
                config["gatewayContainer"],
                "--network",
                "host",
                "-v",
                str(root / "control") + ":/control:ro,z",
                "-v",
                str(root / "gateway.conf") + ":/etc/nginx/conf.d/default.conf:ro,z",
                "-v",
                str(root / "maintenance.html") + ":/usr/share/nginx/html/maintenance.html:ro,z",
                "nginx:1.28-alpine",
            ]
        )
        gateway_started = True
        driver.switch(initial)
        driver.verify_gateway(initial)
        report["checks"].append("Independent gateway serves maintenance while API is blocked")
        write_json(
            root / "state.json",
            {"phase": "COMMITTED", "current": initial, "currentRunNumber": 0, "failedReleases": []},
        )
        deployment = Deployment(root, driver)
        driver.gate(False)
        username = "fixture-" + token
        password = "object-storage-integration-fixture"
        password_hash = "$argon2id$v=19$m=16384,t=2,p=1$Zml4ZWQtZml4dHVyZS1zYWx0$Grz2JCQ3231fkb9YfY8YSfUkJwT2W97MdW4Fz3IrSJk"
        driver.sql(
            initial,
            f"INSERT INTO tb_user(username,password_hash) VALUES ('{username}','{password_hash}')",
        )
        login = urllib.request.Request(
            f"http://127.0.0.1:{gateway_port}/api/v1/auth/login",
            data=json.dumps({"username": username, "password": password}).encode(),
            headers={"X-Mojie-Request": "1", "Content-Type": "application/json"},
        )
        with urllib.request.urlopen(login) as response:
            cookie = response.headers["Set-Cookie"].split(";", 1)[0]
        headers = {"X-Mojie-Request": "1", "Cookie": cookie}

        def api(path, method="GET", body=None):
            data = None if body is None else json.dumps(body).encode()
            request = urllib.request.Request(
                f"http://127.0.0.1:{gateway_port}/api/v1" + path,
                data=data,
                method=method,
                headers={**headers, "Content-Type": "application/json"},
            )
            with urllib.request.urlopen(request, timeout=20) as response:
                if response.status == 204:
                    return None
                return json.load(response)["data"]

        project = api("/projects", "POST", {"title": "隔离回退验收"})
        chapter = api(
            "/projects/" + project["id"] + "/chapters", "POST", {"title": "必须保留的章节"}
        )
        chapter = api(
            "/chapters/" + chapter["id"] + "/content",
            "PUT",
            {"content": "迁移前已提交的正文。", "expectedVersion": chapter["version"]},
        )
        package = io.BytesIO()
        with zipfile.ZipFile(package, "w") as archive:
            archive.writestr(
                "SKILL.md",
                "---\nname: rollback-check\ndescription: 隔离迁移验收指导\n---\n保留此指导。\n",
            )
            archive.writestr("references/evidence.txt", "需要随数据库一起保留的文件。")
        boundary = "mojie-" + token
        data = (
            b"--"
            + boundary.encode()
            + b'\r\nContent-Disposition: form-data; name="files"; filename="check.zip"\r\nContent-Type: application/zip\r\n\r\n'
            + package.getvalue()
            + b"\r\n--"
            + boundary.encode()
            + b"--\r\n"
        )
        request = urllib.request.Request(
            f"http://127.0.0.1:{gateway_port}/api/v1/skills/import",
            data=data,
            headers={**headers, "Content-Type": "multipart/form-data; boundary=" + boundary},
        )
        with urllib.request.urlopen(request, timeout=30) as response:
            skill = json.load(response)["data"]
        assert skill["status"] == "READY"
        original = driver.fingerprint(initial)

        def release(number):
            return {"runId": number, "runAttempt": 1, "runNumber": number}

        try:
            deployment.deploy(release(1))
        except RuntimeError as error:
            report["migrationFailure"] = str(error)
            assert "Injected candidate startup failure" in str(error), str(error)
        else:
            raise AssertionError("Candidate startup failure was accepted")
        assert read_json(root / "state.json")["phase"] == "ROLLED_BACK"
        assert driver.fingerprint(initial) == original
        assert (
            driver.sql(
                initial,
                "SELECT count(*) FROM information_schema.tables WHERE table_name='deploy_probe'",
            )
            == "0"
        )
        assert api("/chapters/" + chapter["id"])["content"] == "迁移前已提交的正文。"
        report["checks"].append(
            "Candidate startup failure rolls back with the original objects and chapters intact"
        )
        driver.fail_start = False
        driver.fail_gateway = True
        try:
            deployment.deploy(release(2))
        except RuntimeError as error:
            report["switchFailure"] = str(error)
            print(str(error), flush=True)
            assert "Injected failure after a real gateway switch" in str(error), str(error)
        else:
            raise AssertionError("Gateway failure was accepted")
        assert read_json(root / "state.json")["phase"] == "ROLLED_BACK"
        assert driver.fingerprint(initial) == original
        report["checks"].append("Post-switch failure restores the old upstream and data")
        deployment.deploy(release(3))
        state = read_json(root / "state.json")
        assert state["phase"] == "COMMITTED"
        current = state["current"]
        assert api("/chapters/" + chapter["id"])["content"] == "迁移前已提交的正文。"
        path = f"/skills/{skill['skillId']}/versions/{skill['versionId']}/export"
        export = urllib.request.Request(
            f"http://127.0.0.1:{gateway_port}/api/v1" + path, headers=headers
        )
        with (
            urllib.request.urlopen(export) as response,
            zipfile.ZipFile(io.BytesIO(response.read())) as archive,
        ):
            assert (
                archive.read("references/evidence.txt").decode() == "需要随数据库一起保留的文件。"
            )
        report["checks"].append(
            "Restored backend exports the original Skill bytes from an independent bucket"
        )
        api(
            "/chapters/" + chapter["id"] + "/content",
            "PUT",
            {"content": "新版本开放后保存的正文。", "expectedVersion": chapter["version"]},
        )
        driver.stop(current)
        deployment.recover()
        assert api("/chapters/" + chapter["id"])["content"] == "新版本开放后保存的正文。"
        report["checks"].append(
            "Committed recovery retains new writes and restarts the current environment"
        )
        report["status"] = "PASS"
    finally:
        if report.get("status") != "PASS":
            for record in records:
                try:
                    logs = driver.command(
                        record, "logs", "--no-color", "--tail", "35"
                    ).stdout.decode()
                    (root / (record["project"] + ".log")).write_text(logs)
                except Exception:
                    pass
        if gateway_started:
            execute(["docker", "rm", "-f", config["gatewayContainer"]])
        for record in reversed(records):
            driver.command(record, "down", "-v", "--remove-orphans")
        write_json(output, report)
    print(json.dumps(report, ensure_ascii=False, indent=2))
