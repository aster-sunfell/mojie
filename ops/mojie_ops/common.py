"""Shared host paths, durable state files and subprocess execution."""

import json
import os
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def atomic_write(path, value, mode=0o600):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(path.name + ".tmp")
    fd = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, mode)
    os.fchmod(fd, mode)
    with os.fdopen(fd, "w") as output:
        output.write(value)
        output.flush()
        os.fsync(output.fileno())
    os.replace(temporary, path)
    fd = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def write_json(path, value, mode=0o600):
    atomic_write(path, json.dumps(value, ensure_ascii=False, indent=2) + "\n", mode)


def read_json(path):
    return json.loads(Path(path).read_text())


def execute(args, **options):
    # Never use a shell and never print resolved Compose secrets.
    try:
        return subprocess.run(
            [str(a) for a in args],
            check=True,
            timeout=options.pop("timeout", 900),
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            **options,
        )
    except subprocess.CalledProcessError as error:
        raise RuntimeError(
            f"Command failed ({Path(str(args[0])).name}, exit {error.returncode}); inspect service logs on the host"
        ) from None
