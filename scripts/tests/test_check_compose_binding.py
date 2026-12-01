"""Tests for scripts/check_compose_binding.py (stdlib unittest, NFR-03)."""

import io
import json
import sys
import unittest
from contextlib import redirect_stdout
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1]
FIXTURES = Path(__file__).resolve().parent / "fixtures"
sys.path.insert(0, str(SCRIPTS))

import check_compose_binding as ccb

IP = "100.100.100.100"


def load(name):
    return json.loads((FIXTURES / name).read_text())


class ProblemsTest(unittest.TestCase):
    def test_good_config_has_no_problems(self):
        self.assertEqual(ccb.problems(load("compose_good.json"), IP), [])

    def test_all_interfaces_binding_names_the_service(self):
        found = ccb.problems(load("compose_all_interfaces.json"), IP)
        self.assertTrue(found)
        self.assertTrue(all("api" in p for p in found), found)

    def test_missing_host_ip_names_the_service(self):
        found = ccb.problems(load("compose_missing_host_ip.json"), IP)
        self.assertTrue(found)
        self.assertIn("api", found[0])

    def test_published_db_names_the_service(self):
        found = ccb.problems(load("compose_db_published.json"), IP)
        self.assertTrue(any(p.startswith("db:") for p in found), found)

    def test_api_must_publish_8000(self):
        config = load("compose_good.json")
        config["services"]["api"]["ports"] = []
        self.assertTrue(any("8000" in p for p in ccb.problems(config, IP)))

    def test_api_must_publish_only_8000(self):
        config = load("compose_good.json")
        extra = dict(config["services"]["api"]["ports"][0], published="9000", target=9000)
        config["services"]["api"]["ports"].append(extra)
        found = ccb.problems(config, IP)
        self.assertTrue(any(p.startswith("api:") and "9000" in p for p in found), found)

    def test_other_address_is_rejected(self):
        self.assertTrue(ccb.problems(load("compose_good.json"), "100.64.0.9"))

    def test_host_network_mode_is_rejected(self):
        config = load("compose_good.json")
        config["services"]["db"]["network_mode"] = "host"
        self.assertTrue(any(p.startswith("db:") for p in ccb.problems(config, IP)))

    def test_key_in_api_names_api_and_the_key(self):
        found = ccb.problems(load("compose_key_in_api.json"), IP)
        self.assertTrue(any(p.startswith("api:") and "ANTHROPIC_API_KEY" in p for p in found), found)

    def test_key_in_a_list_environment_is_found(self):
        config = load("compose_good.json")
        config["services"]["db"]["environment"] = ["POSTGRES_PASSWORD=x", "ANTHROPIC_API_KEY=x"]
        self.assertTrue(any(p.startswith("db:") for p in ccb.problems(config, IP)))

    def test_worker_must_not_publish_a_port(self):
        found = ccb.problems(load("compose_worker_published.json"), IP)
        self.assertTrue(any(p.startswith("worker:") for p in found), found)

    def test_worker_runs_the_loop_from_the_backend_image(self):
        for field, value in (("image", "other"), ("command", ["sh"])):
            with self.subTest(field=field):
                config = load("compose_good.json")
                config["services"]["worker"][field] = value
                found = ccb.problems(config, IP)
                self.assertTrue(any(p.startswith("worker:") for p in found), found)

    def test_grader_must_not_publish_a_port(self):
        found = ccb.problems(load("compose_grader_published.json"), IP)
        self.assertTrue(any(p.startswith("grader:") for p in found), found)

    def test_grader_runs_the_grade_loop_from_the_backend_image(self):
        found = ccb.problems(load("compose_grader_command.json"), IP)
        self.assertTrue(any(p.startswith("grader:") and "grade-loop" in p for p in found), found)
        config = load("compose_good.json")
        config["services"]["grader"]["image"] = "other"
        found = ccb.problems(config, IP)
        self.assertTrue(any(p.startswith("grader:") for p in found), found)

    def test_key_holders_must_not_set_an_entrypoint(self):
        found = ccb.problems(load("compose_grader_entrypoint.json"), IP)
        self.assertEqual(found, ["grader: must not set an entrypoint"])
        config = load("compose_good.json")
        config["services"]["worker"]["entrypoint"] = ["sh"]
        self.assertEqual(ccb.problems(config, IP), ["worker: must not set an entrypoint"])

    def test_only_the_worker_and_the_grader_hold_the_key(self):
        found = ccb.problems(load("compose_key_in_extra.json"), IP)
        self.assertEqual(
            found, ["extra: ANTHROPIC_API_KEY may be given only to the worker and the grader"]
        )

    def test_grader_is_optional(self):
        config = load("compose_good.json")
        del config["services"]["grader"]
        self.assertEqual(ccb.problems(config, IP), [])

    def test_worker_is_optional(self):
        config = load("compose_good.json")
        del config["services"]["worker"]
        self.assertEqual(ccb.problems(config, IP), [])

    def test_missing_services_are_reported(self):
        self.assertTrue(ccb.problems({"services": {}}, IP))


class MainTest(unittest.TestCase):
    def run_main(self, fixture, ip=IP):
        out = io.StringIO()
        stdin = io.StringIO((FIXTURES / fixture).read_text())
        with redirect_stdout(out):
            code = ccb.main(["--tailscale-ip", ip] if ip else [], stdin=stdin, env={})
        return code, out.getvalue()

    def test_exit_0_for_good_config(self):
        self.assertEqual(self.run_main("compose_good.json")[0], 0)

    def test_exit_1_and_names_service_for_bad_configs(self):
        for fixture, service in [
            ("compose_all_interfaces.json", "api"),
            ("compose_missing_host_ip.json", "api"),
            ("compose_db_published.json", "db"),
            ("compose_key_in_api.json", "api"),
            ("compose_worker_published.json", "worker"),
            ("compose_grader_published.json", "grader"),
            ("compose_grader_command.json", "grader"),
            ("compose_key_in_extra.json", "extra"),
            ("compose_grader_entrypoint.json", "grader"),
        ]:
            with self.subTest(fixture=fixture):
                code, out = self.run_main(fixture)
                self.assertEqual(code, 1)
                self.assertIn(service, out)

    def test_tailscale_ip_is_required(self):
        code, out = self.run_main("compose_good.json", ip=None)
        self.assertEqual(code, 2)
        self.assertIn("TAILSCALE_IP", out)

    def test_tailscale_ip_from_env(self):
        out = io.StringIO()
        stdin = io.StringIO((FIXTURES / "compose_good.json").read_text())
        with redirect_stdout(out):
            code = ccb.main([], stdin=stdin, env={"TAILSCALE_IP": IP})
        self.assertEqual(code, 0)


if __name__ == "__main__":
    unittest.main()
