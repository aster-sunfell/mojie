import io
import json
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import patch

from mojie_ops.cli import main
from mojie_ops.common import ROOT, write_json


class CommandTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        path = self.root / "config.json"
        write_json(
            path,
            {
                "root": str(self.root),
                "repository": "owner/mojie",
                "composeFile": "/opt/mojie/deploy/compose.prod.yaml",
                "envFile": "/etc/mojie/production.env",
            },
        )
        self.args = ["--config", str(path)]

    def test_status_reads_existing_host_state_without_printing_secrets(self):
        public = {"phase": "COMMITTED", "failedReleases": ["41-1"], "currentRunNumber": 42}
        write_json(self.root / "state.json", dict(public, current={"compose": "private"}))
        with redirect_stdout(io.StringIO()) as output:
            main([*self.args, "status"])
        self.assertEqual(json.loads(output.getvalue()), public)

    @patch(
        "mojie_ops.config.resolve_config",
        return_value={
            "services": {
                "gateway": {
                    "container_name": "fixture",
                    "environment": {"MOJIE_GATEWAY_PORT": "18080"},
                }
            }
        },
    )
    def test_poll_recovers_interruption_before_looking_for_new_work(self, resolve):
        path = self.root / "state.json"
        write_json(path, {"phase": "FROZEN"})
        recovered = {"phase": "ROLLED_BACK", "failedReleases": ["42-1"]}
        with (
            patch(
                "mojie_ops.cli.Deployment.recover", side_effect=lambda: write_json(path, recovered)
            ) as recover,
            patch("mojie_ops.cli.pending_run", return_value=None) as pending,
            patch("mojie_ops.cli.download_verified_release") as download,
        ):
            main([*self.args, "poll"])
        resolve.assert_called_once()
        recover.assert_called_once()
        pending.assert_called_once_with("owner/mojie", recovered)
        download.assert_not_called()

    def test_local_backup_refuses_a_running_backend(self):
        with (
            patch("mojie_ops.backup.socket.create_server", side_effect=OSError) as guard,
            patch("mojie_ops.cli.backup") as backup,
            self.assertRaisesRegex(RuntimeError, "Stop the local backend"),
        ):
            main(
                [
                    "backup",
                    "--compose-file",
                    str(ROOT / "deploy/compose.yaml"),
                    "--output",
                    str(self.root / "backup"),
                ]
            )
        guard.assert_called_once_with(("127.0.0.1", 8080))
        backup.assert_not_called()
