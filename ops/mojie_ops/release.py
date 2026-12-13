"""Build, validate and verify GitHub release manifests."""

import json
import os
import re
from pathlib import Path

from .common import execute, read_json

SERVICES = {"backend": "backend", "web": "nginx"}
DIGEST = r"sha256:[0-9a-f]{64}"


def validate_release(value, repository):
    prefix = "ghcr.io/" + repository.lower()
    if value.get("schemaVersion") != 1 or value.get("repository") != repository:
        raise ValueError("Release schema or repository mismatch")
    if not re.fullmatch(r"[0-9a-f]{40}", value.get("commit", "")):
        raise ValueError("Invalid release commit")
    for name in ("runId", "runNumber", "runAttempt"):
        if type(value.get(name)) is not int or value[name] <= 0:
            raise ValueError("Invalid release sequence")
    contract = value.get("deploymentContract")
    if value.get("sourceRef") != "refs/heads/main" or contract != 4:
        raise ValueError("Unsupported deployment contract or source branch")
    images = value.get("images", {})
    if set(images) != set(SERVICES):
        raise ValueError(
            "A release must contain exactly the images required by its deployment contract"
        )
    for name, ref in images.items():
        if not isinstance(ref, str) or not re.fullmatch(
            re.escape(prefix + "-" + name + "@") + DIGEST, ref
        ):
            raise ValueError("Unapproved image repository or mutable image reference")
    return value


def release_id(release):
    return f"{release['runId']}-{release['runAttempt']}"


def download_verified_release(config, run_id, destination):
    repository = config["repository"]
    run = json.loads(execute(["gh", "api", f"repos/{repository}/actions/runs/{run_id}"]).stdout)
    if (
        run["conclusion"] != "success"
        or run["head_branch"] != "main"
        or run["event"] not in {"push", "workflow_dispatch"}
        or run["path"] != ".github/workflows/images.yml"
    ):
        raise RuntimeError("Only successful main image workflows may be deployed")
    execute(
        [
            "gh",
            "run",
            "download",
            str(run_id),
            "--repo",
            repository,
            "--name",
            "deployment-release",
            "--dir",
            str(destination),
        ]
    )
    manifest = Path(destination) / "release.json"
    execute(
        [
            "gh",
            "attestation",
            "verify",
            str(manifest),
            "--repo",
            repository,
            "--signer-workflow",
            repository + "/.github/workflows/images.yml",
            "--source-ref",
            "refs/heads/main",
            "--source-digest",
            run["head_sha"],
            "--deny-self-hosted-runners",
        ]
    )
    release = validate_release(read_json(manifest), repository)
    if (
        release["runId"] != int(run_id)
        or release["runNumber"] != run["run_number"]
        or release["runAttempt"] != run["run_attempt"]
        or release["commit"] != run["head_sha"]
    ):
        raise RuntimeError("Attested release does not match the selected workflow run")
    return release


def create_release(parts: Path, output: Path) -> None:
    images = {}
    for name in ("backend", "web"):
        part = json.loads((parts / (name + ".json")).read_text())
        if set(part) != {name}:
            raise ValueError("Unexpected image artifact")
        images.update(part)
    release = {
        "schemaVersion": 1,
        "deploymentContract": 4,
        "repository": os.environ["GITHUB_REPOSITORY"],
        "commit": os.environ["GITHUB_SHA"],
        "sourceRef": os.environ["GITHUB_REF"],
        "runId": int(os.environ["GITHUB_RUN_ID"]),
        "runNumber": int(os.environ["GITHUB_RUN_NUMBER"]),
        "runAttempt": int(os.environ["GITHUB_RUN_ATTEMPT"]),
        "migrationPolicy": "isolated-copy",
        "images": images,
    }
    validate_release(release, release["repository"])
    output.write_text(json.dumps(release, indent=2) + "\n")


def pending_run(repository: str, state: dict):
    runs = json.loads(
        execute(
            [
                "gh",
                "api",
                f"repos/{repository}/actions/workflows/images.yml/runs?branch=main&status=success&per_page=20",
            ]
        ).stdout
    )["workflow_runs"]
    runs = [
        run
        for run in runs
        if run["event"] in {"push", "workflow_dispatch"}
        and run["run_number"] > state.get("currentRunNumber", 0)
    ]
    if not runs:
        return None
    run = max(runs, key=lambda value: value["run_number"])
    if f"{run['id']}-{run['run_attempt']}" in state.get("failedReleases", []):
        return None
    return run["id"]
