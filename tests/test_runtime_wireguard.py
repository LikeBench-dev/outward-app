"""Real encrypted WG TCP/UDP over loopback. No TUN, service or host route changes."""
from contextlib import ExitStack
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import os
import json
from pathlib import Path
import socket
import struct
import subprocess
import tempfile
import threading
import unittest

from outward_app.core.connections import parse_connection
from outward_app.core.network import probe_route
from outward_app.core.singbox import SingBoxManager, build_session_config, hidden_startupinfo, write_config

KERNEL = Path(__file__).resolve().parents[1] / 'bin/sing-box.exe'


def free_port(kind=socket.SOCK_STREAM):
    with socket.socket(socket.AF_INET, kind) as sock:
        sock.bind(('127.0.0.1', 0))
        return sock.getsockname()[1]


def keypair():
    result = subprocess.run([str(KERNEL), 'generate', 'wg-keypair'], capture_output=True, text=True,
                            timeout=10, startupinfo=hidden_startupinfo(), creationflags=subprocess.CREATE_NO_WINDOW)
    if result.returncode:
        raise RuntimeError('Could not generate disposable WG keys')
    return dict(line.split(': ', 1) for line in result.stdout.strip().splitlines())


def receive_exact(sock, size):
    received = bytearray()
    while len(received) < size:
        chunk = sock.recv(size - len(received))
        if not chunk:
            raise OSError('SOCKS5 control connection closed')
        received.extend(chunk)
    return bytes(received)


class Handler(BaseHTTPRequestHandler):
    def do_HEAD(self):
        self.send_response(204)
        self.end_headers()

    def do_GET(self):
        payload = b'outward-wireguard-encrypted-payload'
        self.send_response(200)
        self.send_header('Content-Length', str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, *args):
        pass


@unittest.skipUnless(os.name == 'nt' and KERNEL.exists(), 'Requires bundled Windows sing-box')
class WireGuardRuntimeTests(unittest.TestCase):
    def test_portable_contract_configs_pass_kernel_check_in_both_modes(self):
        fixtures = json.loads((Path(__file__).parent / 'fixtures/wireguard/contract-v1.json').read_text(encoding='utf-8'))
        with tempfile.TemporaryDirectory() as directory:
            for case in fixtures['cases']:
                if 'error' in case:
                    continue
                for system in (False, True):
                    with self.subTest(case=case['id'], system=system):
                        value = build_session_config(parse_connection(case['source']), http_port=18080, socks_port=18081,
                                                     system=system, interface='Ethernet')
                        path = Path(directory) / 'check.json'
                        write_config(value, path)
                        SingBoxManager(path).check_config(str(KERNEL))

    def test_real_handshake_tcp_udp_and_rejection_outside_allowed_ips(self):
        server_key, client_key = keypair(), keypair()
        http_server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        http_thread = threading.Thread(target=http_server.serve_forever, daemon=True)
        http_thread.start()
        echo = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        echo.bind(('127.0.0.1', 0))
        echo.settimeout(.2)
        stopped = threading.Event()

        def echo_loop():
            while not stopped.is_set():
                try:
                    payload, sender = echo.recvfrom(2048)
                    echo.sendto(payload, sender)
                except socket.timeout:
                    pass

        echo_thread = threading.Thread(target=echo_loop, daemon=True)
        echo_thread.start()
        dns = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        dns.bind(('127.0.0.1', 0))
        dns.settimeout(.2)
        queries = []

        def dns_loop():
            while not stopped.is_set():
                try:
                    packet, sender = dns.recvfrom(2048)
                    offset, labels = 12, []
                    while packet[offset]:
                        length = packet[offset]
                        labels.append(packet[offset + 1:offset + 1 + length].decode('ascii'))
                        offset += length + 1
                    name = '.'.join(labels)
                    queries.append(name)
                    address = '127.0.0.1' if name == 'uncovered.invalid' else '10.24.0.1'
                    question = packet[12:offset + 5]
                    answer = b'\xc0\x0c' + struct.pack('!HHIH', 1, 1, 60, 4) + socket.inet_aton(address)
                    dns.sendto(packet[:2] + b'\x81\x80\0\x01\0\x01\0\0\0\0' + question + answer, sender)
                except socket.timeout:
                    pass

        dns_thread = threading.Thread(target=dns_loop, daemon=True)
        dns_thread.start()
        bootstrap = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        bootstrap.bind(('127.0.0.1', 0))
        bootstrap.settimeout(.2)
        bootstrap_queries = []

        def bootstrap_loop():
            while not stopped.is_set():
                try:
                    packet, sender = bootstrap.recvfrom(2048)
                    offset, labels = 12, []
                    while packet[offset]:
                        length = packet[offset]
                        labels.append(packet[offset + 1:offset + 1 + length].decode('ascii'))
                        offset += length + 1
                    name = '.'.join(labels)
                    bootstrap_queries.append(name)
                    question = packet[12:offset + 5]
                    qtype = struct.unpack('!H', packet[offset + 1:offset + 3])[0]
                    if qtype != 1:
                        response = packet[:2] + b'\x81\x80\0\x01\0\0\0\0\0\0' + question
                    elif name == 'negative-cache.invalid':
                        soa = b'\x02ns\x07invalid\0\x05admin\x07invalid\0' + struct.pack('!IIIII', 1, 60, 60, 3600, 60)
                        record = b'\xc0\x0c' + struct.pack('!HHIH', 6, 1, 60, len(soa)) + soa
                        response = packet[:2] + b'\x81\x83\0\x01\0\0\0\x01\0\0' + question + record
                    else:
                        answer = b'\xc0\x0c' + struct.pack('!HHIH', 1, 1, 60, 4) + socket.inet_aton('127.0.0.1')
                        response = packet[:2] + b'\x81\x80\0\x01\0\x01\0\0\0\0' + question + answer
                    bootstrap.sendto(response, sender)
                except socket.timeout:
                    pass

        bootstrap_thread = threading.Thread(target=bootstrap_loop, daemon=True)
        bootstrap_thread.start()
        try:
            with tempfile.TemporaryDirectory() as directory, ExitStack() as cleanup:
                directory = Path(directory)
                udp_port = free_port(socket.SOCK_DGRAM)
                server_config = {
                    'log': {'level': 'error'},
                    'endpoints': [{'type': 'wireguard', 'tag': 'wg', 'system': False,
                                   'address': ['10.24.0.1/32'], 'private_key': server_key['PrivateKey'],
                                   'listen_port': udp_port,
                                   'peers': [{'public_key': client_key['PublicKey'], 'allowed_ips': ['10.24.0.2/32']}]}],
                    'outbounds': [{'type': 'direct', 'tag': 'local'}],
                    'route': {'rules': [{'action': 'route', 'outbound': 'local', 'override_address': '127.0.0.1'}],
                              'final': 'local'},
                }
                source = f'''[Interface]
PrivateKey = {client_key['PrivateKey']}
Address = 10.24.0.2/32
[Peer]
PublicKey = {server_key['PublicKey']}
Endpoint = peer-bootstrap.invalid:{udp_port}
AllowedIPs = 10.24.0.0/24, ::/0
'''
                http_port, socks_port = free_port(), free_port()
                while socks_port == http_port:
                    socks_port = free_port()
                client_config = build_session_config(parse_connection(source), http_port=http_port, socks_port=socks_port,
                                                     custom_dns=f'udp://10.24.0.1:{dns.getsockname()[1]}')
                # Loopback is the upstream in this harness. Binding to the physical
                # Ethernet adapter would prevent Windows sending to 127.0.0.1.
                client_config['route']['auto_detect_interface'] = False
                # Exercise split-horizon DNS: the physical resolver can disagree
                # with the DNS behind WG, including a legitimate NXDOMAIN.
                bootstrap_port = free_port()
                while bootstrap_port in {http_port, socks_port}:
                    bootstrap_port = free_port()
                client_config['inbounds'].append({'type': 'http', 'tag': 'bootstrap-test',
                                                  'listen': '127.0.0.1', 'listen_port': bootstrap_port})
                bootstrap_dns = next(item for item in client_config['dns']['servers'] if item['tag'] == 'bootstrap-dns')
                bootstrap_dns.update(type='udp', server='127.0.0.1', server_port=bootstrap.getsockname()[1])
                client_config['route']['rules'][:0] = [
                    {'inbound': ['bootstrap-test'], 'action': 'resolve', 'server': 'bootstrap-dns'},
                    {'inbound': ['bootstrap-test'], 'action': 'reject'},
                ]
                for name, value in [('server', server_config), ('client', client_config)]:
                    path = directory / f'{name}.json'
                    write_config(value, path)
                    manager = SingBoxManager(path, directory / f'{name}.log')
                    cleanup.callback(manager.stop)
                    manager.check_config(str(KERNEL))
                    manager.start(str(KERNEL))
                    if name == 'client':
                        manager.wait_for_ports([http_port, socks_port])

                self.assertIn('peer-bootstrap.invalid', bootstrap_queries)
                self.assertNotIn('peer-bootstrap.invalid', queries)

                for name in ('negative-cache.invalid', 'positive-cache.invalid'):
                    with self.subTest(cache=name):
                        target = f'http://{name}:{http_server.server_port}/'
                        with self.assertRaises(OSError):
                            probe_route(bootstrap_port, targets=(target,))
                        self.assertIn(name, bootstrap_queries)
                        self.assertGreater(probe_route(http_port, targets=(target,)), 0)
                        self.assertIn(name, queries)

                # HTTP resource response proves a real WG handshake and remote TCP traffic.
                self.assertGreater(probe_route(http_port, targets=(f'http://10.24.0.1:{http_server.server_port}/',)), 0)
                with socket.create_connection(('127.0.0.1', http_port), timeout=6) as proxy:
                    proxy.sendall(f'GET http://10.24.0.1:{http_server.server_port}/ HTTP/1.1\r\nHost: wg-test\r\nConnection: close\r\n\r\n'.encode())
                    received = bytearray()
                    try:
                        while chunk := proxy.recv(65536):
                            received.extend(chunk)
                    except OSError:
                        from outward_app.core.connections import sanitize_connection_error
                        self.fail(sanitize_connection_error('\n'.join((directory / f'{name}.log').read_text(encoding='utf-8') for name in ('client', 'server'))))
                self.assertIn(b'outward-wireguard-encrypted-payload', received)
                self.assertGreater(probe_route(http_port, targets=(f'http://covered.invalid:{http_server.server_port}/',)), 0)
                self.assertIn('covered.invalid', queries)
                with self.assertRaises(OSError):
                    probe_route(http_port, targets=(f'http://uncovered.invalid:{http_server.server_port}/',))
                self.assertIn('uncovered.invalid', queries)

                # UDP payload travels over SOCKS5 -> WG -> loopback echo -> WG -> SOCKS5.
                with socket.create_connection(('127.0.0.1', socks_port), timeout=6) as control, socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as datagram:
                    control.sendall(b'\x05\x01\x00')
                    self.assertEqual(receive_exact(control, 2), b'\x05\x00')
                    control.sendall(b'\x05\x03\x00\x01' + b'\0' * 6)
                    reply = receive_exact(control, 10)
                    self.assertEqual(reply[:4], b'\x05\x00\x00\x01')
                    relay = (socket.inet_ntoa(reply[4:8]), struct.unpack('!H', reply[8:10])[0])
                    payload = b'outward-wireguard-udp-echo'
                    packet = b'\0\0\0\x01' + socket.inet_aton('10.24.0.1') + struct.pack('!H', echo.getsockname()[1]) + payload
                    datagram.settimeout(6)
                    datagram.sendto(packet, relay)
                    received, _ = datagram.recvfrom(2048)
                    self.assertTrue(received.endswith(payload))

                # A reachable direct localhost server must not turn an uncovered request green.
                with self.assertRaises(OSError):
                    probe_route(http_port, targets=(f'http://127.0.0.1:{http_server.server_port}/',))
                with self.assertRaises(OSError):
                    probe_route(http_port, targets=(f'http://10.24.0.1:{free_port()}/',))
        finally:
            http_server.shutdown()
            http_server.server_close()
            http_thread.join(2)
            stopped.set()
            echo_thread.join(2)
            dns_thread.join(2)
            bootstrap_thread.join(2)
            echo.close()
            dns.close()
            bootstrap.close()


if __name__ == '__main__':
    unittest.main()
