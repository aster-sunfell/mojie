import copy
import io
import tempfile
import unittest
import urllib.error
from pathlib import Path
from unittest.mock import MagicMock, patch

from mojie_ops.common import read_json, write_json
from mojie_ops.deployment import Deployment, deployment_lock
from mojie_ops.docker import DockerDriver, validate_initial_storage
from tests.fixtures import RELEASE


class FakeDriver:
    def __init__(self, failure=None):
        self.failure = failure
        self.calls = []
        self.content = {"old": {"chapter": "作者的正文"}, "new": {}}
        self.running = {"old"}
        self.active = False
        self.upstream = "old"

    def step(self, name):
        self.calls.append(name)
        if name == self.failure:
            raise RuntimeError("Injected failure at " + name)

    def gate(self, active):
        self.active = active
        self.step("gate-on" if active else "gate-off")

    def prepare(self, release, current):
        self.step("prepare")
        return {"project": "new", "port": 18089, "directory": "new"}

    def drain(self, current):
        self.step("drain")

    def freeze(self, current):
        self.step("freeze")
        self.running.discard("old")

    def fingerprint(self, current):
        return copy.deepcopy(self.content[current["project"]])

    def backup(self, current):
        self.step("backup")
        return "backup"

    def stop(self, record):
        self.step("stop-" + record["project"])
        self.running.discard(record["project"])

    def restore(self, candidate, backup):
        self.content["new"] = copy.deepcopy(self.content["old"])
        self.step("restore")

    def start(self, record):
        self.running.add(record["project"])
        if record["project"] == "new":
            self.content["new"]["migration"] = "new schema"
        self.step("start-" + record["project"])

    def resume(self, record):
        self.running.add(record["project"])
        self.step("resume-" + record["project"])

    def verify(self, record, expected=None):
        self.step("verify-" + record["project"])

    def verify_files(self, record, backup):
        self.step("files-" + record["project"])

    def switch(self, record):
        self.upstream = record["project"]
        self.step("switch-" + record["project"])

    def verify_gateway(self, record):
        self.step("gateway-" + record["project"])


class DeploymentTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.root = Path(self.temporary.name)
        self.current = {"project": "old", "port": 18088, "directory": "old"}
        write_json(
            self.root / "state.json",
            {
                "phase": "COMMITTED",
                "current": self.current,
                "currentRunNumber": 1,
                "failedReleases": [],
            },
        )

    def tearDown(self):
        self.temporary.cleanup()

    def test_every_precommit_failure_returns_to_unchanged_old_data(self):
        for phase in (
            "drain",
            "freeze",
            "backup",
            "restore",
            "start-new",
            "verify-new",
            "files-new",
            "switch-new",
            "gateway-new",
        ):
            with self.subTest(phase=phase):
                self.setUpState()
                driver = FakeDriver(phase)
                with self.assertRaises(RuntimeError):
                    Deployment(self.root, driver).deploy(RELEASE)
                state = read_json(self.root / "state.json")
                self.assertEqual("ROLLED_BACK", state["phase"])
                self.assertEqual({"chapter": "作者的正文"}, driver.content["old"])
                self.assertEqual({"old"}, driver.running)
                self.assertEqual("old", driver.upstream)
                self.assertFalse(driver.active)
                self.assertIn("42-1", state["failedReleases"])

    def setUpState(self):
        write_json(
            self.root / "state.json",
            {
                "phase": "COMMITTED",
                "current": self.current,
                "currentRunNumber": 1,
                "failedReleases": [],
            },
        )

    def test_success_retains_old_data_and_commits_before_unlock(self):
        driver = FakeDriver()
        deployment = Deployment(self.root, driver)
        original = driver.gate

        def gate(active):
            if not active:
                self.assertEqual("COMMITTED", read_json(deployment.state_path)["phase"])
                self.assertEqual("new", read_json(deployment.state_path)["current"]["project"])
            original(active)

        driver.gate = gate
        deployment.deploy(RELEASE)
        self.assertEqual({"new"}, driver.running)
        self.assertEqual({"chapter": "作者的正文"}, driver.content["old"])
        self.assertEqual("new", driver.upstream)

    def test_crash_at_each_precommit_phase_is_recovered_to_old(self):
        for phase in (
            "PREPARED",
            "DRAINING",
            "FROZEN",
            "CANDIDATE_READY",
            "SWITCHED",
            "ROLLING_BACK",
        ):
            with self.subTest(phase=phase):
                state = {
                    "phase": phase,
                    "current": self.current,
                    "previous": self.current,
                    "candidate": {"project": "new"},
                    "pendingRelease": RELEASE,
                }
                write_json(self.root / "state.json", state)
                driver = FakeDriver()
                driver.running = {"new"}
                Deployment(self.root, driver).recover()
                self.assertEqual({"old"}, driver.running)
                self.assertEqual("ROLLED_BACK", read_json(self.root / "state.json")["phase"])

    def test_committed_recovery_preserves_new_user_writes(self):
        driver = FakeDriver()
        deployment = Deployment(self.root, driver)
        deployment.deploy(RELEASE)
        driver.content["new"]["chapter"] = "发布后新保存的正文"
        deployment.recover()
        self.assertEqual("发布后新保存的正文", driver.content["new"]["chapter"])
        self.assertNotIn("resume-old", driver.calls)
        self.assertEqual("new", driver.upstream)

    def test_unlock_failure_after_commit_never_restores_old_data(self):
        driver = FakeDriver("gate-off")
        with self.assertRaises(RuntimeError):
            Deployment(self.root, driver).deploy(RELEASE)
        self.assertEqual("COMMITTED", read_json(self.root / "state.json")["phase"])
        self.assertTrue(driver.active)
        self.assertNotIn("resume-old", driver.calls)

    def test_rollback_stop_failure_keeps_maintenance_and_does_not_start_old(self):
        driver = FakeDriver("stop-new")
        deployment = Deployment(self.root, driver)
        state = {
            "phase": "FROZEN",
            "previous": self.current,
            "candidate": {"project": "new"},
            "pendingRelease": RELEASE,
        }
        with self.assertRaises(RuntimeError):
            deployment.rollback(state)
        self.assertTrue(driver.active)
        self.assertNotIn("resume-old", driver.calls)

    def test_replay_failed_release_and_concurrent_deploy_are_rejected(self):
        driver = FakeDriver()
        deployment = Deployment(self.root, driver)
        bad = dict(RELEASE, runNumber=1)
        with self.assertRaises(RuntimeError):
            deployment.deploy(bad)
        state = read_json(deployment.state_path)
        state["failedReleases"] = ["42-1"]
        write_json(deployment.state_path, state)
        with self.assertRaises(RuntimeError):
            deployment.deploy(RELEASE)
        with deployment_lock(self.root):
            with self.assertRaises(BlockingIOError):
                with deployment_lock(self.root):
                    pass
        self.assertEqual([], driver.calls)

    def storage_spec(self):
        return {
            "name": "live",
            "volumes": {
                name: {"name": "live_" + name} for name in ("mojie_objects", "mojie_pgdata")
            },
            "services": {
                service: {"volumes": [{"target": target, "type": "volume", "source": source}]}
                for service, target, source in [
                    ("seaweedfs", "/data", "mojie_objects"),
                    ("postgres", "/var/lib/postgresql", "mojie_pgdata"),
                ]
            },
        }

    def application_spec(self):
        spec = self.storage_spec()
        spec["networks"] = {"default": {"name": "live_default"}}
        spec["services"]["backend"] = {
            "environment": {"MOJIE_MAINTENANCE_FILE": "/run/control/maintenance"},
            "volumes": [
                {
                    "source": str(self.root / "control"),
                    "type": "bind",
                    "target": "/run/control",
                    "read_only": True,
                }
            ],
        }
        spec["services"]["nginx"] = {
            "ports": [
                {"host_ip": "127.0.0.1", "target": 80, "published": "18089", "protocol": "tcp"}
            ]
        }
        return spec

    def test_candidate_rejects_unsafe_mounts_and_exposed_ports(self):
        driver = DockerDriver({"root": str(self.root)})
        for change in ({"read_only": False}, {"source": "/unrelated"}, {"type": "volume"}):
            spec = self.application_spec()
            spec["services"]["backend"]["volumes"][0].update(change)
            with self.assertRaisesRegex(RuntimeError, "control"):
                driver.make_record(spec, "candidate", 18089, RELEASE["images"], "test")
        for change in ({"host_ip": "0.0.0.0"}, {"published": "18090"}):
            spec = self.application_spec()
            spec["services"]["nginx"]["ports"][0].update(change)
            with self.assertRaisesRegex(RuntimeError, "loopback"):
                driver.make_record(spec, "candidate", 18089, RELEASE["images"], "test")

    def test_candidate_does_not_share_resolved_network_names_or_mutate_host_config(self):
        driver = DockerDriver({"root": str(self.root)})
        spec = self.application_spec()
        saved = copy.deepcopy(spec)
        candidate = driver.make_record(spec, "candidate", 18089, RELEASE["images"], "test")
        output = read_json(candidate["compose"])
        self.assertEqual(spec, saved)
        self.assertEqual(
            output["services"]["backend"]["volumes"], saved["services"]["backend"]["volumes"]
        )
        self.assertEqual(output["services"]["nginx"]["ports"], saved["services"]["nginx"]["ports"])
        self.assertNotIn("name", output["networks"]["default"])
        self.assertEqual({}, output["volumes"]["mojie_objects"])
        self.assertTrue(all(service["restart"] == "no" for service in output["services"].values()))
        with patch.object(driver, "command", return_value=MagicMock()) as command:
            with patch.object(driver, "verify", return_value=None):
                driver.resume(candidate)
            command.assert_called_once_with(
                candidate, "start", "postgres", "seaweedfs", "backend", "nginx"
            )

    def test_initial_registration_rejects_shared_or_remapped_data(self):
        spec = self.storage_spec()
        validate_initial_storage(spec, "live")
        for options in (
            {"external": True},
            {"name": "shared_files"},
            {"driver_opts": {"device": "/shared"}},
            {"driver": "nfs"},
        ):
            candidate = copy.deepcopy(spec)
            candidate["volumes"]["mojie_objects"].update(options)
            with self.assertRaises(RuntimeError):
                validate_initial_storage(candidate, "live")
        candidate = copy.deepcopy(spec)
        candidate["services"]["seaweedfs"]["volumes"][0]["source"] = "other_files"
        with self.assertRaises(RuntimeError):
            validate_initial_storage(candidate, "live")

    def test_gateway_waits_for_reload_and_requires_the_selected_healthy_upstream(self):
        driver = DockerDriver({"root": str(self.root), "gatewayPort": 8088})
        maintenance = urllib.error.HTTPError(
            "http://localhost/", 503, "maintenance", {}, io.BytesIO("墨界正在维护".encode())
        )
        transient = urllib.error.HTTPError("http://localhost/probe", 502, "reload", {}, None)
        stale = MagicMock()
        stale.__enter__.return_value.headers = {"X-Mojie-Upstream": "http://127.0.0.1:18089"}
        healthy = MagicMock()
        healthy.__enter__.return_value.headers = {"X-Mojie-Upstream": "http://127.0.0.1:18088"}
        healthy.__enter__.return_value.read.return_value = b'{"data":{"status":"UP"}}'
        with (
            patch("mojie_ops.docker.http_json", return_value={"data": {"active": True}}),
            patch(
                "mojie_ops.docker.urllib.request.urlopen",
                side_effect=[maintenance, transient, stale, healthy],
            ) as calls,
            patch("mojie_ops.docker.time.sleep"),
        ):
            driver.verify_gateway(self.current)
        self.assertEqual(4, calls.call_count)
