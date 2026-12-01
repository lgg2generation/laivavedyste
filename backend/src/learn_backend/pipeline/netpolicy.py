"""Which addresses the fetcher may connect to (stdlib only, SEC-03).

Only global unicast addresses. Embedded IPv4 (IPv4-mapped/-compatible, 6to4,
Teredo, NAT64 64:ff9b::/96, IPv4-translated ::ffff:0:0:0/96) is unwrapped and
checked too, so `64:ff9b::a00:1` (= 10.0.0.1) is blocked. This covers
loopback, RFC 1918, link-local incl. cloud metadata, carrier-grade NAT /
Tailscale 100.64.0.0/10, unique-local, site-local fec0::/10, reserved,
unspecified and multicast: the mini PC's LAN and tailnet included.
"""

import ipaddress

IPAddress = ipaddress.IPv4Address | ipaddress.IPv6Address

_NAT64 = ipaddress.ip_network("64:ff9b::/96")
_IPV4_TRANSLATED = ipaddress.ip_network("::ffff:0:0:0/96")  # SIIT, RFC 2765
_IPV4_COMPATIBLE = ipaddress.ip_network("::/96")


def _embedded_ipv4(ip: ipaddress.IPv6Address) -> ipaddress.IPv4Address | None:
    if ip.ipv4_mapped is not None:
        return ip.ipv4_mapped
    if ip.sixtofour is not None:
        return ip.sixtofour
    if ip.teredo is not None:
        return ip.teredo[1]
    if ip in _NAT64 or ip in _IPV4_COMPATIBLE or ip in _IPV4_TRANSLATED:
        return ipaddress.IPv4Address(int(ip) & 0xFFFFFFFF)
    return None


def _globally_routable(ip: IPAddress) -> bool:
    if isinstance(ip, ipaddress.IPv6Address) and ip.is_site_local:
        return False  # fec0::/10, deprecated but still routed inside some sites
    return ip.is_global and not ip.is_multicast


def is_blocked_address(ip: str | IPAddress) -> bool:
    """True unless `ip` (and any IPv4 address embedded in it) is global unicast."""
    if isinstance(ip, str):
        try:
            ip = ipaddress.ip_address(ip)
        except ValueError:
            # Scoped (`fe80::1%eth0`) or malformed: never fetch.
            return True
    if isinstance(ip, ipaddress.IPv6Address):
        if ip.scope_id:
            return True
        embedded = _embedded_ipv4(ip)
        if embedded is not None and not _globally_routable(embedded):
            return True
    return not _globally_routable(ip)
