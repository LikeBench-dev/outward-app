"""Android A4 UI matrix on an owned emulator. Restores its display/permission state."""
from pathlib import Path
import argparse
import json
import re
import subprocess


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--serial', default='emulator-5554')
    parser.add_argument('--quick', action='store_true', help='Normal tests/captures only')
    parser.add_argument('--beta', action='store_true', help='Use the locally test-signed non-debuggable beta')
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[3]
    adb = root / '.tools/android/sdk/platform-tools/adb.exe'
    output = root / ('.tools/android/beta-ui' if args.beta else '.tools/android/a4-ui')
    output.mkdir(parents=True, exist_ok=True)
    review = root / '.impeccable/review/android'
    review.mkdir(parents=True, exist_ok=True)
    flags = subprocess.CREATE_NO_WINDOW
    def command(*parts, binary=False, timeout=180):
        result = subprocess.run([str(adb), '-s', args.serial, *parts], capture_output=True, timeout=timeout, creationflags=flags)
        if result.returncode:
            raise RuntimeError(result.stderr.decode('utf-8', errors='replace'))
        return result.stdout if binary else result.stdout.decode('utf-8', errors='replace')
    def shell(*parts):
        return command('shell', *parts).strip()
    def override(value):
        found = re.search(r'Override (?:size|density): (.*)', value)
        return found.group(1) if found else 'reset'
    original = dict(font=shell('settings', 'get', 'system', 'font_scale'), size=override(shell('wm', 'size')),
                    density=override(shell('wm', 'density')), rotation=shell('settings', 'get', 'system', 'user_rotation'),
                    accelerometer=shell('settings', 'get', 'system', 'accelerometer_rotation'))
    (output / 'original-settings.json').write_text(json.dumps(original, indent=2), encoding='utf-8')
    variant = 'beta' if args.beta else 'debug'
    app = root / f'mobile/android/app/build/outputs/apk/{variant}/app-{variant}.apk'
    test = root / f'mobile/android/app/build/outputs/apk/androidTest/{variant}/app-{variant}-androidTest.apk'
    command('install', '-r', '-t', str(app), timeout=90)
    command('install', '-r', '-t', str(test), timeout=90)
    had_camera = bool(re.search(r'android.permission.CAMERA: granted=true', shell('dumpsys', 'package', 'app.outward.android')))
    def run(label, classes, count, variant=''):
        print('Testing ' + label, flush=True)
        result = command('shell', 'am', 'instrument', '-w', '-r', '-e', 'class', classes, '-e', 'variant', variant or '-normal',
                         'app.outward.android.test/androidx.test.runner.AndroidJUnitRunner', timeout=240)
        (output / f'{label}.log').write_text(result, encoding='utf-8')
        if f'OK ({count} tests)' not in result and not (count == 1 and 'OK (1 test)' in result):
            raise RuntimeError(result[-18000:])
        print('PASS ' + label, flush=True)
    def restore_setting(key, value):
        shell('settings', 'delete' if value == 'null' else 'put', 'system', key, *([] if value == 'null' else [value]))
    try:
        shell('settings', 'put', 'system', 'font_scale', '1.0')
        shell('settings', 'put', 'system', 'accelerometer_rotation', '0')
        shell('settings', 'put', 'system', 'user_rotation', '0')
        classes = ','.join('app.outward.android.' + name for name in ('ProfileStoreTest', 'CoordinatorUiTest', 'ImportPipelineTest', 'AppUiTest'))
        run('normal', classes, 13)
        if not args.quick:
            shell('wm', 'size', '720x1280'); shell('wm', 'density', '320')
            shell('settings', 'put', 'system', 'font_scale', '2.0')
            run('compact-large', 'app.outward.android.AppUiTest#screensAndLivePreferencesKeepTheActiveSession', 1, '-large')
            run('compact-large-recovery', 'app.outward.android.AppUiTest#recoveryStatesStayReadableAndCanBeStopped', 1, '-large')
            shell('settings', 'put', 'system', 'font_scale', '1.0')
            shell('wm', 'size', original['size']); shell('wm', 'density', original['density'])
            shell('settings', 'put', 'system', 'user_rotation', '1')
            run('landscape', 'app.outward.android.AppUiTest#screensAndLivePreferencesKeepTheActiveSession', 1, '-landscape')
        capture_dir = '/sdcard/Android/data/app.outward.android/files/ui-captures' if args.beta else 'cache/a4-captures'
        names = (shell('ls', capture_dir) if args.beta else shell('run-as', 'app.outward.android', 'ls', capture_dir)).splitlines()
        count = 0
        for name in names:
            if not re.fullmatch(r'[a-zA-Z0-9_-]+\.png', name):
                continue
            suffixes = ('-normal.png',) if args.quick else ('-normal.png', '-large.png', '-landscape.png')
            if not name.endswith(suffixes):
                continue
            data = (command('exec-out', 'cat', capture_dir + '/' + name, binary=True) if args.beta else
                    command('exec-out', 'run-as', 'app.outward.android', 'cat', capture_dir + '/' + name, binary=True))
            assert data.startswith(b'\x89PNG\r\n\x1a\n')
            (review / name).write_bytes(data)
            count += 1
        print(f'Captured {count} native PNGs in {review}', flush=True)
    finally:
        restore_setting('font_scale', original['font'])
        restore_setting('user_rotation', original['rotation'])
        restore_setting('accelerometer_rotation', original['accelerometer'])
        shell('wm', 'size', original['size']); shell('wm', 'density', original['density'])
        if not had_camera:
            shell('pm', 'revoke', 'app.outward.android', 'android.permission.CAMERA')


if __name__ == '__main__':
    main()
