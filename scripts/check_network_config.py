#!/usr/bin/env python3
"""FR-19: learnApp may send cleartext HTTP only to Tailscale MagicDNS names. Stdlib only.

Checks ``network_security_config.xml``:
1. the file exists and parses;
2. ``<base-config cleartextTrafficPermitted="false">``;
3. the domains whose effective ``cleartextTrafficPermitted`` is true are exactly one
   ``<domain includeSubdomains="true">ts.net</domain>``. A nested ``domain-config``
   without the attribute inherits its parent's value, as on Android;
4. no ``<certificates src="user"/>`` trust anchor (anywhere, debug-overrides included)
   and no ``overridePins`` attribute.

And the manifest: its ``<application>`` sets
``android:networkSecurityConfig="@xml/network_security_config"``.

Usage: check_network_config.py [config_path [manifest_path]]
Defaults: learnApp/src/androidMain/res/xml/network_security_config.xml and
learnApp/src/androidMain/AndroidManifest.xml.
Prints ``::error`` annotations and exits 1 on any problem.
"""

from __future__ import annotations

import sys
import xml.etree.ElementTree as ET

DEFAULT_CONFIG = "learnApp/src/androidMain/res/xml/network_security_config.xml"
DEFAULT_MANIFEST = "learnApp/src/androidMain/AndroidManifest.xml"
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
CONFIG_REF = "@xml/network_security_config"


def _parse(path: str) -> tuple[ET.Element | None, str | None]:
    try:
        return ET.parse(path).getroot(), None
    except FileNotFoundError:
        return None, f"{path} is missing"
    except (ET.ParseError, OSError) as exc:
        return None, f"{path} does not parse: {exc}"


def _cleartext_domains(config: ET.Element, inherited: bool) -> list[ET.Element]:
    """Domains of [config] and its nested domain-configs whose effective value is true."""
    own = config.get("cleartextTrafficPermitted")
    effective = inherited if own is None else own == "true"
    found = list(config.findall("domain")) if effective else []
    for child in config.findall("domain-config"):
        found += _cleartext_domains(child, effective)
    return found


def config_problems(path: str) -> list[str]:
    root, error = _parse(path)
    if root is None:
        return [error or f"{path} does not parse"]
    found: list[str] = []
    base = root.find("base-config")
    base_value = None if base is None else base.get("cleartextTrafficPermitted")
    if base_value != "false":
        found.append('base-config must set cleartextTrafficPermitted="false"')
    base_permits = base_value != "false"
    domains: list[ET.Element] = []
    for config in root.findall("domain-config"):
        domains += _cleartext_domains(config, base_permits)
    names = [((d.text or "").strip(), d.get("includeSubdomains")) for d in domains]
    if [n for n, _ in names] != ["ts.net"]:
        found.append(f"cleartext is permitted for {[n for n, _ in names]}; only ts.net is allowed")
    elif names[0][1] != "true":
        found.append('the ts.net domain must have includeSubdomains="true"')
    for certificates in root.iter("certificates"):
        if certificates.get("src") == "user":
            found.append('user-installed CAs (<certificates src="user"/>) must not be trusted')
    for element in root.iter():
        if "overridePins" in element.attrib:
            found.append(f"<{element.tag}> must not set overridePins")
    return found


def manifest_problems(path: str) -> list[str]:
    root, error = _parse(path)
    if root is None:
        return [error or f"{path} does not parse"]
    application = root.find("application")
    value = None if application is None else application.get(f"{ANDROID_NS}networkSecurityConfig")
    if value != CONFIG_REF:
        return [f'<application> must set android:networkSecurityConfig="{CONFIG_REF}"']
    return []


def main(argv: list[str]) -> int:
    config = argv[0] if argv else DEFAULT_CONFIG
    manifest = argv[1] if len(argv) > 1 else DEFAULT_MANIFEST
    status = 0
    for path, found in ((config, config_problems(config)), (manifest, manifest_problems(manifest))):
        for problem in found:
            print(f"::error file={path},title=Cleartext only to the tailnet (FR-19)::{problem}")
            status = 1
    if status == 0:
        print(f"{config}: cleartext only to ts.net; {manifest} uses it")
    return status


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
