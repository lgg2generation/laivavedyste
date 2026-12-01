#!/usr/bin/env python3
"""Check that backend/docker-compose.yml publishes only on the Tailscale address (NFR-03).

    TAILSCALE_IP=100.100.100.100 ... docker compose config --format json \
        | python3 scripts/check_compose_binding.py

Fails (exit 1, one line per problem, naming the service) unless every
published port of every service is bound to $TAILSCALE_IP, `api` publishes
only 8000, `db` publishes nothing, and no service uses the host network.
"""

import argparse
import json
import os
import sys
from collections.abc import Mapping
from typing import TextIO


def problems(config: dict, tailscale_ip: str) -> list[str]:
    services = config.get("services") or {}
    found: list[str] = []
    for required in ("api", "db"):
        if required not in services:
            found.append(f"{required}: service is missing")

    for name, service in sorted(services.items()):
        if service.get("network_mode") == "host":
            found.append(f"{name}: network_mode host bypasses the port binding")
        for port in service.get("ports") or []:
            if not isinstance(port, dict):
                found.append(f"{name}: unexpected port entry {port!r}")
                continue
            host_ip = port.get("host_ip")
            published = port.get("published")
            if published in (None, ""):
                found.append(
                    f"{name}: port {port.get('target')} is published on a random host port"
                )
            if host_ip != tailscale_ip:
                shown = host_ip if host_ip else "all interfaces (no host_ip)"
                found.append(
                    f"{name}: port {published or port.get('target')} is bound to {shown}, "
                    f"not the Tailscale address"
                )

    if "db" in services and services["db"].get("ports"):
        found.append("db: Postgres must not be published on the host")
    if "api" in services:
        published = {
            str(p.get("published"))
            for p in services["api"].get("ports") or []
            if isinstance(p, dict)
        }
        if published != {"8000"}:
            found.append(f"api: must publish exactly port 8000, publishes {sorted(published)}")
    return found


def main(
    argv: list[str] | None = None,
    stdin: TextIO | None = None,
    env: Mapping[str, str] | None = None,
) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tailscale-ip", help="defaults to $TAILSCALE_IP")
    args = parser.parse_args(argv)
    env = os.environ if env is None else env
    tailscale_ip = args.tailscale_ip or env.get("TAILSCALE_IP", "")
    if not tailscale_ip:
        print("TAILSCALE_IP is not set; cannot check the binding")
        return 2

    try:
        config = json.load(stdin or sys.stdin)
    except json.JSONDecodeError as exc:
        print(f"input is not `docker compose config --format json` output: {exc}")
        return 2

    found = problems(config, tailscale_ip)
    for problem in found:
        print(problem)
    if not found:
        print(f"ok: only api:8000 is published, on {tailscale_ip}")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
