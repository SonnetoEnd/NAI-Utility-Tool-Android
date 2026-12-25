"""Offline storage and gallery verification on the isolated deviceCheck build."""
from check_editors import *

assert b'android.permission.INTERNET' not in adb('shell','dumpsys','package',PKG)

def probe(mode):
    adb('shell','am','force-stop',PKG)
    adb('shell','am','start','-W','-n',PKG+'/dev.naistudio.ProbeActivity','--es','mode',mode)
    pid = adb('shell','pidof', PKG).decode().strip()
    assert pid.isdigit()
    for _ in range(120):
        lines = adb('logcat','-d','--pid',pid,'-v','brief','-s','NaiAlbum:I','*:S').decode(errors='replace')
        if 'PASS' in lines:
            print(lines,flush=True)
            break
        if 'FAIL' in lines: raise RuntimeError(lines)
        time.sleep(.7)
    else: raise TimeoutError('Storage')

if '--ui-only' not in sys.argv:
    probe('choose')
    probe('album')

def click(text):
    tap(find(text,nodes()))

adb('shell','am','force-stop',PKG)
adb('shell','am','start','-W','-n',PKG+'/dev.naistudio.MainActivity')
time.sleep(1.2)
pid = adb('shell','pidof', PKG)
capture('gallery-home')
click('图库')
click('收藏')
capture('gallery-grid')
click('仅收藏')
find('取消收藏',nodes())
capture('gallery-favorites')
click('仅收藏')
click('全屏浏览')
first = nodes()
label = next(i['text'] for i in first if ' / ' in i['text'])
check_app()
adb('shell','input','swipe','930','1250','210','1250','350')
time.sleep(.7)
second = nodes()
next_label = next(i['text'] for i in second if ' / ' in i['text'])
assert label != next_label, (label,next_label)
print('Swipe',label,next_label,flush=True)
capture('gallery-viewer')
tap(find('退出预览',second))
click('设置')
click('亮色')
capture('settings-light')
click('桌面壁纸取色')
click('暗色')
capture('settings-dynamic')
click('跟随系统')
click('关闭')
click('图片操作')
capture('gallery-actions')
click('图片信息')
find('mountains, sunset',nodes())
click('返回图片操作')
click('仅使用种子')
find('生成预览',nodes())
assert pid == adb('shell','pidof',PKG)
print('PASS gallery and themes', flush=True)
adb('shell','am','force-stop',PKG)
adb('shell','am','start','-W','-n',PKG+'/dev.naistudio.MainActivity')
time.sleep(1.2)
click('图库')
find('取消收藏',nodes())
click('全部日期')
# Compose's dropdown has its own transient window title. Check both the
# activity and the actual menu package immediately before tapping its row.
def date_popup():
    focus = adb('shell','dumpsys','window').decode(errors='ignore')
    assert re.search(r'mFocusedApp=.*dev\.naistudio\.check/',focus)
    data = adb('exec-out','uiautomator','dump','/dev/tty')
    root = ET.fromstring(data[data.index(b'<?xml'):data.index(b'</hierarchy>')+12])
    return [n.attrib for n in root.iter('node') if n.get('package') == PKG and
            n.get('text','').endswith(' 及以前')]
dates = date_popup()
assert len(dates) >= 3
x,y,r,b = map(int,re.findall(r'\d+',dates[1]['bounds']))
adb('shell','input','tap',str((x+r)//2),str((y+b)//2))
time.sleep(.6)
day = dates[1]['text'].split()[0]
find(day,nodes())
capture('gallery-date')
click('缩略图大小')
find('默认',nodes())
click('图片操作')
click('发送到超分')
find('超分预览',nodes())
capture('gallery-upscale')
click('返回生成')
find('仅收藏',nodes())
print('PASS restart, date filter and upscale')
