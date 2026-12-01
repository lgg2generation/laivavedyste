"""SEC-03: only global unicast addresses may be fetched."""

import ipaddress

import pytest

from learn_backend.pipeline.netpolicy import is_blocked_address

BLOCKED = [
    "127.0.0.1",
    "10.0.0.5",
    "172.16.0.1",
    "192.168.1.10",
    "169.254.169.254",
    "100.64.0.1",
    "100.100.100.100",
    "0.0.0.0",  # noqa: S104
    "224.0.0.1",
    "::1",
    "fe80::1",
    "fc00::1",
    "::ffff:10.0.0.1",
    "2002:0a00:0001::1",
    "64:ff9b::a00:1",
    # More of the same families.
    "240.0.0.1",
    "255.255.255.255",
    "::",
    "ff02::1",
    "::ffff:127.0.0.1",
    "::ffff:169.254.169.254",
    "64:ff9b::7f00:1",
    "64:ff9b::a9fe:a9fe",
    "2001:0:4136:e378:8000:63bf:f5ff:fffe",  # Teredo, client 10.0.0.1
    "::10.0.0.1",
    "fec0::1",  # site-local
    "::ffff:0:a00:1",  # IPv4-translated 10.0.0.1
    "::ffff:0:7f00:1",  # IPv4-translated 127.0.0.1
]
ALLOWED = ["93.184.216.34", "2606:4700:4700::1111"]


@pytest.mark.parametrize("address", BLOCKED)
def test_sec03_blocked_addresses(address: str) -> None:
    assert is_blocked_address(address) is True
    assert is_blocked_address(ipaddress.ip_address(address)) is True


@pytest.mark.parametrize("address", ALLOWED)
def test_sec03_allowed_addresses(address: str) -> None:
    assert is_blocked_address(address) is False


def test_sec03_scoped_and_malformed_addresses_are_blocked() -> None:
    assert is_blocked_address("fe80::1%eth0") is True
    assert is_blocked_address("not-an-ip") is True
