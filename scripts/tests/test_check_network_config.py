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

MANIFEST = """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:networkSecurityConfig="@xml/network_security_config" />
</manifest>
"""

NESTED_OK = GOOD.replace(
    "</domain-config>",
    '    <domain-config cleartextTrafficPermitted="false">'
    "<domain>secure.ts.net</domain></domain-config>\n    </domain-config>",
)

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
    "nested_inherits_cleartext": GOOD.replace(
        "</domain-config>",
        "    <domain-config><domain>example.org</domain></domain-config>\n    </domain-config>",
    ),
    "user_certificates": GOOD.replace(
        "</domain-config>",
        '    <trust-anchors><certificates src="user" /></trust-anchors>\n    </domain-config>',
    ),
    "user_certificates_in_debug_overrides": GOOD.replace(
        "</network-security-config>",
        '    <debug-overrides><trust-anchors><certificates src="user" /></trust-anchors>'
        "</debug-overrides>\n</network-security-config>",
    ),
    "override_pins": GOOD.replace(
        "</domain-config>",
        '    <trust-anchors><certificates src="system" overridePins="true" /></trust-anchors>\n'
        "    </domain-config>",
    ),
}


def _write(tmp_path: pathlib.Path, text: str, manifest: str = MANIFEST) -> list[str]:
    config = tmp_path / "network_security_config.xml"
    config.write_text(text, encoding="utf-8")
    manifest_path = tmp_path / "AndroidManifest.xml"
    manifest_path.write_text(manifest, encoding="utf-8")
    return [str(config), str(manifest_path)]


def test_fr19_repository_files_pass() -> None:
    config = _ROOT / "learnApp/src/androidMain/res/xml/network_security_config.xml"
    manifest = _ROOT / "learnApp/src/androidMain/AndroidManifest.xml"
    assert main([str(config), str(manifest)]) == 0


def test_fr19_good_fixture_passes(tmp_path: pathlib.Path) -> None:
    assert main(_write(tmp_path, GOOD)) == 0


def test_fr19_nested_config_turning_cleartext_off_passes(tmp_path: pathlib.Path) -> None:
    assert main(_write(tmp_path, NESTED_OK)) == 0


@pytest.mark.parametrize("name", sorted(BAD))
def test_fr19_cleartext_only_to_the_tailnet(
    tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str], name: str
) -> None:
    assert main(_write(tmp_path, BAD[name])) == 1
    assert "::error" in capsys.readouterr().out


def test_fr19_missing_file_fails(
    tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str]
) -> None:
    manifest = tmp_path / "AndroidManifest.xml"
    manifest.write_text(MANIFEST, encoding="utf-8")
    assert main([str(tmp_path / "missing.xml"), str(manifest)]) == 1
    assert "missing" in capsys.readouterr().out


@pytest.mark.parametrize(
    "manifest",
    [
        MANIFEST.replace(' android:networkSecurityConfig="@xml/network_security_config"', ""),
        MANIFEST.replace("@xml/network_security_config", "@xml/other"),
    ],
)
def test_fr19_manifest_must_use_the_config(
    tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str], manifest: str
) -> None:
    assert main(_write(tmp_path, GOOD, manifest)) == 1
    assert "networkSecurityConfig" in capsys.readouterr().out
