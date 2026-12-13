import copy
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from mojie_ops.cli import main
from mojie_ops.common import read_json, write_json
from mojie_ops.release import download_verified_release, pending_run, validate_release
from tests.fixtures import RELEASE


class ReleaseManifestTest(unittest.TestCase):
    def test_ci_assembles_a_complete_context_only_release(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name, reference in RELEASE["images"].items():
                write_json(root / (name + ".json"), {name: reference})
            output = root / "release.json"
            with patch.dict(
                "os.environ",
                {
                    "GITHUB_REPOSITORY": RELEASE["repository"],
                    "GITHUB_SHA": RELEASE["commit"],
                    "GITHUB_REF": RELEASE["sourceRef"],
                    "GITHUB_RUN_ID": "42",
                    "GITHUB_RUN_NUMBER": "2",
                    "GITHUB_RUN_ATTEMPT": "1",
                },
            ):
                main(["create-release", "--parts", directory, "--output", str(output)])
            result = validate_release(read_json(output), RELEASE["repository"])
            self.assertEqual(4, result["deploymentContract"])
            self.assertEqual({"backend", "web"}, set(result["images"]))

    def test_manifest_rejects_mutable_images_other_repositories_and_partial_builds(self):
        self.assertEqual(RELEASE, validate_release(copy.deepcopy(RELEASE), "owner/mojie"))
        for field, value in (
            ("repository", "attacker/mojie"),
            ("sourceRef", "refs/pull/1/merge"),
            ("deploymentContract", 3),
            ("deploymentContract", 1),
        ):
            bad = dict(RELEASE, **{field: value})
            with self.assertRaises(ValueError):
                validate_release(bad, "owner/mojie")
        for reference in (
            "ghcr.io/owner/mojie-web:latest",
            "ghcr.io/attacker/mojie-web@sha256:" + "b" * 64,
        ):
            bad = copy.deepcopy(RELEASE)
            bad["images"]["web"] = reference
            with self.assertRaises(ValueError):
                validate_release(bad, "owner/mojie")
        bad = copy.deepcopy(RELEASE)
        del bad["images"]["backend"]
        with self.assertRaises(ValueError):
            validate_release(bad, "owner/mojie")

    @patch("mojie_ops.release.execute")
    def test_poll_ignores_untrusted_runs_and_does_not_retry_failed_attempts(self, execute):
        run = {"event": "push", "id": 42, "run_number": 2, "run_attempt": 1}
        runs = [run, dict(run, event="pull_request", run_number=3, id=43)]
        execute.return_value.stdout = json.dumps({"workflow_runs": runs})
        self.assertEqual(42, pending_run("owner/mojie", {"currentRunNumber": 1}))
        self.assertIsNone(pending_run("owner/mojie", {"currentRunNumber": 2}))
        self.assertIsNone(pending_run("owner/mojie", {"failedReleases": ["42-1"]}))

    @patch("mojie_ops.release.execute")
    def test_release_must_match_the_verified_workflow_attempt(self, execute):
        run = {
            "conclusion": "success",
            "event": "push",
            "head_branch": "main",
            "path": ".github/workflows/images.yml",
            "head_sha": RELEASE["commit"],
            "run_number": 2,
            "run_attempt": 1,
        }
        execute.return_value.stdout = json.dumps(run)
        config = {"repository": RELEASE["repository"]}
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "release.json"
            write_json(path, RELEASE)
            self.assertEqual(RELEASE, download_verified_release(config, 42, directory))
            verify = execute.call_args.args[0]
            self.assertEqual(["gh", "attestation", "verify", str(path)], verify[:4])
            self.assertEqual(RELEASE["commit"], verify[verify.index("--source-digest") + 1])
            write_json(path, dict(RELEASE, runAttempt=2))
            with self.assertRaisesRegex(RuntimeError, "does not match"):
                download_verified_release(config, 42, directory)
