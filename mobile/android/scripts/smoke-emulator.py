"""Controlled SS/Reality/WG server + TEST-NET markers; never changes host routes.

Requires a built debug or local-beta APK/test APK, pinned Windows sing-box, and a running
Android emulator. All credentials are generated solely for this local test.
"""
from __future__ import annotations

import argparse
import base64
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
import secrets
import socket
import socketserver
import struct
import subprocess
import threading
import time


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial", default="emulator-5554")
    parser.add_argument("--beta", action="store_true", help="Test the non-debuggable, locally test-signed beta APK")
    protocols = ("ss", "reality", "wireguard")
    parser.add_argument("--protocol", choices=protocols, default="ss")
    parser.add_argument("--backup-protocol", choices=protocols, help="Failover target (defaults to the primary protocol)")
    parser.add_argument("--launcher", action="store_true", help="Exercise two actual Pixel Launcher widgets, including process death and reboot")
    parser.add_argument("--network", action="store_true", help="Owned AVD network loss, recovery and dual-stack payload acceptance")
    parser.add_argument("--failover", action="store_true", help="Stop the primary server and verify the backup on the owned AVD")
    parser.add_argument("--bootstrap-hostname", nargs="?", const="10.0.2.2.sslip.io", help="Endpoint name that the AVD's physical DNS resolves to 10.0.2.2; public sslip.io is the default test dependency")
    parser.add_argument("--cycles", type=int, default=3)
    parser.add_argument("--stress-only", action="store_true", help="Only repeated start/stop after the first real traffic check; requires --network")
    args = parser.parse_args()
    if args.failover and (args.network or args.launcher):
        parser.error("Use --failover as a standalone test")
    if args.backup_protocol and not args.failover:
        parser.error("--backup-protocol requires --failover")
    backup_protocol = args.backup_protocol or args.protocol
    if args.beta and (args.network or args.launcher):
        parser.error("Beta mode runs VPN/widget PendingIntent checks; extended launcher/network fixtures require debug")
    root = Path(__file__).resolve().parents[3]
    if args.network and args.launcher or args.stress_only and not args.network or not 1 <= args.cycles <= 100:
        raise SystemExit("Choose one acceptance mode and 1..100 cycles")
    variant = "beta" if args.beta else "debug"
    runtime = root / ".tools/android"
    if args.failover:
        runtime = runtime / f"{variant}-failover" / f"{args.protocol}-to-{backup_protocol}"
    else:
        mode = ("beta-smoke" if args.beta else "network-stress" if args.stress_only else
                "network-smoke" if args.network else "widget-smoke" if args.launcher else "emulator-smoke")
        runtime = runtime / mode / args.protocol
    runtime.mkdir(parents=True, exist_ok=True)
    (runtime / "result.json").write_text(json.dumps({"protocol": args.protocol, "passed": False}), encoding="utf-8")
    adb = root / ".tools/android/sdk/platform-tools/adb.exe"
    engine = root / "bin/sing-box.exe"
    app = root / f"mobile/android/app/build/outputs/apk/{variant}/app-{variant}.apk"
    tests = root / f"mobile/android/app/build/outputs/apk/androidTest/{variant}/app-{variant}-androidTest.apk"
    for required in (adb, engine, app, tests):
        if not required.is_file():
            raise SystemExit(f"Missing prerequisite: {required}")
    markers = {"tcp": 0, "udp": 0, "private_dns": 0, "dns": 0, "dns_failure": 0}
    if args.bootstrap_hostname and {item[4][0] for item in socket.getaddrinfo(args.bootstrap_hostname, 443, 0, socket.SOCK_STREAM)} != {"10.0.2.2"}:
        raise RuntimeError("Bootstrap test hostname must resolve only to the emulator host alias 10.0.2.2")
    flags = subprocess.CREATE_NO_WINDOW

    class DNSMarker(socketserver.BaseRequestHandler):
        def handle(self):
            packet, transport = self.request
            markers["dns"] += 1
            try:
                offset, labels = 12, []
                while packet[offset]:
                    length = packet[offset]
                    labels.append(packet[offset + 1:offset + length + 1].decode("ascii"))
                    offset += length + 1
                name = ".".join(labels)
                qtype = struct.unpack("!H", packet[offset + 1:offset + 3])[0]
                question = packet[12:offset + 5]
                addresses = []
                if qtype == 1:
                    if name in ("outward-marker.invalid", args.bootstrap_hostname):
                        addresses = ["192.0.2.123"]
                        markers["private_dns"] += 1
                    else:
                        addresses = list(dict.fromkeys(item[4][0] for item in socket.getaddrinfo(name, 443, socket.AF_INET, socket.SOCK_STREAM)))[:4]
                answers = b"".join(b"\xc0\x0c" + struct.pack("!HHIH", 1, 1, 30, 4) + socket.inet_aton(address) for address in addresses)
                transport.sendto(packet[:2] + b"\x81\x80" + struct.pack("!HHHH", 1, len(addresses), 0, 0) + question + answers, self.client_address)
            except (OSError, ValueError, IndexError, struct.error):
                markers["dns_failure"] += 1

    outage_start = restored = None

    def stop_primary():
        nonlocal outage_start
        outage_start = time.monotonic()
        server.terminate()

    class HTTPMarker(BaseHTTPRequestHandler):
        def do_POST(self):
            nonlocal server
            if not args.network or self.path not in ("/__backend/stop", "/__backend/start"):
                self.send_error(404)
                return
            if self.path.endswith("stop"):
                server.terminate()
                server.wait(timeout=10)
            elif server.poll() is not None:
                server = subprocess.Popen([str(engine), "run", "-c", str(config_file)], stdout=log,
                                          stderr=subprocess.STDOUT, creationflags=flags)
                time.sleep(.3)
            self.send_response(204)
            self.end_headers()

        def do_GET(self):
            nonlocal restored
            markers["tcp"] += 1
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b"outward-tun-tcp")
            if args.failover and self.headers.get("Host") == "192.0.2.123":
                # Both timestamps come from the host, independent of the AVD clock.
                if outage_start is None:
                    threading.Timer(.25, stop_primary).start()
                elif restored is None and server.poll() is not None:
                    restored = time.monotonic()

        def log_message(self, *_):
            pass

    class UDPMarker(socketserver.BaseRequestHandler):
        def handle(self):
            markers["udp"] += 1
            data, transport = self.request
            transport.sendto(data, self.client_address)

    http = ThreadingHTTPServer(("127.0.0.1", 0), HTTPMarker)
    udp = socketserver.ThreadingUDPServer(("127.0.0.1", http.server_port), UDPMarker)
    dns = socketserver.ThreadingUDPServer(("127.0.0.1", 0), DNSMarker)
    http.daemon_threads = True
    udp.daemon_threads = True
    dns.daemon_threads = True

    def make_server(protocol):
        with socket.socket() as reservation:
            reservation.bind(("127.0.0.1", 0))
            proxy_port = reservation.getsockname()[1]
        password = secrets.token_urlsafe(24)
        config = {
            "log": {"level": "info"},
            "inbounds": [{"type": "shadowsocks", "listen": "127.0.0.1", "listen_port": proxy_port,
                          "method": "aes-128-gcm", "password": password}],
            "outbounds": [{"type": "direct", "tag": "direct"}],
            "route": {"final": "direct", "rules": [{"ip_cidr": ["192.0.2.123/32", "2001:db8::123/128"],
                       "action": "route-options", "override_address": "127.0.0.1"}]},
        }
        source = f"ss://aes-128-gcm:{password}@10.0.2.2:{proxy_port}"
        rejected_source = source.replace(password, secrets.token_urlsafe(24))

        def keypair(kind):
            result = subprocess.run([str(engine), "generate", kind], capture_output=True, text=True, timeout=10, creationflags=flags)
            if result.returncode:
                raise RuntimeError("Could not generate disposable test keys")
            return dict(line.split(": ", 1) for line in result.stdout.strip().splitlines())

        if protocol == "reality":
            keys = keypair("reality-keypair")
            uuid = "00000000-0000-4000-8000-000000000001"
            # Resolve the test TLS handshake host through Windows' resolver before
            # starting the server; keep the real SNI and TLS handshake unchanged.
            handshake_ip = socket.getaddrinfo("www.cloudflare.com", 443, socket.AF_INET, socket.SOCK_STREAM)[0][4][0]
            config["inbounds"] = [{"type": "vless", "listen": "127.0.0.1", "listen_port": proxy_port,
                "users": [{"uuid": uuid, "flow": "xtls-rprx-vision"}],
                "tls": {"enabled": True, "server_name": "www.cloudflare.com", "reality": {
                    "enabled": True, "handshake": {"server": handshake_ip, "server_port": 443},
                    "private_key": keys["PrivateKey"], "short_id": ["1234"]}}}]
            source = f"vless://{uuid}@10.0.2.2:{proxy_port}?security=reality&type=tcp&pbk={keys['PublicKey']}&sid=1234&sni=www.cloudflare.com&flow=xtls-rprx-vision"
            password = uuid  # The ciphertext assertion checks a protocol secret.
            rejected_source = source.replace(uuid, "00000000-0000-4000-8000-000000000002")
        elif protocol == "wireguard":
            server_keys, client_keys = keypair("wg-keypair"), keypair("wg-keypair")
            psk = base64.b64encode(secrets.token_bytes(32)).decode("ascii")
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as reservation:
                reservation.bind(("127.0.0.1", 0))
                proxy_port = reservation.getsockname()[1]
            del config["inbounds"]
            config["endpoints"] = [{"type": "wireguard", "tag": "wg", "system": False,
                "address": ["10.24.0.1/32"], "private_key": server_keys["PrivateKey"], "listen_port": proxy_port,
                "peers": [{"public_key": client_keys["PublicKey"], "pre_shared_key": psk, "allowed_ips": ["10.24.0.2/32"]}]}]
            # A separate address avoids libbox's built-in local-endpoint -> loopback
            # rewrite before route matching. This DNS exists only inside the test WG.
            config["route"]["rules"].insert(0, {"ip_cidr": ["10.24.0.53/32"], "port": 53,
                "action": "route-options", "override_address": "127.0.0.1", "override_port": dns.server_address[1]})
            source = f"[Interface]\nPrivateKey={client_keys['PrivateKey']}\nAddress=10.24.0.2/32\nDNS=10.24.0.53\nMTU=1408\n[Peer]\nPublicKey={server_keys['PublicKey']}\nPresharedKey={psk}\nEndpoint=10.0.2.2:{proxy_port}\nAllowedIPs=0.0.0.0/0\nPersistentKeepalive=25"
            password = client_keys["PrivateKey"]
            rejected_source = source.replace(psk, base64.b64encode(secrets.token_bytes(32)).decode("ascii"))
        if args.bootstrap_hostname:
            source = source.replace("10.0.2.2:", args.bootstrap_hostname + ":")
            rejected_source = rejected_source.replace("10.0.2.2:", args.bootstrap_hostname + ":")
        if args.network:
            config["route"]["rules"].insert(0, {"ip_cidr": ["192.0.2.53/32"], "port": 53,
                "action": "route-options", "override_address": "127.0.0.1", "override_port": dns.server_address[1]})
            if protocol == "wireguard":
                config["endpoints"][0]["address"].append("fd24::1/128")
                config["endpoints"][0]["peers"][0]["allowed_ips"].append("fd24::2/128")
                source = source.replace("Address=10.24.0.2/32", "Address=10.24.0.2/32,fd24::2/128").replace("AllowedIPs=0.0.0.0/0", "AllowedIPs=0.0.0.0/0,::/0")
        return config, source, rejected_source, proxy_port, password

    config, source, rejected_source, proxy_port, password = make_server(args.protocol)
    config_file = runtime / "server.json"
    config_file.write_text(json.dumps(config), encoding="utf-8")
    backup = None
    if args.failover:
        backup_settings, backup_source, _, backup_port, _ = make_server(backup_protocol)
        assert backup_port != proxy_port
        backup_config = runtime / "backup.json"
        backup_config.write_text(json.dumps(backup_settings), encoding="utf-8")
        subprocess.run([str(engine), "check", "-c", str(backup_config)], check=True, creationflags=flags)

    def run_adb(*command, timeout=30):
        result = subprocess.run([str(adb), "-s", args.serial, *command], capture_output=True,
                                text=True, encoding="utf-8", errors="replace", timeout=timeout,
                                creationflags=flags)
        if result.returncode:
            raise RuntimeError(f"adb {command[0]} failed: {result.stderr}")
        return result.stdout

    subprocess.run([str(engine), "check", "-c", str(config_file)], check=True, creationflags=flags)
    threading.Thread(target=http.serve_forever, daemon=True).start()
    threading.Thread(target=udp.serve_forever, daemon=True).start()
    threading.Thread(target=dns.serve_forever, daemon=True).start()
    log = (runtime / "server.log").open("w", encoding="utf-8")
    server = subprocess.Popen([str(engine), "run", "-c", str(config_file)], stdout=log,
                              stderr=subprocess.STDOUT, creationflags=flags)
    try:
        if args.network or args.beta or args.failover:
            name = run_adb("emu", "avd", "name").splitlines()[0].strip()
            if name != "Outward_API35":
                raise RuntimeError("Network acceptance is restricted to the owned Outward_API35 AVD")
        if args.failover:
            backup = subprocess.Popen([str(engine), "run", "-c", str(backup_config)], stdout=log,
                                      stderr=subprocess.STDOUT, creationflags=flags)
        for _ in range(50):
            if server.poll() is not None:
                raise RuntimeError("Local test engine exited; inspect ignored emulator-smoke/server.log")
            if args.protocol == "wireguard":
                time.sleep(.2)  # UDP has no accept handshake; the test proves readiness.
                break
            try:
                with socket.create_connection(("127.0.0.1", proxy_port), timeout=.2):
                    break
            except OSError:
                time.sleep(.1)
        print(f"Installing {variant} and instrumentation APKs", flush=True)
        run_adb("install", "-r", "-t", str(app), timeout=90)
        run_adb("install", "-r", "-t", str(tests), timeout=90)
        run_adb("shell", "appops", "set", "app.outward.android", "ACTIVATE_VPN", "allow")
        if args.launcher:
            from widget_launcher import run
            acceptance = run(root, args.serial, source, rejected_source, http.server_port, run_adb)
            assert markers["tcp"] > 0 and markers["udp"] > 0, "Launcher traffic did not reach the controlled server"
            (runtime / "result.json").write_text(json.dumps(dict(protocol=args.protocol, passed=True, markers=markers, **acceptance), indent=2), encoding="utf-8")
            print(f"PASS launcher {args.protocol}: {markers}; cold start, shared state, setup, error, reboot and force-stop verified", flush=True)
            return
        print(f"Testing {args.protocol}: " + ("primary outage and ordered failover" if args.failover else
              "network transitions, recovery, DNS isolation and cleanup cycles" if args.network else
              "encrypted storage, real TUN, TCP/UDP, invalid credentials and disconnect"), flush=True)
        result = run_adb("shell", "am", "instrument", "-w", "-r", "-e", "class", "app.outward.android.NetworkRecoveryTest" if args.network else "app.outward.android.VpnSmokeTest",
                         "-e", "serverPort", str(proxy_port), "-e", "markerPort", str(http.server_port),
                         "-e", "password", password,
                         *(["-e", "backupSource", base64.b64encode(backup_source.encode()).decode()] if args.failover else []),
                         "-e", "cycles", str(args.cycles),
                         "-e", "stressOnly", str(args.stress_only).lower(),
                         *(["-e", "bootstrapHostname", args.bootstrap_hostname] if args.bootstrap_hostname else []),
                         "-e", "sourceBase64", base64.b64encode(source.encode()).decode(),
                         "-e", "rejectedSourceBase64", base64.b64encode(rejected_source.encode()).decode(),
                         "-e", "checkPrivateDns", str(backup_protocol == "wireguard").lower(),
                         "app.outward.android.test/androidx.test.runner.AndroidJUnitRunner", timeout=300 + args.cycles * 15 if args.network or args.failover else 150)
        (runtime / "instrumentation.log").write_text(result, encoding="utf-8")
        if "OK (1 test)" not in result:
            # This test never echoes its source/credentials in an assertion.
            raise RuntimeError(f"Local marker counts: {markers}\n{result}")
        if not markers["tcp"] or not markers["udp"]:
            raise RuntimeError(f"No end-to-end marker traffic: {markers}")
        if "wireguard" in (args.protocol, backup_protocol) and not markers["private_dns"]:
            raise RuntimeError("The WG profile DNS did not receive the private hostname query")
        if args.failover:
            if outage_start is None or restored is None or backup.poll() is not None or markers["tcp"] < 2:
                raise RuntimeError("Expected marker traffic before and after the primary stopped")
            timing = re.search(r"failover=(\w+)->(\w+) detect_ms=(\d+) grace_ms=(\d+) verify_ms=(\d+)", result)
            if not timing:
                raise RuntimeError("Missing failover timing from instrumentation")
            primary, target, detect, grace, verify = timing.groups()
            names = {"ss": "SHADOWSOCKS", "reality": "VLESS", "wireguard": "WIREGUARD"}
            if (primary, target) != (names[args.protocol], names[backup_protocol]):
                raise RuntimeError(f"Unexpected protocol pair: {primary} -> {target}")
            outage_ms = round((restored - outage_start) * 1000)
            report = dict(passed=outage_ms <= 30000, failover=True, primary=primary, backup=target, markers=markers,
                          outage_ms=outage_ms,
                          detect_ms=int(detect), grace_ms=int(grace), verify_ms=int(verify))
            (runtime / "result.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
            if not report["passed"]:
                raise RuntimeError(f"Backup TCP marker took {outage_ms} ms after primary shutdown (limit 30000 ms)")
            print(f"PASS {timing[0]} outage_ms={outage_ms} {markers}", flush=True)
            return
        if args.network:
            captures = [] if args.stress_only else ["waiting-before-tun-real.png", "waiting-real.png", "failed-real.png", "recovered-real.png"]
            for name in captures + ["resources.csv", "resources-1.txt", f"resources-{args.cycles}.txt"]:
                run_adb("pull", f"/sdcard/Android/data/app.outward.android/files/a6-{name}", str(runtime / name))
            (runtime / "result.json").write_text(json.dumps(dict(protocol=args.protocol, passed=True, markers=markers,
                cycles=args.cycles, retained_tun=not args.stress_only, bounded_recovery=not args.stress_only, dual_stack_payload=True,
                physical_bootstrap=bool(args.bootstrap_hostname), ipv6_only_upstream=False), indent=2), encoding="utf-8")
            print(f"PASS {'stress' if args.stress_only else 'network'} {args.protocol}: {markers}; dual-stack, {args.cycles} cleanup cycles and bounded FD/threads", flush=True)
            return
        (runtime / "result.json").write_text(json.dumps({"protocol": args.protocol, "passed": True,
            "markers": markers, "invalid_credentials_rejected": True, "background_restart": True,
            "os_vpn_removed": True, "profile_snapshot": True, "selected_profile_widget": True,
            "retry_after_error": True, "cancel_during_verification": True}, indent=2), encoding="utf-8")
        print(f"PASS {args.protocol}: {markers}; encrypted profile, invalid credentials and disconnect verified", flush=True)
    finally:
        if backup is not None:
            backup.terminate()
            backup.wait(timeout=10)
        server.terminate()
        try:
            server.wait(timeout=10)
        except subprocess.TimeoutExpired:
            server.kill()
            server.wait(timeout=5)
        log.close()
        http.shutdown()
        http.server_close()
        udp.shutdown()
        udp.server_close()
        dns.shutdown()
        dns.server_close()


if __name__ == "__main__":
    main()
