import subprocess
import time
import uuid
from datetime import UTC, datetime
from pathlib import Path

import httpx

from .client import API, PreflightError
from .datasets import ROOT, Sample, digest
from .graders.rules import grade
from .graders.trace import evidence
from .report import now, save, summarize


def git(*args):
    try:
        return subprocess.check_output(
            ["git", *args], cwd=ROOT, text=True, stderr=subprocess.DEVNULL
        ).strip()
    except (OSError, subprocess.CalledProcessError):
        return None


def execute(api: API, sample: Sample, entry, checkpoint, limit):
    inputs = sample.case.input
    project = api.post("/projects", {"title": "评测 " + entry["attemptId"]})["id"]
    entry["projectId"] = project
    checkpoint()
    ids = api.prepare(project, sample.work)
    entry["resources"] = ids
    conversation = api.post(f"/projects/{project}/conversations")["id"]
    entry["conversationId"] = conversation
    with api.skill(inputs.skill) as skill:
        for index, message in enumerate([*inputs.turns, inputs.message]):
            final = index == len(inputs.turns)
            mention = skill if final else None
            if mention:
                message = message.replace("{skill}", "$" + mention["name"])
            # The user's default model can change between conversation turns.
            api.preflight()
            job_id = api.submit(conversation, message, mention)
            turn = {"message": message, "replyJobId": job_id}
            entry["turns"].append(turn)
            checkpoint()
            job = api.observe(job_id, limit)
            turn.update(
                status=job["status"],
                analysis=job.get("analysis"),
                processDurationMs=job.get("processDurationMs"),
            )
            checkpoint()
            turn.update(evidence(api.trace(job_id), ids))
            if turn["modelId"] != api.model:
                raise PreflightError("Persisted model ID changed during execution")
            if job["status"] != "SUCCEEDED":
                entry["error"] = turn["errorCode"] or job["status"]
                return "job_failure"
            turn["proposals"] = [
                api.get("/edit-proposals/" + p["proposalId"]) for p in job["proposals"]
            ]
            if not final and turn["proposals"]:
                entry["checks"] = {"noDraftsBeforeFinalTurn": False}
                return "rule_failure"
        entry["checks"] = grade(sample, ids, turn, skill)
        return "pass" if all(entry["checks"].values()) else "rule_failure"


def attempt(api, sample, number, directory, limit):
    case = sample.case
    label = f"{case.id}-{number:03d}"
    print("RUN", label, flush=True)
    path = directory / "cases" / f"{label}.json"
    entry = {
        "attemptId": label,
        "caseId": case.id,
        "suite": sample.suite,
        "badCases": sample.incidents,
        "work": sample.work.model_dump(),
        "skill": case.input.skill.model_dump() if case.input.skill else None,
        "revision": case.revision,
        "startedAt": now(),
        "outcome": "running",
        "turns": [],
        "reviews": [],
        "expected": case.expected.model_dump(),
        "criteria": case.criteria,
        "rubric": sample.rubric,
    }

    def checkpoint():
        save(path, entry)

    checkpoint()
    start = time.monotonic()
    try:
        entry["outcome"] = execute(api, sample, entry, checkpoint, limit)
    except TimeoutError:
        entry.update(outcome="observation_timeout", error="Job may still be running")
    except PreflightError as error:
        entry.update(outcome="configuration_error", error=str(error))
        raise
    except httpx.HTTPStatusError as error:
        entry.update(
            outcome="harness_error",
            error=f"HTTP {error.response.status_code} {error.request.url.path}",
        )
        if error.response.status_code in (401, 403) or error.request.url.path.endswith(
            "/trace"
        ):
            raise PreflightError(
                "Check session and diagnostic trace access before continuing"
            ) from error
    except (httpx.RequestError, KeyError, ValueError, TypeError) as error:
        # Never copy arbitrary response bodies, token values or request headers into logs.
        entry.update(outcome="harness_error", error=type(error).__name__)
    finally:
        entry["elapsedSeconds"] = round(time.monotonic() - start, 3)
        checkpoint()
    print(label, entry["outcome"], entry.get("error", ""), flush=True)
    return entry


def run(api, samples, repeat, output=None, limit=360, application_commit=None):
    capabilities = api.preflight()
    run_id = datetime.now(UTC).strftime("%Y%m%d_%H%M%S_") + uuid.uuid4().hex[:8]
    directory = output or ROOT / "results" / run_id
    directory.mkdir(mode=0o700, parents=True, exist_ok=False)
    (directory / "cases").mkdir()
    code = Path(__file__).parent
    rules = sorted((code / "graders").glob("*.py"))
    cases = {
        s.case.id: {"revision": s.case.revision, "hash": s.fingerprint} for s in samples
    }
    status = git("status", "--porcelain", "--", ".")
    manifest = {
        "runId": run_id,
        "startedAt": now(),
        "model": api.model,
        "capabilities": capabilities,
        "applicationCommit": application_commit,
        "evalCommit": git("rev-parse", "HEAD"),
        "evalDirty": bool(status) if status is not None else None,
        "graderHash": digest([p.read_text() for p in rules]),
        "cases": cases,
        "datasetHash": digest(cases),
        "repeat": repeat,
        "observationSeconds": limit,
        "promptHashes": [],
        "toolSchemaHashes": [],
    }
    save(directory / "manifest.json", manifest)
    print("RESULTS", directory, flush=True)
    prompts, schemas = set(), set()
    try:
        for sample in samples:
            for n in range(1, repeat + 1):
                entry = attempt(api, sample, n, directory, limit)
                for turn in entry["turns"]:
                    if turn.get("promptHash"):
                        prompts.add(turn["promptHash"])
                    if turn.get("toolSchemaHash"):
                        schemas.add(turn["toolSchemaHash"])
    except PreflightError:
        manifest["abortedAt"] = now()
        summarize(directory)
        raise
    else:
        manifest["finishedAt"] = now()
    finally:
        manifest.update(promptHashes=sorted(prompts), toolSchemaHashes=sorted(schemas))
        save(directory / "manifest.json", manifest)
    summary = summarize(directory)
    return 0 if summary["total"]["technicalPasses"] == len(samples) * repeat else 1
