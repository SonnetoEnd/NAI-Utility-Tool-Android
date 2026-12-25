"""Panel regression. Only use with the offline QA variant. dimPanel does not need root."""
import shlex
import socket
from check_editors import *

mode = sys.argv[2]
assert mode in ('preview', 'volume', 'touch', 'stall', 'panel', 'longPanel', 'dimPanel', 'shade')
if mode != 'dimPanel':
    assert adb('shell','id','-u').strip() == b'0'
assert b'android.permission.INTERNET' not in adb('shell','dumpsys','package',PKG)
assert b'showing=false' in adb('shell','dumpsys','window','policy')
assert b'nai_panel_test' not in adb('reverse','--list')
script = Path('app/src/main/res/raw/panel_session.sh').read_text(encoding='utf-8')
adb('shell','am','force-stop',PKG)
adb('shell','am','start','-W','-n',PKG+'/'+APP+'.MainActivity')
time.sleep(1.6)
tap(find('设置', nodes()))
dim = mode in ('dimPanel','shade')
tap(find('低亮度信息屏' if dim else 'Root 关闭面板', nodes()))
if dim:
    settings = nodes()
    label = find('Root 防下拉', settings)
    y = int(re.findall(r'\d+',label['bounds'])[1])
    switch = min((n for n in settings if n['checkable']=='true'),
                 key=lambda n: abs(int(re.findall(r'\d+',n['bounds'])[1])-y))
    if (switch['checked']=='true') != (mode=='shade'):
        tap(label)
tap(find('关闭', nodes()))
if mode in ('panel','longPanel','dimPanel','shade'):
    adb('shell','am','force-stop',PKG)
    adb('shell','am','start','-W','-n',PKG+'/'+APP+'.ProbeActivity','--es','mode','dimPanel' if dim else mode)
    time.sleep(3.7 if dim else 1.6)
    controls = nodes()
    capture('panel-running')
    confirm = next(item for item in controls if item['text'].strip() == '伪息屏')
else:
    tap(find('工具',nodes()))
    settings = nodes()
    capture('panel-tools')
    confirm = find('试用 5 秒', settings)
if mode == 'dimPanel':
    tap(confirm)
    start = time.monotonic()
    def reading():
        for _ in range(3):
            try:
                ui = nodes()
            except ValueError:  # uiautomator can time out during a frame change
                continue
            counter = next((n for n in ui if re.fullmatch(r'\d+/10', n['text'])), None)
            if counter:
                break
        else:
            raise AssertionError('Missing counter')
        points = int(next(n['text'] for n in ui if n['text'].startswith('Anlas')).split()[1].replace(',', ''))
        find(f'V5  {100 - (10000 - points)}%', ui)
        battery = next(n['text'] for n in ui if re.match(r'电量 \d+%  ·  ', n['text']))
        print(counter['text'], counter['bounds'], points, battery, flush=True)
        return int(counter['text'].split('/')[0]), counter['bounds'], points
    first = reading()
    assert b'sbrt=0.025' in adb('shell','dumpsys','window')
    time.sleep(max(0, start + 31 - time.monotonic()))
    second = reading()
    assert first[0] < second[0] and first[1] != second[1] and first[2] > second[2]
    time.sleep(max(0, start + 48 - time.monotonic()))
    find('图库',nodes())
    assert b'sbrt=0.025' not in adb('shell','dumpsys','window')
    assert b'done dimPanel saved=10 active=0' in adb('logcat','-d','-s','NaiProbe:I','*:S')
    print('dimPanel passed')
    sys.exit(0)
if mode == 'shade':
    apk = adb('shell','pm','path',PKG).decode().strip().removeprefix('package:')
    script = 'CLASSPATH='+shlex.quote(apk)+' /system/bin/app_process /system/bin '+APP+'.ShadeGuard'
