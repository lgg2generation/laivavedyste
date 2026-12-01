#!/usr/bin/env python3
"""FR-19: learnApp may send cleartext HTTP only to Tailscale MagicDNS names. Stdlib only.

Checks ``network_security_config.xml``:
1. the file exists and parses;
2. ``<base-config cleartextTrafficPermitted="false">``;
3. exactly one ``<domain-config>`` permits cleartext, and it lists exactly one domain:
   ``<domain includeSubdomains="true">ts.net</domain>``.

Usage: check_network_config.py [path]
Default: learnApp/src/androidMain/res/xml/network_security_config.xml.
Prints ``::error`` annotations and exits 1 on any problem.
"""

from __future__ import annotations

import sys
import xml.etree.ElementTree as ET

DEFAULT_PATH = "learnApp/src/androidMain/res/xml/network_security_config.xml"


def problems(path: str) -> list[str]:
    try:
        root = ET.parse(path).getroot()
    except FileNotFoundError:
        return [f"{path} is missing"]
    except (ET.ParseError, OSError) as exc:
        return [f"{path} does not parse: {exc}"]
    found: list[str] = []
    base = root.find("base-config")
    if base is None or base.get("cleartextTrafficPermitted") != "false":
        found.append('base-config must set cleartextTrafficPermitted="false"')
    cleartext = [
        dc
        for dc in root.iter("domain-config")
        if dc.get("cleartextTrafficPermitted", "false") != "false"
    ]
    if len(cleartext) != 1:
        found.append(
            f"exactly one domain-config may permit cleartext (ts.net), found {len(cleartext)}"
        )
    for dc in cleartext:
        domains = dc.findall("domain")
        names = [(d.text or "").strip() for d in domains]
        if names != ["ts.net"]:
            found.append(f"cleartext is permitted for {names}; only ts.net is allowed")
        elif domains[0].get("includeSubdomains") != "true":
            found.append('the ts.net domain must have includeSubdomains="true"')
    return found


def main(argv: list[str]) -> int:
    path = argv[0] if argv else DEFAULT_PATH
    found = problems(path)
    for problem in found:
        print(f"::error file={path},title=Cleartext only to the tailnet (FR-19)::{problem}")
    if not found:
        print(f"{path}: cleartext only to ts.net")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
