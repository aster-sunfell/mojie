"""Persistent deployment state machine and recovery on the Linux host."""

import contextlib
import fcntl
import json
import time
from enum import Enum
from pathlib import Path

from .common import read_json, write_json
from .release import release_id


class Phase(str, Enum):
    PREPARED = "PREPARED"
    DRAINING = "DRAINING"
    FROZEN = "FROZEN"
    CANDIDATE_READY = "CANDIDATE_READY"
    SWITCHED = "SWITCHED"
    ROLLING_BACK = "ROLLING_BACK"
    COMMITTED = "COMMITTED"
    ROLLED_BACK = "ROLLED_BACK"


STABLE_PHASES = {Phase.COMMITTED, Phase.ROLLED_BACK}
PRECOMMIT = {
    Phase.PREPARED,
    Phase.DRAINING,
    Phase.FROZEN,
    Phase.CANDIDATE_READY,
    Phase.SWITCHED,
    Phase.ROLLING_BACK,
}


class Deployment:
    def __init__(self, root, driver):
        self.root = Path(root)
        self.driver = driver
        self.state_path = self.root / "state.json"

    def save(self, state: dict) -> None:
        write_json(self.state_path, state)
        print(
            json.dumps(
                {"phase": state["phase"], "project": state.get("current", {}).get("project")},
                ensure_ascii=False,
            ),
            flush=True,
        )

    def deploy(self, release: dict, retry: bool = False) -> dict:
        state = read_json(self.state_path)
        if state["phase"] not in STABLE_PHASES:
            raise RuntimeError("Interrupted deployment requires recover before another update")
        number = release["runNumber"]
        if number <= state.get("currentRunNumber", 0):
            raise RuntimeError("Refusing an automatic downgrade or replay")
        identity = release_id(release)
        if identity in state.get("failedReleases", []) and not retry:
            raise RuntimeError("Release previously failed; explicit retry is required")
        current = state["current"]
        candidate = self.driver.prepare(release, current)
        state.update(
            phase=Phase.PREPARED, previous=current, candidate=candidate, pendingRelease=release
        )
        self.save(state)
        try:
            self.driver.gate(True)
            state["phase"] = Phase.DRAINING
            self.save(state)
            self.driver.drain(current)
            self.driver.freeze(current)
            state["phase"] = Phase.FROZEN
            self.save(state)
            expected = self.driver.fingerprint(current)
            state["backup"] = self.driver.backup(current)
            state["expectedContent"] = expected
            self.save(state)
            self.driver.stop(current)
            self.driver.restore(candidate, state["backup"])
            self.driver.start(candidate)
            self.driver.verify(candidate, expected)
            self.driver.verify_files(candidate, state["backup"])
            state["phase"] = Phase.CANDIDATE_READY
            self.save(state)
            self.driver.switch(candidate)
            state["phase"] = Phase.SWITCHED
            self.save(state)
            self.driver.verify_gateway(candidate)
            # Once this record is durable, recovery MUST preserve candidate data.
            state.update(
                phase=Phase.COMMITTED,
                current=candidate,
                currentRunNumber=number,
                currentRelease=release,
                committedAt=time.time(),
            )
            self.save(state)
            self.driver.gate(False)
        except Exception:
            if state["phase"] == Phase.COMMITTED:
                # It is unsafe to assume no user writes have reached this version.
                self.driver.gate(True)
                raise RuntimeError(
                    "Release committed; recover current environment without reverting its data"
                ) from None
            self.rollback(state)
            raise
        return state

    def rollback(self, state: dict) -> None:
        self.driver.gate(True)
        state["phase"] = Phase.ROLLING_BACK
        self.save(state)
        # If stopping candidate fails, leave maintenance enabled and do not start old writers.
        self.driver.stop(state["candidate"])
        previous = state["previous"]
        self.driver.resume(previous)
        self.driver.verify(previous)
        self.driver.switch(previous)
        self.driver.verify_gateway(previous)
        failed = state.setdefault("failedReleases", [])
        identity = release_id(state["pendingRelease"])
        if identity not in failed:
            failed.append(identity)
        state.update(phase=Phase.ROLLED_BACK, current=previous)
        self.save(state)
        self.driver.gate(False)

    def recover(self) -> None:
        state = read_json(self.state_path)
        self.driver.gate(True)
        if state["phase"] in PRECOMMIT:
            self.rollback(state)
        elif state["phase"] in STABLE_PHASES:
            # Stop retained environments even if an operator started one manually.
            for record in (state.get("previous"), state.get("candidate")):
                if record and record["project"] != state["current"]["project"]:
                    self.driver.stop(record)
            self.driver.start(state["current"])
            self.driver.verify(state["current"])
            self.driver.switch(state["current"])
            self.driver.verify_gateway(state["current"])
            self.driver.gate(False)
        else:
            raise RuntimeError("Unknown deployment phase; maintenance remains enabled")


@contextlib.contextmanager
def deployment_lock(root):
    root = Path(root)
    root.mkdir(parents=True, exist_ok=True, mode=0o700)
    with (root / "deployment.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield
