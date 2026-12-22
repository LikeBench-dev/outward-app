"""Owned Pixel API35 AVD acceptance, actual launcher taps, no app-side test server.

The instrumentation fixture only imports synthetic profiles and exits. All VPN
start/stop actions below come from the launcher, including a fresh app process.
"""
import base64
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "app.outward.android"


def run(root, serial, source, rejected_source, marker_port, adb):
    assert serial.startswith('emulator-'), 'Launcher acceptance is restricted to its dedicated AVD'
    assert adb('emu', 'avd', 'name').splitlines()[0].strip() == 'Outward_API35', 'Unexpected AVD; no fixtures written'
    directory = root / '.impeccable/review/android-a5'
    directory.mkdir(parents=True, exist_ok=True)
    evidence = root / '.tools/android/widget-smoke'
    evidence.mkdir(parents=True, exist_ok=True)
    adb_path = root / '.tools/android/sdk/platform-tools/adb.exe'

    def shell(*parts, **kwargs):
        return adb('shell', *parts, **kwargs).strip()

    def tree():
        shell('uiautomator', 'dump', '/sdcard/outward-a5.xml')
        return ET.fromstring(shell('cat', '/sdcard/outward-a5.xml'))

    def nodes():
        return list(tree().iter('node'))

    def tap(node):
        x1, y1, x2, y2 = map(int, re.findall(r'\d+', node.attrib['bounds']))
        shell('input', 'tap', str((x1 + x2) // 2), str((y1 + y2) // 2))

    def find(predicate):
        return next(n for n in nodes() if predicate(n.attrib))

    def widget_nodes():
        return [n for n in nodes() if n.attrib.get('resource-id') == PACKAGE + ':id/widget_root']

    def wait_widgets(status, count=2, timeout=50):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            found = widget_nodes()
            if len(found) == count and all(', ' + status + ',' in n.attrib.get('content-desc', '') for n in found):
                return found
            time.sleep(.3)
        raise AssertionError('Launcher did not reach ' + status)

    def home():
        shell('input', 'keyevent', 'KEYCODE_HOME')

    def pin():
        home()
        shell('input', 'swipe', '540', '1200', '540', '1200', '800')
        tap(find(lambda a: a.get('text') == 'Widgets'))
        tap(find(lambda a: a.get('resource-id', '').endswith('widgets_search_bar_edit_text')))
        shell('input', 'text', 'Outward')
        shell('input', 'keyevent', 'KEYCODE_BACK')
        tap(find(lambda a: a.get('text') == 'Outward' and a.get('resource-id', '').endswith('app_title')))
        preview = find(lambda a: a.get('content-desc', '').startswith('Outward widget'))
        assert '1 wide by 1 high' in preview.attrib['content-desc'], 'Widget is not one launcher cell'
        tap(preview)
        tap(find(lambda a: a.get('content-desc') == 'Add Outward widget'))
        home()

    def fixture(text=source, mode='valid'):
        result = adb('shell', 'am', 'instrument', '-w', '-r', '-e', 'class', PACKAGE + '.WidgetLauncherFixtureTest',
                     '-e', 'sourceBase64', base64.b64encode(text.encode()).decode(), '-e', 'mode', mode,
                     PACKAGE + '.test/androidx.test.runner.AndroidJUnitRunner', timeout=60)
        (evidence / 'fixture.log').write_text(result, encoding='utf-8')
        assert 'OK (1 test)' in result, 'Launcher fixture failed; inspect fixture.log'
        # Configuration happens in the app before a normal launcher-only action.
        # Finishing instrumentation kills its process; launch once to leave that
        # test harness state, publish all copies, then close/kill it below.
        shell('am', 'start', '-W', '-n', PACKAGE + '/.MainActivity')
        home()

    def kill_process():
        pid = shell('pidof', PACKAGE) if running() else ''
        if pid:
            assert re.fullmatch(r'\d+', pid), 'Unexpected app PID set'
            shell('run-as', PACKAGE, 'kill', '-9', pid)
            time.sleep(.3)
        assert not running(), 'App process did not exit'
        return pid

    def running():
        try:
            return bool(shell('pidof', PACKAGE))
        except RuntimeError:
            return False

    def vpn():
        output = shell('dumpsys', 'connectivity')
        return any('NetworkAgentInfo{' in line and (match := re.search(r'Transports: ([^ ]+)', line))
                   and 'VPN' in match.group(1).split('|') for line in output.splitlines())

    def no_vpn():
        deadline = time.monotonic() + 8
        while vpn() and time.monotonic() < deadline:
            time.sleep(.2)
        assert not vpn(), 'Android VPN network survived stop/death'

    def capture(name):
        result = subprocess.run([str(adb_path), '-s', serial, 'exec-out', 'screencap', '-p'], capture_output=True, timeout=15,
                                creationflags=subprocess.CREATE_NO_WINDOW, check=True)
        assert result.stdout.startswith(b'\x89PNG\r\n\x1a\n')
        (directory / (name + '.png')).write_bytes(result.stdout)

    def through_tun():
        assert vpn(), 'Widget reports connected without Android VPN'
        output = shell("(printf 'GET / HTTP/1.0\\r\\nHost: marker\\r\\n\\r\\n'; sleep 3) | toybox nc -q 2 -w 5 -W 5 192.0.2.123 " + str(marker_port))
        assert 'outward-tun-tcp' in output, 'Launcher-started VPN did not carry TCP marker'
        output = shell('printf outward-tun-udp | toybox nc -u -w 3 -W 3 -q 1 192.0.2.123 ' + str(marker_port))
        assert 'outward-tun-udp' in output, 'Launcher-started VPN did not carry UDP marker'
        assert 'com.google.android.apps.nexuslauncher' in shell('dumpsys', 'activity', 'activities').split('topResumedActivity=')[-1].splitlines()[0], 'Widget opened an Activity'

    original_night = shell('cmd', 'uimode', 'night').split(':')[-1].strip()
    original_font = shell('settings', 'get', 'system', 'font_scale')
    assert original_font == '1.0' and 'Override' not in shell('wm', 'size') and '1080x2340' in shell('wm', 'size'), 'Restore the dedicated Pixel AVD display before launcher acceptance'
    try:
        print('Launcher: preparing two real 1x1 widgets', flush=True)
        shell('cmd', 'uimode', 'night', 'no')
        fixture()
        home()
        while len(widget_nodes()) < 2:
            pin()
        off = wait_widgets('Не подключено')
        capture('launcher-light-off')
        kill_process()
        print('Launcher: cold connect from a cached widget, TCP/UDP, both copies', flush=True)
        tap(off[0])
        wait_widgets('Подключено')
        through_tun()
        capture('launcher-light-on')
        shell('cmd', 'uimode', 'night', 'yes')
        time.sleep(1)
        capture('launcher-dark-on')
        tap(wait_widgets('Подключено')[1])
        wait_widgets('Не подключено'); no_vpn()
        capture('launcher-dark-off')
        shell('settings', 'put', 'system', 'font_scale', '2.0')
        wait_widgets('Не подключено')
        capture('launcher-large-font-off')
        shell('settings', 'put', 'system', 'font_scale', original_font)
        shell('cmd', 'uimode', 'night', 'no')

        print('Launcher: stale green after process death only refreshes, then fresh tap connects', flush=True)
        tap(wait_widgets('Не подключено')[0]); wait_widgets('Подключено')
        stale = widget_nodes()[0]
        kill_process(); no_vpn()
        tap(stale)
        wait_widgets('Не подключено'); no_vpn()
        tap(widget_nodes()[0]); wait_widgets('Подключено'); through_tun()
        tap(widget_nodes()[1]); wait_widgets('Не подключено'); no_vpn()

        print('Launcher: missing profile and revoked permission open setup, never silent connect', flush=True)
        fixture(mode='empty'); home()
        tap(wait_widgets('Не подключено')[0])
        assert any(n.attrib.get('text') == 'Добавить профиль' for n in nodes()), 'Missing profile did not open editor'
        capture('launcher-profile-setup')
        home(); no_vpn()
        shell('appops', 'set', PACKAGE, 'ACTIVATE_VPN', 'deny')
        fixture(); home()
        tap(wait_widgets('Не подключено')[0])
        assert any(n.attrib.get('text') == 'Разрешение VPN' for n in nodes()), 'Missing permission did not open explanation'
        capture('launcher-permission-setup')
        tap(find(lambda a: a.get('text') == 'Отмена')); home(); no_vpn()
        shell('appops', 'set', PACKAGE, 'ACTIVATE_VPN', 'allow')

        print('Launcher: failed authentication and cancellation', flush=True)
        fixture(rejected_source); home()
        tap(wait_widgets('Не подключено')[0])
        wait_widgets('Ошибка подключения', timeout=55); no_vpn()
        capture('launcher-error')
        tap(widget_nodes()[0])
        deadline = time.monotonic() + 8
        while time.monotonic() < deadline:
            found = widget_nodes()
            if any(any(status in n.attrib.get('content-desc', '') for status in ('Подключение,', 'Проверка соединения,')) for n in found):
                capture('launcher-connecting'); tap(found[0]); break
        else:
            raise AssertionError('Retry did not expose a cancellable stage')
        wait_widgets('Не подключено'); no_vpn()

        print('Launcher: reboot refresh, cold start and stop', flush=True)
        fixture(); home()
        adb('reboot')
        adb('wait-for-device', timeout=60)
        deadline = time.monotonic() + 75
        while time.monotonic() < deadline:
            try:
                if shell('getprop', 'sys.boot_completed', timeout=5) == '1':
                    break
            except RuntimeError:
                pass
            time.sleep(.5)
        else:
            raise AssertionError('Owned AVD did not reboot')
        shell('wm', 'dismiss-keyguard'); home()
        wait_widgets('Не подключено'); no_vpn()
        tap(widget_nodes()[0]); wait_widgets('Подключено'); through_tun()
        tap(widget_nodes()[1]); wait_widgets('Не подключено'); no_vpn()
        capture('launcher-after-reboot')

        print('Launcher: Android force-stop disables widgets; explicit app launch restores them', flush=True)
        shell('am', 'force-stop', PACKAGE)
        assert 'stopped=true' in shell('dumpsys', 'package', PACKAGE)
        capture('launcher-system-force-stopped')
        shell('am', 'start', '-W', '-n', PACKAGE + '/.MainActivity'); home()
        assert all(n.attrib.get('enabled') == 'true' for n in wait_widgets('Не подключено'))
        no_vpn()
        return dict(cold_start=True, two_copies=True, real_launcher=True, tcp_udp=True, process_death_refresh=True,
                    missing_profile_setup=True, permission_setup=True, auth_error=True, cancellation=True,
                    reboot=True, force_stop_recovery=True)
    finally:
        if vpn():
            kill_process(); no_vpn()
        shell('appops', 'set', PACKAGE, 'ACTIVATE_VPN', 'allow')
        if original_night in ('auto', 'no', 'yes'):
            shell('cmd', 'uimode', 'night', original_night)
        shell('settings', 'delete' if original_font == 'null' else 'put', 'system', 'font_scale', *([] if original_font == 'null' else [original_font]))
