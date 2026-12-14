import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from mojie_ops.common import ROOT, read_json, write_json
from mojie_ops.config import GATEWAY_COMPOSE, load_config
from mojie_ops.docker import DockerDriver


class HostConfigTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.path = Path(work.name) / "deploy.json"
        self.config = read_json(ROOT / "ops/config/deploy.example.json")
        self.config.update(root=work.name, envFile=work.name + "/production.env")

    def test_gateway_uses_the_production_compose_and_env(self):
        write_json(self.path, self.config)
        service = {
            "container_name": "custom-gateway",
            "environment": {"MOJIE_GATEWAY_PORT": "9000"},
        }
        with patch(
            "mojie_ops.config.resolve_config", return_value={"services": {"gateway": service}}
        ) as resolve:
            config = load_config(self.path)
        command, env = resolve.call_args.args
        self.assertEqual(
            command,
            ["docker", "compose", "--env-file", self.config["envFile"], "-f", str(GATEWAY_COMPOSE)],
        )
        self.assertEqual(env["MOJIE_CONTROL_DIR"], str(self.path.parent / "control"))
        self.assertEqual(config["gatewayContainer"], "custom-gateway")
        self.assertEqual(config["gatewayPort"], 9000)
        self.assertEqual(config["applicationPorts"], [18088, 18089])

    def test_existing_explicit_host_settings_still_work_offline(self):
        self.config.update(
            gatewayPort=9900,
            gatewayContainer="old-gateway",
            applicationPorts=[9101, 9102],
            drainTimeoutSeconds=0,
            minFreeBytes=0,
        )
        write_json(self.path, self.config)
        with patch("mojie_ops.config.execute") as execute:
            config = load_config(self.path)
        execute.assert_not_called()
        self.assertEqual(config, self.config)
        driver = DockerDriver(config)
        self.assertEqual(driver.next_port({"port": 9101}), 9102)
        self.assertEqual(driver.application_env(9102)["MOJIE_HTTP_PORT"], "9102")

    def test_invalid_settings_are_rejected(self):
        self.config.update(gatewayPort=8088, gatewayContainer="fixture")
        for key, bad in [
            ("applicationPorts", [9000]),
            ("applicationPorts", [9000, 9000]),
            ("applicationPorts", [8088, 9000]),
            ("applicationPorts", [False, 9000]),
            ("gatewayPort", 65536),
            ("gatewayContainer", ""),
            ("root", "relative"),
            ("minFreeBytes", -1),
            ("drainTimeoutSeconds", "360"),
            ("repository", "bad"),
        ]:
            with self.subTest(key=key, value=bad):
                write_json(self.path, self.config | {key: bad})
                with self.assertRaises(ValueError):
                    load_config(self.path)