server = socket.socket()
server.bind(('127.0.0.1',0))
server.listen(1)
server.settimeout(8)
endpoint = 'localabstract:nai_panel_test'
adb('reverse',endpoint,'tcp:'+str(server.getsockname()[1]))
guard = None
def power():
    return [line.strip() for line in adb('shell','dumpsys','SurfaceFlinger').splitlines() if b'powerMode=' in line][0]
try:
    tap(confirm)
    conn,_ = server.accept()
    with conn, conn.makefile('rb') as client:
        check_app()
        conn.settimeout(8)
        guard = subprocess.Popen(['adb','-s',sys.argv[1],'shell','-T','su -c '+shlex.quote(script)],
                                 stdin=subprocess.PIPE,stdout=subprocess.PIPE)
        assert guard.stdout.readline().strip() == b'ready'
        conn.sendall(b'ready\n')
        start = time.monotonic()
        last = -10
        triggered = False
        while True:
            command = client.readline(12)
            if not command: break
            assert command in (b'off\n',b'hold\n',b'restore\n')
            if command == b'off\n':
                check_app()
            guard.stdin.write(command)
            guard.stdin.flush()
            result = guard.stdout.readline().strip()
            assert result in (b'dark',b'held',b'restored'), result
            conn.sendall(result+b'\n')
            if result == b'restored': break
            elapsed = time.monotonic()-start
            if mode == 'shade':
                if not triggered:
                    time.sleep(.65)
                    check_app()
                    flags = adb('shell','dumpsys','statusbar')
                    assert b'pkg=com.sonneto.naitoolandroid' in flags
                    adb('shell','input','swipe','220','1','220','1600','325')
                    adb('shell','input','swipe','1050','1','1050','1550','325')
                    time.sleep(.35)
                    check_app()
                    assert b'sbrt=0.025' in adb('shell','dumpsys','window')
                    triggered=True
                if elapsed > 8:
                    adb('shell','input','keyevent','KEYCODE_VOLUME_UP')
                continue
            if elapsed-last >= 10:
                time.sleep(.35)
                print(round(elapsed,1),power(),flush=True)
                assert power() == b'powerMode=Off'
                assert b'mWakefulness=Awake' in adb('shell','dumpsys','power')
                check_app()
                last = elapsed
            if mode == 'touch' and not triggered:
                check_app()
                adb('shell','input tap 450 550; sleep 0.12; input tap 450 550')
                triggered = True
            if mode == 'volume' and not triggered:
                adb('shell','input','keyevent','KEYCODE_VOLUME_UP')
                triggered = True
            if mode == 'stall':
                assert guard.wait(timeout=12)==0
                break
        guard.stdin.close()
        guard.wait(timeout=10)
        time.sleep(.6)
        seconds = time.monotonic()-start
        print(mode,'restored after',round(seconds,1),'seconds',power(),flush=True)
        if mode == 'shade':
            assert triggered and seconds > 8
            assert b'sbrt=0.025' not in adb('shell','dumpsys','window')
            assert b'pkg=com.sonneto.naitoolandroid' not in adb('shell','dumpsys','statusbar')
        assert power() == b'powerMode=On'
        if mode == 'preview': assert 5 <= seconds < 8
        if mode == 'volume': assert seconds < 4
        if mode == 'touch':
            print('Double tap detected' if seconds < 4 else 'No touch response, automatic restore used')
        if mode == 'stall': assert 7 < seconds < 12
        if mode in ('panel','longPanel'):
            assert seconds > (175 if mode=='longPanel' else 12)
            assert b'PARTIAL_WAKE_LOCK                 \'NAI:Generation\'' not in adb('shell','dumpsys','power')
            time.sleep(.5)
            result = adb('logcat','-d','-s','NaiProbe:I','*:S').decode(errors='ignore')
            print(result[:200])
finally:
    server.close()
    adb('reverse','--remove',endpoint)
    if guard:
        if guard.poll() is None:
            guard.stdin.close()
            guard.wait(timeout=10)
        if power() == b'powerMode=Off':
            adb('shell','cmd','display','power-reset','0')
