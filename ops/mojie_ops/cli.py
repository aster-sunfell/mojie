"""Mojie deployment, backups and isolated recovery drills."""

import argparse
import json
import re
import tempfile
from pathlib import Path

from .backup import backup, local_backend_stopped
from .common import ROOT, read_json
from .deployment import STABLE_PHASES, Deployment, deployment_lock
from .docker import DockerDriver, compose_command, register
from .release import create_release, download_verified_release, pending_run
from .verification import verify_deployment, verify_restore


def main(argv=None) -> None:
    parser = argparse.ArgumentParser(prog="mojie_ops", description=__doc__)
    parser.add_argument(
        "--config", default="/etc/mojie/deploy.json", help="Host deployment configuration"
    )
    commands = parser.add_subparsers(dest="command", required=True)
    initial = commands.add_parser("register", help="Register the existing initial project")
    initial.add_argument("--project", default="mojie-prod")
    initial.add_argument("--port", type=int, default=18088)
    deploy = commands.add_parser("deploy", help="Deploy a verified GitHub Actions run")
    deploy.add_argument("--run-id", type=int, required=True)
    deploy.add_argument("--retry", action="store_true")
    commands.add_parser("poll", help="Check GitHub for a new release")
    commands.add_parser(
        "recover", help="Resume the committed environment or roll back an interrupted update"
    )
    commands.add_parser("status", help="Read the current deployment phase")

    save = commands.add_parser("backup", help="Stop writers and snapshot PostgreSQL and SeaweedFS")
    save.add_argument("--project", default="mojie-prod")
    save.add_argument("--database", default="mojie")
    save.add_argument("--db-user", default="mojie")
    save.add_argument("--output", type=Path, required=True)
    save.add_argument(
        "--keep-stopped", action="store_true", help="Leave the backend stopped even on failure"
    )
    restore = commands.add_parser(
        "verify-restore", help="Restore into an isolated project and check all objects"
    )
    restore.add_argument("--backup", type=Path, required=True)
    for command in (save, restore):
        command.add_argument("--compose-file", type=Path, default=ROOT / "deploy/compose.prod.yaml")
        command.add_argument("--env-file", type=Path, default=ROOT / "deploy/.env.prod")
    drill = commands.add_parser(
        "verify-deployment", help="Exercise failure recovery with local images"
    )
    drill.add_argument("--backend", required=True)
    drill.add_argument("--web", required=True)
    drill.add_argument("--output", type=Path, required=True)
    release = commands.add_parser("create-release", help="Assemble the CI release manifest")
    release.add_argument("--parts", required=True, type=Path)
    release.add_argument("--output", required=True, type=Path)

    args = parser.parse_args(argv)
    if args.command == "create-release":
        create_release(args.parts, args.output)
    elif args.command == "verify-restore":
        verify_restore(args.backup, args.env_file, args.compose_file)
    elif args.command == "verify-deployment":
        verify_deployment(args.backend, args.web, args.output)
    elif args.command == "backup":
        compose = compose_command(args.compose_file, args.env_file, args.project)
        with local_backend_stopped(args.compose_file):
            print(backup(compose, args.output, args.database, args.db_user, args.keep_stopped))
    else:
        run_deployment(args)


def run_deployment(args: argparse.Namespace) -> None:
    config = read_json(args.config)
    if not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", config["repository"]):
        raise ValueError("Invalid configured repository")
    for key in ("root", "composeFile", "envFile"):
        if not Path(config[key]).is_absolute():
            raise ValueError("Host paths must be absolute")
    driver = DockerDriver(config)
    with deployment_lock(config["root"]):
        deployment = Deployment(config["root"], driver)
        if args.command == "register":
            register(config, driver, args.project, args.port)
        elif args.command == "status":
            state = read_json(deployment.state_path)
            print(
                json.dumps(
                    {
                        key: state.get(key)
                        for key in ("phase", "currentRunNumber", "failedReleases")
                    },
                    indent=2,
                )
            )
        elif args.command == "recover":
            deployment.recover()
        else:
            state = read_json(deployment.state_path)
            if state["phase"] not in STABLE_PHASES:
                deployment.recover()
                state = read_json(deployment.state_path)
            run_id = getattr(args, "run_id", None)
            if args.command == "poll":
                run_id = pending_run(config["repository"], state)
                if run_id is None:
                    return
            with tempfile.TemporaryDirectory(prefix="mojie-release-") as temporary:
                release = download_verified_release(config, run_id, temporary)
                deployment.deploy(release, getattr(args, "retry", False))
