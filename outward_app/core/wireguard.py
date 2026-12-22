"""Portable WireGuard .conf contract. No OS, Qt, networking or shell calls."""
from __future__ import annotations

import base64
import binascii
import ipaddress
import re
from urllib.parse import urlsplit

MAX_CONFIG_BYTES = 24576
WIREGUARD_SERVICE_REVISION = 3


class WireGuardConfigError(ValueError):
    """Stable portable code plus safe diagnostics, never the original source."""
    def __init__(self, code, field):
        self.code = code
        super().__init__(f"WireGuard: некорректное или неподдерживаемое поле {field}")


def _error(field, code='INVALID_CONFIG'):
    # Never include source lines/values: even malformed lines can contain keys.
    raise WireGuardConfigError(code, field) from None


def _key(value, field):
    try:
        decoded = base64.b64decode(value, validate=True)
    except (ValueError, binascii.Error):
        _error(field, 'INVALID_KEY')
    if len(decoded) != 32 or not any(decoded):
        _error(field, 'INVALID_KEY')
    return base64.b64encode(decoded).decode('ascii')


def _number(value, field, low, high):
    if len(value) > 10 or not re.fullmatch(r'[0-9]+', value) or not low <= int(value) <= high:
        _error(field, 'INVALID_ENDPOINT' if field == 'Endpoint' else 'INVALID_NUMBER')
    return int(value)


def _csv(value, field):
    items = [part.strip() for part in value.split(',')]
    if not all(items):
        _error(field, 'INVALID_ADDRESS')
    return items


def endpoint(value):
    if value.startswith('['):
        match = re.fullmatch(r'\[([0-9a-fA-F:.]+)\]:([0-9]+)', value)
        if not match:
            _error('Endpoint', 'INVALID_ENDPOINT')
        host, port = match.groups()
        try:
            host = str(ipaddress.IPv6Address(host))
        except ValueError:
            _error('Endpoint', 'INVALID_ENDPOINT')
    else:
        if value.count(':') != 1:
            _error('Endpoint', 'INVALID_ENDPOINT')
        host, port = value.rsplit(':', 1)
        if len(host) > 253 or not host or any(not re.fullmatch(r'[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?', label)
                                             for label in host.rstrip('.').split('.')):
            _error('Endpoint', 'INVALID_ENDPOINT')
        if re.fullmatch(r'[0-9.]+', host):
            try:
                ipaddress.IPv4Address(host)
            except ValueError:
                _error('Endpoint', 'INVALID_ENDPOINT')
    return host, _number(port, 'Endpoint', 1, 65535)


