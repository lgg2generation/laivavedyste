"""Mint a device token (stdlib only, NFR-03).

    python3 -m learn_backend.tokens new pixel8

Prints the token (enter it in the phone app) and the `device:hash` entry
(append it to `API_TOKENS` in backend/.env). The token is shown once and is
not stored anywhere.
"""

import argparse
import secrets
import sys

from learn_backend.auth import DEVICE_RE, hash_token


def new_token() -> str:
    return secrets.token_urlsafe(32)


def _device(value: str) -> str:
    if not DEVICE_RE.match(value):
        raise argparse.ArgumentTypeError(
            "device names are 1-64 letters, digits, '.', '_' or '-', "
            "starting with a letter or digit"
        )
    return value


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python3 -m learn_backend.tokens")
    commands = parser.add_subparsers(dest="command", required=True)
    new = commands.add_parser("new", help="mint a token for a device")
    new.add_argument("device", type=_device)
    args = parser.parse_args(argv)

    token = new_token()
    print(f"token: {token}")
    print("Add this entry to API_TOKENS in backend/.env (comma-separated):")
    print(f"{args.device}:{hash_token(token)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
