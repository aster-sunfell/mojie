import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from mojie_ops import backup, storage


class BackupFailureTest(unittest.TestCase):
    def test_context_only_backup_stops_and_recovers_only_existing_writers(self):
        with tempfile.TemporaryDirectory() as directory:

            def check_output(command, **kwargs):
                if "--services" in command:
                    return "backend\n"
                if "psql" in command:
                    return '{"versions":[],"files":[]}'
                return "container"

            def run(command, **kwargs):
                if "pg_dump" in command:
                    raise subprocess.CalledProcessError(1, command)

            with (
                patch.object(backup.subprocess, "check_output", side_effect=check_output),
                patch.object(backup.subprocess, "run", side_effect=run) as calls,
            ):
                with self.assertRaises(subprocess.CalledProcessError):
                    backup.backup(["docker", "compose"], Path(directory) / "backup")
                commands = [call.args[0] for call in calls.call_args_list]
                self.assertIn(["docker", "compose", "stop", "-t", "60", "backend"], commands)
                self.assertIn(["docker", "compose", "start", "backend"], commands)
                self.assertFalse(any("skill-executor" in command for command in commands))

    def test_file_validation_detects_startup_damage(self):
        sha = "d" * 64
        key = "skills/packages/ready/" + sha
        manifest = {
            "versions": [{"id": "ready", "status": "READY"}],
            "files": [{"version_id": "ready", "mime": "text/plain", "hash": sha, "size_bytes": 18}],
            "objects": {key: {"size": 18, "sha256": sha}},
        }
        storage.verify_references(manifest)
        manifest["objects"][key]["sha256"] = "0" * 64
        with self.assertRaisesRegex(ValueError, "corrupt Skill object"):
            storage.verify_references(manifest)

    def test_failed_backup_has_no_complete_marker_and_keep_stopped_does_not_resume(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "backup"

            def check_output(command, **kwargs):
                if "psql" in command:
                    return '{"versions":[],"files":[]}'
                if "--services" in command:
                    return "backend\n"
                return "container"

            def run(command, **kwargs):
                if "seaweedfs" in command:
                    raise subprocess.CalledProcessError(1, command)

            with (
                patch.object(backup.subprocess, "check_output", side_effect=check_output),
                patch.object(backup.subprocess, "run", side_effect=run) as calls,
            ):
                with self.assertRaises(subprocess.CalledProcessError):
                    backup.backup(["docker", "compose"], output, keep_stopped=True)
                self.assertFalse((output / "complete.json").exists())
                self.assertFalse(any("start" in call.args[0] for call in calls.call_args_list))
                self.assertTrue(any("seaweedfs" in call.args[0] for call in calls.call_args_list))

    def test_corruption_is_rejected_before_starting_restore_services(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name in backup.BACKUP_FILES:
                (root / name).write_bytes(b"fixture")
            files = {name: backup.file_info(root / name) for name in backup.BACKUP_FILES}
            (root / "complete.json").write_text(json.dumps({"schemaVersion": 3, "files": files}))
            backup.verify_backup(root)
            for name in backup.BACKUP_FILES:
                with self.subTest(name=name), patch("mojie_ops.backup.execute") as execute:
                    (root / name).write_bytes(b"changed")
                    with self.assertRaisesRegex(RuntimeError, "corrupt backup"):
                        backup.restore(["docker", "compose"], root)
                    execute.assert_not_called()
                    (root / name).write_bytes(b"fixture")