def parse_config(text):
    if len(text.encode('utf-8')) > MAX_CONFIG_BYTES:
        _error('размер .conf (максимум 24 КиБ)', 'TOO_LARGE')
    local, peers, current = None, [], None
    for source in text.lstrip('\ufeff').splitlines():
        line = re.split(r'[#;]', source, maxsplit=1)[0].strip()
        if not line:
            continue
        if line.lower() == '[interface]':
            if local is not None or peers:
                _error('[Interface]')
            local = current = {}
        elif line.lower() == '[peer]':
            if local is None or len(peers) >= 32:
                _error('[Peer]')
            current = {}
            peers.append(current)
        else:
            if current is None or '=' not in line:
                _error('структура .conf')
            name, value = (part.strip() for part in line.split('=', 1))
            name = name.lower()
            permitted = {'privatekey', 'address', 'dns', 'mtu', 'listenport'} if current is local else {
                'publickey', 'presharedkey', 'endpoint', 'allowedips', 'persistentkeepalive'}
            if name not in permitted:
                _error('параметры .conf (команды и расширения не поддерживаются)', 'UNSUPPORTED_FIELD')
            if not value:
                _error('повторяющийся или пустой параметр')
            if name in current:
                if name not in {'address', 'dns', 'allowedips'}:
                    _error('повторяющийся параметр')
                value = current[name] + ',' + value
            current[name] = value
    if local is None or not peers:
        _error('[Interface]/[Peer]')
    data = {'private_key': _key(local.get('privatekey', ''), 'PrivateKey'), 'peers': []}
    try:
        data['address'] = [str(ipaddress.ip_interface(value)) for value in _csv(local.get('address', ''), 'Address')]
    except ValueError:
        _error('Address', 'INVALID_ADDRESS')
    if 'dns' in local:
        try:
            data['dns'] = [str(ipaddress.ip_address(value)) for value in _csv(local['dns'], 'DNS')]
        except ValueError:
            _error('DNS (нужны IP-адреса)', 'INVALID_ADDRESS')
    if 'mtu' in local:
        data['mtu'] = _number(local['mtu'], 'MTU', 1280, 9000)
    if 'listenport' in local:
        data['listen_port'] = _number(local['listenport'], 'ListenPort', 0, 65535)
    seen_keys, seen_routes = set(), set()
    for source in peers:
        host, port = endpoint(source.get('endpoint', ''))
        public = _key(source.get('publickey', ''), 'PublicKey')
        if public in seen_keys:
            _error('повторяющийся PublicKey', 'AMBIGUOUS_PEER')
        seen_keys.add(public)
        try:
            routes = [ipaddress.ip_network(value, strict=False) for value in _csv(source.get('allowedips', ''), 'AllowedIPs')]
        except ValueError:
            _error('AllowedIPs', 'INVALID_ADDRESS')
        # Different prefix lengths intentionally use WireGuard longest-prefix matching.
        # Identical prefixes in different peers have ambiguous ownership.
        if any(str(route) in seen_routes for route in routes):
            _error('AllowedIPs: одинаковая подсеть у нескольких peers', 'AMBIGUOUS_PEER')
        seen_routes.update(map(str, routes))
        peer = {'address': host, 'port': port, 'public_key': public,
                'allowed_ips': list(dict.fromkeys(map(str, routes)))}
        if 'presharedkey' in source:
            peer['pre_shared_key'] = _key(source['presharedkey'], 'PresharedKey')
        if 'persistentkeepalive' in source:
            peer['persistent_keepalive_interval'] = _number(source['persistentkeepalive'], 'PersistentKeepalive', 0, 65535)
        data['peers'].append(peer)
    if not routable_networks(data):
        _error('AllowedIPs: нет маршрутов для адресов интерфейса', 'INVALID_ADDRESS')
    if any(not covers(data, address) for address in data.get('dns', [])):
        _error('DNS вне AllowedIPs', 'INVALID_ADDRESS')
    return data


def allowed_networks(data):
    return [ipaddress.ip_network(value) for peer in data['peers'] for value in peer['allowed_ips']]


def routable_networks(data):
    """Preserve all peer AllowedIPs, but dial only families with a local source."""
    families = {ipaddress.ip_interface(value).version for value in data['address']}
    return [network for network in allowed_networks(data) if network.version in families]


def is_full_tunnel(data):
    # IPv4-only internet profiles are accepted; uncovered IPv6 must be rejected.
    routes = routable_networks(data)
    return any(route.prefixlen == 0 for version in (4, 6)
               for route in ipaddress.collapse_addresses([r for r in routes if r.version == version]))


def covers(data, address):
    ip = ipaddress.ip_address(address)
    return any(ip.version == route.version and ip in route for route in routable_networks(data))


def validate_probe(data, target):
    """Split profiles require a literal covered destination: no DNS/direct false success."""
    if not target:
        if not is_full_tunnel(data):
            _error('ресурс проверки: для раздельного туннеля укажите http://IP:порт/путь или https://IP/путь', 'PROBE_REQUIRED')
        return ''
    try:
        url = urlsplit(target)
        if (len(target) > 1024 or url.scheme not in {'http', 'https'} or not url.hostname
                or url.username is not None or url.password is not None or url.fragment
                or any(c.isspace() or ord(c) < 32 for c in target)):
            _error('ресурс проверки')
        ip = ipaddress.ip_address(url.hostname)
        port = url.port or (443 if url.scheme == 'https' else 80)
        if not 1 <= port <= 65535:
            _error('ресурс проверки')
        if not covers(data, ip):
            _error('ресурс проверки вне AllowedIPs')
    except ValueError:
        _error('ресурс проверки: нужен IP из AllowedIPs и корректный порт', 'INVALID_PROBE')
    return target
