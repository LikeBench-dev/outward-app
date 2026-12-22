from dataclasses import asdict, replace
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

from outward_app.core.connections import parse_connection
from outward_app.core.dns import DnsSettings
from outward_app.core.models import AppSettings, ConnectionProfile
from outward_app.core.singbox import build_session_config
from outward_app.core.vpn_client import VpnClient, VpnSetupError
from outward_app.core.vpn_service import VpnBroker


LINK = 'ss://YWVzLTI1Ni1nY206c2VjcmV0@example.net:8388#Test'
OPTIONS = DnsSettings('https://dns.google/dns-query', 'https://direct.invalid/custom', '77.88.8.8', 'prefer_ipv6')


class DnsTests(unittest.TestCase):
    def test_legacy_defaults_and_addresses(self):
        self.assertEqual(AppSettings.from_dict({'custom_dns': '9.9.9.9'}).dns, DnsSettings('9.9.9.9'))
        DnsSettings('tls://dns.example:853, 2606:4700:4700::1111', 'tcp://[::1]:5353').validate()
        for field, value in [('strategy', 'other'), ('direct', 'file:///path'), ('bootstrap', 'dns.google'),
                             ('remote', 'https://user:secret@example.net'), ('remote', '9.9.9.9, udp://1.2.3.4:65536'),
                             ('remote', '999.1.1.1'), ('direct', 'local'), ('remote', ''), ('bootstrap', 'local')]:
            with self.subTest(field=field, value=value), self.assertRaisesRegex(ValueError, field):
                replace(OPTIONS, **{field: value}).validate()

    def test_tun_uses_remote_dns_and_direct_bootstrap(self):
        config = build_session_config(parse_connection(LINK), custom_dns=OPTIONS, system=True, interface='Ethernet')
        remote, bootstrap, direct = config['dns']['servers']
        self.assertEqual(remote['detour'], 'proxy')
        self.assertEqual(bootstrap['server'], '77.88.8.8')
        self.assertEqual(direct['domain_resolver'], bootstrap['tag'])
        self.assertEqual(direct['path'], '/custom')
        for resolver in (bootstrap, direct):
            self.assertNotIn('detour', resolver)
            self.assertEqual(resolver['bind_interface'], 'Ethernet')
        self.assertEqual(config['route']['rules'][1]['action'], 'hijack-dns')
        self.assertEqual(config['route']['rules'][2]['server'], remote['tag'])
        self.assertEqual(config['outbounds'][0]['domain_resolver'], {'server': direct['tag'], 'strategy': 'prefer_ipv6'})

    def test_service_validates_dns_before_start(self):
        with tempfile.TemporaryDirectory() as directory:
            broker = VpnBroker(Path(directory), Path('test.exe'))
            self.assertTrue(broker.snapshot()['advanced_dns'])
            for changes in [{'strategy': []}, {'remote': ['9.9.9.9']}, {'direct': 'x' * 1025},
                            {'bootstrap': 'host.invalid'}, {'detour': 'direct'}]:
                reply = broker.dispatch({'version': 1, 'lease': 'a' * 36, 'command': 'start',
                                         'link': LINK, 'dns': {**asdict(OPTIONS), **changes}}, 100)
                self.assertIn('error', reply)
                self.assertIsNone(broker.worker)

    def test_client_requires_advanced_service_before_start(self):
        profile = ConnectionProfile.create('Test', LINK)
        with patch('outward_app.core.vpn_client.request', return_value={}) as request:
            with self.assertRaises(VpnSetupError):
                VpnClient().connect(profile, OPTIONS, Mock())
            self.assertEqual(request.call_count, 1)
        with patch('outward_app.core.vpn_client.request', side_effect=[
                {'advanced_dns': True}, {'status': 'connecting'}, {'status': 'connected'}]) as request:
            VpnClient().connect(profile, OPTIONS, Mock(wait=Mock(return_value=False)))
            self.assertEqual(request.call_args_list[1].args[0]['dns'], asdict(OPTIONS))
