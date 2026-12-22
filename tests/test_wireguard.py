"""WG import, routing and IPC regressions; never touches host routes or a service."""
import base64
import json
from pathlib import Path
import tempfile
import threading
import unittest
from unittest.mock import Mock, patch

from outward_app.core.connections import parse_connection
from outward_app.core.dns import DnsSettings
from outward_app.core.models import ConnectionProfile
from outward_app.core.network import profile_probe, probe_route
from outward_app.core.singbox import SingBoxManager, build_session_config, write_config
from outward_app.core.storage import JsonStore
from outward_app.core.vpn_client import VpnClient, VpnSetupError
from outward_app.core.vpn_service import VpnBroker
from outward_app.core.wireguard import covers, is_full_tunnel, validate_probe


def key(seed):
    return base64.b64encode(bytes(range(seed, seed + 32))).decode()


def config(allowed='0.0.0.0/0, ::/0', dns='1.1.1.1', endpoint='wg.example.net:51820'):
    return f'''[Interface]
PrivateKey = {key(1)}
Address = 10.24.0.2/32, fd24::2/128
DNS = {dns}
MTU = 1408
[Peer]
PublicKey = {key(2)}
PresharedKey = {key(3)}
Endpoint = {endpoint}
AllowedIPs = {allowed}
PersistentKeepalive = 25
'''


