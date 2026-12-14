"""Resolve trusted host settings and Docker Compose input before deployment."""

import json
import os
import re
from pathlib import Path

from .common import ROOT, execute, read_json

PRODUCTION_COMPOSE = ROOT / "deploy/compose.prod.yaml"
GATEWAY_COMPOSE = ROOT / "deploy/compose.gateway.yaml"
DEFAULT_PROJECT = "mojie-prod"


def compose_command(compose_file, env_file, project=None) -> list[str]:
    command = ["docker", "compose", "--env-file", str(env_file), "-f", str(compose_file)]
    if project is not None:
        command.extend(["-p", project])
    return command


def resolve_config(command: list[str], env=None) -> dict:
    return json.loads(execute([*command, "config", "--format", "json"], env=env).stdout)


def load_config(path, *, resolve_gateway: bool = True) -> dict:
    config = read_json(path)
    if not isinstance(config, dict):
        raise ValueError("Expected a deployment configuration object")
    repo = config.get("repository")
    if not isinstance(repo, str) or not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", repo):
        raise ValueError("Invalid configured repository")
    for key in ("root", "composeFile", "envFile"):
        if not isinstance(config.get(key), str) or not Path(config[key]).is_absolute():
            raise ValueError(f"{key} must be an absolute path")

    ports = config.setdefault("applicationPorts", [18088, 18089])
    if (
        not isinstance(ports, list)
        or len(ports) < 2
        or any(type(p) is not int or not 1 <= p <= 65535 for p in ports)
        or len(set(ports)) != len(ports)
    ):
        raise ValueError("applicationPorts must contain at least two distinct valid ports")
    for key, default in (("drainTimeoutSeconds", 360), ("minFreeBytes", 1024**3)):
        value = config.setdefault(key, default)
        if type(value) is not int or value < 0:
            raise ValueError(f"{key} must be a non-negative integer")

    # Existing hosts can still specify both values without reading a new Compose file.
    # Status must remain available even if Docker or the environment file is unavailable.
    if resolve_gateway and not {"gatewayContainer", "gatewayPort"} <= config.keys():
        command = compose_command(GATEWAY_COMPOSE, config["envFile"])
        env = dict(os.environ, MOJIE_CONTROL_DIR=str(Path(config["root"]) / "control"))
        service = resolve_config(command, env)["services"]["gateway"]
        config.setdefault("gatewayContainer", service["container_name"])
        config.setdefault("gatewayPort", int(service["environment"]["MOJIE_GATEWAY_PORT"]))
    if "gatewayContainer" in config:
        name = config["gatewayContainer"]
        if not isinstance(name, str) or not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9_.-]*", name):
            raise ValueError("Invalid gatewayContainer")
    if "gatewayPort" in config:
        port = config["gatewayPort"]
        if type(port) is not int or not 1 <= port <= 65535 or port in ports:
            raise ValueError("gatewayPort must be valid and separate from applicationPorts")
    return config
