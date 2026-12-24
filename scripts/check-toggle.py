"""Run on a disposable emulator with Wisp's Settings tab open, VPN disconnected."""
import re
import subprocess
import sys
import time
from xml.etree import ElementTree as ET

SERIAL = sys.argv[1] if len(sys.argv) == 2 else ''
if not re.fullmatch(r'emulator-\d+', SERIAL):
    sys.exit('Usage: python scripts/check-toggle.py emulator-5554')


def adb(*args):
    return subprocess.check_output(['adb', '-s', SERIAL, *args], timeout=15).decode().strip()


def switch():
    xml = adb('exec-out', 'uiautomator', 'dump', '/dev/tty').partition('</hierarchy>')[0]
    root = ET.fromstring(xml + '</hierarchy>')
    for row in root.iter('node'):
        if row.get('package') != 'com.wisp.app' or row.get('checkable') != 'true':
            continue
        if not any(n.get('text') == '离开直连时自动连接' for n in row.iter('node')):
            continue
        left, top, right, bottom = map(int, re.findall(r'\d+', row.get('bounds')))
        return row.get('checked') == 'true', f'input tap {(left+right)//2} {(top+bottom)//2}'
    raise RuntimeError('请打开 Wisp 的“设置”，确保“离开直连时自动连接”一行可见')


def check_pid():
    if adb('shell', 'pidof com.wisp.app') != pid:
        raise RuntimeError('Wisp 进程已重启，请检查 adb logcat -b crash')


pid = adb('shell', 'pidof com.wisp.app')
initial, _ = switch()
scale = 'global animator_duration_scale'
previous = adb('shell', 'settings get ' + scale)
try:
    adb('shell', 'settings put ' + scale + ' 1')
    time.sleep(.5)
    for count in (1, 1, 8):
        before, tap = switch()
        adb('shell', '; '.join([tap] * count))
        time.sleep(.8)
        check_pid()
        if count == 1 and switch()[0] == before:
            raise RuntimeError('开关状态未改变')
finally:
    adb('shell', 'settings delete ' + scale if previous == 'null' else f'settings put {scale} {previous}')
    check_pid()
    after, tap = switch()
    if after != initial:
        adb('shell', tap)
        time.sleep(.8)
        if switch()[0] != initial:
            raise RuntimeError('开关未恢复原值')
print('PASS: animated on/off and rapid reversal, same process, original settings restored')