class WireGuardTests(unittest.TestCase):
    def test_portable_contract_fixtures(self):
        fixtures = json.loads((Path(__file__).parent / 'fixtures/wireguard/contract-v1.json').read_text(encoding='utf-8'))
        for case in fixtures['cases']:
            with self.subTest(case=case['id']):
                if 'error' in case:
                    with self.assertRaises(ValueError) as caught:
                        parse_connection(case['source'])
                    self.assertEqual(caught.exception.code, case['error'])
                    self.assertNotIn(key(1), str(caught.exception))
                else:
                    parsed = parse_connection(case['source'])
                    self.assertEqual(len(parsed.data['peers']), case['peers'])
                    self.assertEqual(is_full_tunnel(parsed.data), case['full_tunnel'])

    def test_multiple_peers_longest_prefix_and_repeated_lists_are_preserved(self):
        source = config().replace('Address = ', 'Address = 10.25.0.2/32\nAddress = ')
        source += f'[Peer]\nPublicKey = {key(4)}\nEndpoint = [2001:db8::1]:51821\nAllowedIPs = 10.50.0.0/16\nAllowedIPs = fd50::/16\n'
        parsed = parse_connection(source)
        self.assertEqual(len(parsed.data['peers']), 2)
        self.assertEqual(parsed.data['peers'][1]['address'], '2001:db8::1')
        self.assertEqual(parsed.data['peers'][1]['allowed_ips'], ['10.50.0.0/16', 'fd50::/16'])
        self.assertIn('10.25.0.2/32', parsed.data['address'])
        self.assertEqual(parsed.data['peers'][0]['persistent_keepalive_interval'], 25)

    def test_rejects_bad_fields_without_echoing_any_source_secret(self):
        mutations = [
            config().replace(key(1), 'private-secret-not-a-key'),
            config().replace('10.24.0.2/32', '999.1.1.1/32'),
            config().replace('1408', '9001'),
            config().replace('= 25', '= 65536'),
            config().replace('51820', '0'),
            config().replace('51820', '9' * 5000),
            config().replace('AllowedIPs = 0.0.0.0/0, ::/0', 'AllowedIPs = bad-network'),
            config() + '\nPostUp = echo secret-command',
            config().replace('[Peer]', f'PrivateKey = {key(4)}\n[Peer]'),
            config().replace('[Peer]', '[Unknown]\nsecret-line-without-equals\n[Peer]'),
            config().replace('PublicKey =', 'PrivateKey ='),
            config().replace('DNS = 1.1.1.1', 'DNS = internal.example'),
            config() + ('#comment\n' * 4096),
        ]
        for index, source in enumerate(mutations):
            with self.subTest(index=index), self.assertRaises(ValueError) as caught:
                parse_connection(source)
            for secret in (key(1), key(3), 'private-secret', 'secret-command', 'secret-line'):
                self.assertNotIn(secret, str(caught.exception))

    def test_identical_peer_routes_or_keys_are_rejected(self):
        for public, allowed in [(key(2), '10.5.0.0/16'), (key(4), '0.0.0.0/0')]:
            source = config() + f'[Peer]\nPublicKey = {public}\nEndpoint = other.example:51820\nAllowedIPs = {allowed}\n'
            with self.assertRaises(ValueError):
                parse_connection(source)

    def test_halves_of_default_are_recognised_as_full_tunnel(self):
        self.assertTrue(is_full_tunnel(parse_connection(config('0.0.0.0/1, 128.0.0.0/1')).data))

    def test_advanced_dns_applies_to_peer_but_preserves_profile_dns(self):
        options = DnsSettings('https://dns.google/dns-query', '9.9.9.9', '77.88.8.8', 'prefer_ipv6')
        parsed = parse_connection(config('0.0.0.0/0', '10.24.0.1'))
        result = build_session_config(parsed, custom_dns=options)
        self.assertEqual(result['endpoints'][0]['domain_resolver'], {'server': 'direct-dns', 'strategy': 'prefer_ipv6'})
        self.assertEqual(result['dns']['servers'][0]['server'], '10.24.0.1')
        self.assertEqual(result['dns']['strategy'], 'ipv4_only')

    def test_profile_dns_wins_and_ipv4_only_blocks_ipv6(self):
        parsed = parse_connection(config('0.0.0.0/0', '10.24.0.1'))
        result = build_session_config(parsed, system=True, interface='Ethernet', custom_dns='8.8.8.8')
        self.assertEqual(result['dns']['servers'][0]['server'], '10.24.0.1')
        self.assertEqual(result['dns']['servers'][0]['detour'], 'proxy')
        self.assertTrue(result['dns']['independent_cache'])
        self.assertEqual(result['route']['default_domain_resolver'], 'custom-dns-0')
        self.assertEqual(result['endpoints'][0]['domain_resolver']['server'], 'bootstrap-dns')
        self.assertEqual(result['dns']['strategy'], 'ipv4_only')
        self.assertEqual(result['route']['rules'][-1]['action'], 'reject')
        self.assertNotIn('route_address', result['inbounds'][0])
        self.assertFalse(covers(parsed.data, '2001:db8::1'))

    def test_ipv4_interface_accepts_dual_allowed_ips_and_blocks_ipv6(self):
        parsed = parse_connection(config().replace(', fd24::2/128', ''))
        self.assertEqual(parsed.data['peers'][0]['allowed_ips'], ['0.0.0.0/0', '::/0'])
        self.assertTrue(is_full_tunnel(parsed.data))
        self.assertFalse(covers(parsed.data, '2001:db8::1'))
        for system in (False, True):
            value = build_session_config(parsed, interface='Ethernet', system=system)
            self.assertEqual(value['dns']['strategy'], 'ipv4_only')
            self.assertEqual(value['route']['rules'][-2]['ip_cidr'], ['0.0.0.0/0'])
            self.assertEqual(value['route']['rules'][-1]['action'], 'reject')
            self.assertIn('::/0', value['endpoints'][0]['peers'][0]['allowed_ips'])
            if system:
                self.assertTrue(any(':' in address for address in value['inbounds'][0]['address']))
                self.assertNotIn('route_address', value['inbounds'][0])

    def test_ipv6_interface_accepts_dual_allowed_and_private_ipv6_dns(self):
        source = config(dns='fd24::1').replace('10.24.0.2/32, ', '')
        parsed = parse_connection(source)
        self.assertTrue(is_full_tunnel(parsed.data))
        self.assertFalse(covers(parsed.data, '1.1.1.1'))
        value = build_session_config(parsed, interface='Ethernet')
        self.assertEqual(value['route']['rules'][-2]['ip_cidr'], ['::/0'])
        self.assertEqual(value['dns']['strategy'], 'ipv6_only')
        self.assertEqual(value['dns']['servers'][0]['type'], 'udp')
        self.assertEqual(value['dns']['servers'][0]['server'], 'fd24::1')

    def test_split_tun_captures_and_rejects_selected_family_without_address(self):
        source = config('10.24.0.0/16, ::/0', '10.24.0.1').replace(', fd24::2/128', '')
        parsed = parse_connection(source)
        self.assertFalse(is_full_tunnel(parsed.data))
        value = build_session_config(parsed, interface='Ethernet', system=True)
        self.assertEqual(value['inbounds'][0]['route_address'], ['10.24.0.0/16', '::/0'])
        self.assertEqual(value['route']['rules'][-2]['ip_cidr'], ['10.24.0.0/16'])
        self.assertEqual(value['route']['rules'][-1]['action'], 'reject')

    def test_profile_with_no_usable_family_is_rejected(self):
        source = config('::/0').replace(', fd24::2/128', '')
        with self.assertRaisesRegex(ValueError, 'AllowedIPs'):
            parse_connection(source)

    def test_split_routes_and_dns_never_expand_allowed_ips(self):
        parsed = parse_connection(config('10.24.0.0/16', '10.24.0.1'))
        result = build_session_config(parsed, system=True, interface='Ethernet',
                                      local_routes=['10.0.0.0/8', '192.168.1.0/24'])
        self.assertEqual(result['inbounds'][0]['route_address'], ['10.24.0.0/16'])
        self.assertEqual(result['inbounds'][0]['route_exclude_address'], ['192.168.1.0/24'])
        self.assertEqual(result['route']['rules'][-2]['ip_cidr'], ['10.24.0.0/16'])
        with self.assertRaisesRegex(ValueError, 'DNS'):
            build_session_config(parse_connection(config('10.24.0.0/16')), system=True, interface='Ethernet')

    def test_split_probe_must_be_literal_covered_and_never_has_credentials(self):
        data = parse_connection(config('10.24.0.0/16', '10.24.0.1')).data
        for target in ['', 'https://public.example/', 'tcp://1.1.1.1:443', 'tcp://10.24.0.1',
                       'ftp://10.24.0.1/', 'https://user:secret@10.24.0.1/', 'http://10.24.0.1:65536/health',
                       'https://10.24.0.1/\r\nHeader: injected']:
            with self.subTest(target=target), self.assertRaises(ValueError):
                validate_probe(data, target)
        self.assertEqual(validate_probe(data, 'http://10.24.0.1:8080/health'), 'http://10.24.0.1:8080/health')
        self.assertEqual(validate_probe(data, 'https://10.24.0.1/health'), 'https://10.24.0.1/health')

    def test_target_probe_is_reused_and_does_not_fall_back_to_public_internet(self):
        parsed = parse_connection(config('10.24.0.0/16', '10.24.0.1'))
        with patch('outward_app.core.network.probe_route', return_value=42) as probe:
            bound = profile_probe(parsed, 'http://10.24.0.1:8080/health')
            self.assertEqual(bound(1234, threading.Event()), 42)
            self.assertEqual(probe.call_args.kwargs['targets'], ('http://10.24.0.1:8080/health',))

    def test_profile_metadata_roundtrip_and_repr_do_not_expose_keys(self):
        profile = ConnectionProfile.create('Private', config('10.24.0.0/16', '10.24.0.1'),
                                           protocol='wireguard', probe_url='http://10.24.0.1:8080/health', config_filename='private.conf')
        with tempfile.TemporaryDirectory() as directory:
            store = JsonStore(Path(directory) / 'profiles.json')
            store.save_profiles([profile])
            restored = store.load_profiles()[0]
            self.assertEqual(restored.link, profile.link)
            self.assertEqual(restored.probe_url, profile.probe_url)
            self.assertEqual(restored.config_filename, 'private.conf')
        self.assertNotIn(key(1), repr(profile))
        self.assertNotIn(key(1), repr(parse_connection(profile.link)))

    def test_old_service_is_rejected_before_it_can_start_wireguard(self):
        profile = ConnectionProfile.create('WG', config(), protocol='wireguard')
        for revision in (None, 1, 2, '3', True):
            with self.subTest(revision=revision), patch('outward_app.core.vpn_client.request',
                    return_value={'status': 'offline', 'wireguard_contract': revision}) as request:
                with self.assertRaises(VpnSetupError):
                    VpnClient().connect(profile, '', threading.Event())
                self.assertEqual(request.call_count, 1)
                self.assertEqual(request.call_args.args[0]['command'], 'status')

    def test_dns_fixed_service_accepts_wireguard_after_capability_check(self):
        profile = ConnectionProfile.create('WG', config(), protocol='wireguard')
        responses = [{'status': 'offline', 'wireguard_contract': 3}, {'status': 'connecting'},
                     {'status': 'connected', 'latency': 20}]
        with patch('outward_app.core.vpn_client.request', side_effect=responses) as request:
            client = VpnClient()
            client.connect(profile, '', Mock(wait=Mock(return_value=False)))
            self.assertTrue(client.connected)
            self.assertEqual(client.latency, 20)
            self.assertEqual([call.args[0]['command'] for call in request.call_args_list], ['status', 'start', 'heartbeat'])

    def test_broker_rejects_split_profile_without_probe_before_start(self):
        with tempfile.TemporaryDirectory() as directory:
            broker = VpnBroker(Path(directory), Path('test.exe'))
            reply = broker.dispatch({'version': 1, 'lease': 'a' * 36, 'command': 'start',
                                     'link': config('10.24.0.0/16', '10.24.0.1')}, 7)
            self.assertIn('error', reply)
            self.assertIsNone(broker.worker)
            self.assertFalse(broker.lease)
            self.assertEqual(broker.snapshot()['wireguard_contract'], 3)

    def test_stopped_or_not_started_manager_removes_credential_file(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'config.json'
            write_config({'private_key': key(1)}, path)
            SingBoxManager(path).stop()
            self.assertFalse(path.exists())


if __name__ == '__main__':
    unittest.main()
