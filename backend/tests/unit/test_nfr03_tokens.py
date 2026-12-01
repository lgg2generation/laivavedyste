"""NFR-03: per-device bearer tokens, stored as SHA-256 hashes."""

import hashlib
import io
import re
from contextlib import redirect_stdout

import pytest

from learn_backend import tokens
from learn_backend.auth import hash_token, parse_tokens, verify_token


def _sha(value: str) -> str:
    return hashlib.sha256(value.encode()).hexdigest()


def test_nfr03_token_verification_returns_the_device() -> None:
    configured = parse_tokens(f"pixel8:{_sha('T')},laptop:{_sha('U')}")

    assert verify_token("T", configured) == "pixel8"
    assert verify_token("U", configured) == "laptop"
    assert verify_token("x", configured) is None


@pytest.mark.parametrize("presented", ["", None])
def test_nfr03_empty_token_is_rejected(presented: str | None) -> None:
    assert verify_token(presented, parse_tokens(f"pixel8:{_sha('')}")) is None


def test_nfr03_hash_token_is_sha256_hex() -> None:
    assert hash_token("T") == _sha("T")


def test_nfr03_parse_tokens_rejects_malformed_without_echoing() -> None:
    with pytest.raises(ValueError) as excinfo:
        parse_tokens("pixel8:nothex")
    assert "nothex" not in str(excinfo.value)


def test_nfr03_minted_token_round_trips() -> None:
    out = io.StringIO()
    with redirect_stdout(out):
        code = tokens.main(["new", "pixel8"])

    assert code == 0
    text = out.getvalue()
    token_match = re.search(r"^token: (\S+)$", text, re.MULTILINE)
    line_match = re.search(r"^(pixel8:[0-9a-f]{64})$", text, re.MULTILINE)
    assert token_match and line_match, text
    token = token_match.group(1)
    assert len(token) >= 43
    assert verify_token(token, parse_tokens(line_match.group(1))) == "pixel8"


def test_nfr03_minted_tokens_differ() -> None:
    assert tokens.new_token() != tokens.new_token()


@pytest.mark.parametrize("device", ["", "has space", "a:b", "x,y"])
def test_nfr03_mint_rejects_bad_device_names(device: str) -> None:
    with redirect_stdout(io.StringIO()), pytest.raises(SystemExit) as excinfo:
        tokens.main(["new", device])
    assert excinfo.value.code != 0
