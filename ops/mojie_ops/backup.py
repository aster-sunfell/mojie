"""Coordinated database and private bucket backups (schema version 3)."""

import socket
import subprocess
from contextlib import contextmanager
from pathlib import Path

from . import storage
from .common import ROOT, execute, read_json, write_json
from .database import sql

BACKUP_FILES = ("manifest.json", "postgres.dump", "objects.zip")


@contextmanager
def local_backend_stopped(compose_file):
    # Local Java runs outside Compose. Reserve its port until maintenance ends.
    if Path(compose_file).resolve() != ROOT / "deploy/compose.yaml":
        yield
        return
    try:
        guard = socket.create_server(("127.0.0.1", 8080))
    except OSError as error:
        raise RuntimeError(
            "Stop the local backend and free 127.0.0.1:8080 before maintenance"
        ) from error
    with guard:
        yield


def file_info(path: Path) -> dict:
    with path.open("rb") as stream:
        return {"size": path.stat().st_size, "sha256": storage.digest(stream)}


def verify_backup(directory: Path) -> None:
    completed = read_json(directory / "complete.json")
    if completed.get("schemaVersion") != 3:
        raise RuntimeError("Expected an object storage backup (schemaVersion 3)")
    for name in BACKUP_FILES:
        if completed["files"].get(name) != file_info(directory / name):
            raise RuntimeError("Incomplete or corrupt backup: " + name)


def backup(
    compose: list[str],
    output: Path,
    database: str = "mojie",
    user: str = "mojie",
    keep_stopped: bool = False,
) -> Path:
    output = Path(output).resolve()
    output.mkdir(parents=True, exist_ok=False, mode=0o700)
    running = subprocess.check_output(
        [*compose, "ps", "--status", "running", "--services"], text=True
    ).split()
    backend_running = "backend" in running
    try:
        if backend_running:
            subprocess.run([*compose, "stop", "-t", "60", "backend"], check=True)
        postgres = subprocess.check_output([*compose, "ps", "-q", "postgres"], text=True).strip()
        if not postgres:
            raise RuntimeError("Backup requires running PostgreSQL")
        manifest = storage.skill_manifest(compose, user, database)
        with (output / "postgres.dump").open("wb") as target:
            subprocess.run(
                ["docker", "exec", postgres, "pg_dump", "-U", user, "-d", database, "-Fc"],
                stdout=target,
                check=True,
            )
        manifest["objects"] = storage.snapshot(compose, output / "objects.zip")
        storage.verify_references(manifest)

        write_json(output / "manifest.json", manifest)
        files = {name: file_info(output / name) for name in BACKUP_FILES}
        write_json(output / "complete.json", {"schemaVersion": 3, "files": files})
    finally:
        if not keep_stopped and backend_running:
            subprocess.run([*compose, "start", "backend"], check=True)
    return output


def restore(compose: list[str], directory: Path) -> None:
    """Restore into empty storage. Caller owns the lifecycle of the Compose project."""
    verify_backup(directory)
    execute(
        [
            *compose,
            "up",
            "-d",
            "--no-build",
            "--pull",
            "never",
            "--wait",
            "--wait-timeout",
            "180",
            "postgres",
            "seaweedfs",
        ]
    )
    postgres = execute([*compose, "ps", "-q", "postgres"]).stdout.decode().strip()
    if not postgres or "\n" in postgres:
        raise RuntimeError("Missing or ambiguous PostgreSQL container")
    count = sql(
        postgres, "SELECT count(*) FROM information_schema.tables WHERE table_schema='public'"
    )
    if count != "0":
        raise RuntimeError("Restore target must be an empty database")
    # pg_dump includes table grants but excludes cluster-wide roles.
    sql(
        postgres,
        "DO $$ BEGIN IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname='mojie_tenant') "
        "THEN CREATE ROLE mojie_tenant NOLOGIN NOBYPASSRLS; END IF; END $$",
    )
    with (directory / "postgres.dump").open("rb") as source:
        execute(
            [
                "docker",
                "exec",
                "-i",
                postgres,
                "pg_restore",
                "-U",
                "mojie",
                "-d",
                "mojie",
                "--exit-on-error",
                "--single-transaction",
            ],
            stdin=source,
        )
    storage.restore(compose, directory)
    storage.verify(compose, directory)
