"""DNS options shared by the desktop client and the VPN service."""
from dataclasses import dataclass
import ipaddress
import re
from urllib.parse import urlsplit


def dns_servers_from_text(text: str) -> list[str]:
    return [part.strip() for part in re.split(r"[,;\n]", text) if part.strip()]


def server_config(value: str, tag: str, *, require_ip=False) -> dict:
    """Parse only supported transports. Bootstrap must work without another lookup."""
    if value.lower() == "local" and not require_ip:
        return {"type": "local", "tag": tag}
    try:
        address = str(ipaddress.ip_address(value))
    except ValueError:
        pass
    else:
        return {"type": "udp", "tag": tag, "server": address}

    try:
        url = urlsplit(value if '://' in value else 'udp://' + value)
        host, port = url.hostname, url.port
        if (url.scheme not in ('udp', 'tcp', 'tls', 'quic', 'https', 'h3') or not host
                or url.username is not None or url.query or url.fragment or port == 0
                or url.netloc.endswith(':') or any(c.isspace() or not c.isprintable() for c in value)
                or ('[' in url.netloc and not re.fullmatch(r'\[[^]]+\](?::\d+)?', url.netloc))
                or (url.path and url.scheme not in ('https', 'h3'))):
            raise ValueError
        try:
            ipaddress.ip_address(host)
        except ValueError:
            if (require_ip or len(host) > 253 or host.endswith('..') or re.fullmatch(r'[0-9.]+', host)
                    or not all(re.fullmatch(r'[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?', label)
                               for label in host.rstrip('.').split('.'))):
                raise ValueError
    except ValueError:
        raise ValueError('Некорректный адрес DNS-сервера') from None
    result = {"type": url.scheme, "tag": tag, "server": host}
    if port:
        result["server_port"] = port
    if url.path and url.path != '/dns-query':
        result["path"] = url.path
    return result


@dataclass(frozen=True, slots=True)
class DnsSettings:
    remote: str = "1.1.1.1, 8.8.8.8"
    direct: str = ""
    bootstrap: str = "https://1.1.1.1/dns-query"
    strategy: str = ""

    @classmethod
    def from_dict(cls, data):
        if not isinstance(data, dict) or set(data) != set(cls.__dataclass_fields__):
            raise ValueError('Некорректные настройки DNS')
        settings = cls(**data)
        try:
            settings.validate()
        except ValueError:
            raise ValueError('Некорректные настройки DNS') from None
        return settings

    def validate(self):
        for field in ('remote', 'direct', 'bootstrap'):
            value = getattr(self, field)
            if field == 'direct' and value == '':
                continue
            try:
                if not isinstance(value, str) or not value.strip() or len(value) > 1024:
                    raise ValueError
                servers = dns_servers_from_text(value) if field == 'remote' else [value]
                if not servers:
                    raise ValueError
                for item in servers:
                    server = server_config(item, field, require_ip=field == 'bootstrap')
                    if server['type'] == 'local':
                        raise ValueError
            except ValueError:
                raise ValueError(field) from None
        if self.strategy not in ('', 'prefer_ipv4', 'prefer_ipv6', 'ipv4_only', 'ipv6_only'):
            raise ValueError('strategy')
