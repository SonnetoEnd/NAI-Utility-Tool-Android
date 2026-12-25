"""Exercise Android's actual ICU and the editor sheets on an isolated deviceCheck build."""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

APP = 'com.sonneto.naitoolandroid'
PKG = APP + '.check'
OUT = Path('app/build/device-check')
OUT.mkdir(parents=True, exist_ok=True)

def adb(*args):
    return subprocess.check_output(['adb', '-s', sys.argv[1], *args], timeout=25)

def check_app():
    focus = adb('shell', 'dumpsys', 'window').decode(errors='ignore')
    if not re.search(r'mCurrentFocus=.*' + re.escape(PKG) + '/', focus):
        raise RuntimeError('Isolated test app is not focused')

def nodes():
    check_app()
    data = adb('exec-out', 'uiautomator', 'dump', '/dev/tty')
    root = ET.fromstring(data[data.index(b'<?xml'):data.index(b'</hierarchy>')+12])
    return [node.attrib for node in root.iter('node') if node.get('package') == PKG]

def find(label, elements):
    for item in elements:
        if label in (item['content-desc'], item['text']):
            return item
    raise AssertionError(f'Cannot find {label!r} in test app')

def tap(item):
    check_app()
    x, y, r, b = map(int, re.findall(r'\d+', item['bounds']))
    adb('shell','input','tap',str((x+r)//2),str((y+b)//2))
    time.sleep(.55)

def capture(name):
    check_app()
    (OUT / (name + '.png')).write_bytes(adb('exec-out','screencap','-p'))

if __name__ == '__main__':
    adb('shell','am','start','-W','-n',PKG+'/'+APP+'.MainActivity')
    time.sleep(1)
    pid = adb('shell','pidof',PKG)
    home = nodes()
    find('接入 API', home)
    for menu, label, name in [('规范化提示词','转换为小写','normalize'),
                              ('随机风格提示词','换一组','style'),
                              ('随机风格提示词（指定）','画师牌库','style-custom'),
                              ('快捷提示词','添加一条','shortcuts')]:
        tap(find('编辑',home))
        tap(find(menu,nodes()))
        dialog = nodes()
        find(label,dialog)
        if name == 'style':
            tap(find('换一组',dialog))
            dialog = nodes()
            assert any('不重复' in item['text'] for item in dialog)
        capture(name)
        tap(find('关闭',dialog))
        home = nodes()
        find('编辑',home)
        assert pid == adb('shell','pidof',PKG)
        print(name, 'opened and returned to home, process unchanged', flush=True)
