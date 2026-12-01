"""FR-19: cleartext only to the tailnet, checked on network_security_config.xml."""

import importlib.util
import pathlib

import pytest

_ROOT = pathlib.Path(__file__).resolve().parents[2]
_SCRIPT = _ROOT / "scripts" / "check_network_config.py"
_spec = importlib.util.spec_from_file_location("check_network_config", _SCRIPT)
assert _spec is not None and _spec.loader is not None
check_network_config = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(check_network_config)
main = check_network_config.main

GOOD = """<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <base-config cleartextTrafficPermitted="false" />
    <domain-config cleartextTrafficPermitted="true">
        <domain includeSubdomains="true">ts.net</domain>
    </domain-config>
</network-security-config>
"""

BAD = {
    "base_permits_cleartext": GOOD.replace(
        '<base-config cleartextTrafficPermitted="false" />',
        '<base-config cleartextTrafficPermitted="true" />',
    ),
    "base_missing": GOOD.replace('<base-config cleartextTrafficPermitted="false" />', ""),
    "second_domain": GOOD.replace(
        "</domain-config>",
        '</domain-config>\n    <domain-config cleartextTrafficPermitted="true">'
        "<domain>example.org</domain></domain-config>",
    ),
    "second_domain_same_config": GOOD.replace(
        "ts.net</domain>", "ts.net</domain><domain>example.org</domain>"
    ),
    "no_include_subdomains": GOOD.replace(' includeSubdomains="true"', ""),
}


def _write(tmp_path: pathlib.Path, text: str) -> str:
    path = tmp_path / "network_security_config.xml"
    path.write_text(text, encoding="utf-8")
    return str(path)


def test_fr19_repository_file_passes() -> None:
    path = _ROOT / "learnApp/src/androidMain/res/xml/network_security_config.xml"
    assert main([str(path)]) == 0


def test_fr19_good_fixture_passes(tmp_path: pathlib.Path) -> None:
    assert main([_write(tmp_path, GOOD)]) == 0


@pytest.mark.parametrize("name", sorted(BAD))
def test_fr19_cleartext_only_to_the_tailnet(
    tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str], name: str
) -> None:
    assert main([_write(tmp_path, BAD[name])]) == 1
    assert "::error" in capsys.readouterr().out


def test_fr19_missing_file_fails(
    tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str]
) -> None:
    assert main([str(tmp_path / "missing.xml")]) == 1
    assert "missing" in capsys.readouterr().out
