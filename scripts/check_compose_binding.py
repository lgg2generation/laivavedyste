#!/usr/bin/env python3
"""Check that backend/docker-compose.yml publishes only on the Tailscale address (NFR-03).

    TAILSCALE_IP=100.100.100.100 ... docker compose config --format json \
        | python3 scripts/check_compose_binding.py

Fails (exit 1, one line per problem, naming the service) unless every
published port of every service is bound to $TAILSCALE_IP, `api` publishes
only 8000, `db` publishes nothing, and no service uses the host network.
When a `worker` service is present (FR-13) it must run the `learn-backend`
image as `python -m learn_backend.worker loop` and publish nothing; when a
`grader` service is present (FR-24) it must run the same image as
`python -m learn_backend.worker grade-loop` and publish nothing; neither may set
an `entrypoint`. The provider
key `ANTHROPIC_API_KEY` may appear only in the worker's and the grader's
environments (NFR-01, NFR-02).
"""

import argparse
import json
import os
import sys
from collections.abc import Mapping
from typing import TextIO

KEY_VARIABLE = "ANTHROPIC_API_KEY"
WORKER_IMAGE = "learn-backend"
# The services that may hold the provider key, each with its fixed command.
KEY_HOLDERS = {
    "worker": ["python", "-m", "learn_backend.worker", "loop"],
    "grader": ["python", "-m", "learn_backend.worker", "grade-loop"],
}


def _environment_names(service: dict) -> set[str]:
    environment = service.get("environment") or {}
    if isinstance(environment, list):
        return {str(entry).split("=", 1)[0] for entry in environment}
    return set(environment)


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

    for name, command in KEY_HOLDERS.items():
        if name not in services:
            continue
        service = services[name]
        if service.get("ports"):
            found.append(f"{name}: must not publish any port")
        if service.get("image") != WORKER_IMAGE:
            found.append(f"{name}: must use image {WORKER_IMAGE}")
        if service.get("command") != command:
            found.append(f"{name}: command must be {' '.join(command)}")
        if service.get("entrypoint"):
            # An entrypoint would wrap or replace the fixed command.
            found.append(f"{name}: must not set an entrypoint")
    for name, service in sorted(services.items()):
        if name not in KEY_HOLDERS and KEY_VARIABLE in _environment_names(service):
            found.append(f"{name}: {KEY_VARIABLE} may be given only to the worker and the grader")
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
        print(
            f"ok: only api:8000 is published, on {tailscale_ip}; "
            "the key is only in worker and grader"
        )
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
