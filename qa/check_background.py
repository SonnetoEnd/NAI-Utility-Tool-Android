"""Run a local-only foreground session on a dedicated deviceCheck install."""
from check_editors import *

mode = sys.argv[2]
expected = {'single': ['1/1'], 'finite': ['1/3','2/3','3/3'], 'unlimited': ['1/∞','2/∞']}[mode]
sleep_screen = '--sleep' in sys.argv
assert b'android.permission.INTERNET' not in adb('shell','dumpsys','package',PKG)
assert b'mWakefulness=Awake' in adb('shell','dumpsys','power')
adb('shell','am','force-stop',PKG)
adb('shell','am','start','-W','-n',PKG+'/dev.naistudio.ProbeActivity','--es','mode',mode)
pid = adb('shell','pidof',PKG).decode().strip()
assert pid.isdigit()
output = ''
def logs():
    global output
    rows = adb('logcat','-d','--pid',pid,'-v','brief','-s','NaiProbe:I','*:S').decode(errors='replace')
    for row in rows.splitlines():
        if 'NaiProbe' in row and row not in output:
            output += row + '\n'
    return output

def wake_held():
    return any(b'NAI:Generation' in line and b'PARTIAL_WAKE_LOCK' in line for line in adb('shell','dumpsys','power').splitlines())

for _ in range(30):
    if 'start '+mode in logs(): break
    time.sleep(.15)
else: raise AssertionError('Probe did not start')
check_app()
adb('shell','input','keyevent','KEYCODE_HOME')
try:
    if sleep_screen:
        adb('shell','input','keyevent','KEYCODE_SLEEP')
    time.sleep(.5)
    assert wake_held()
    assert b'isForeground=true' in adb('shell','dumpsys','activity','services',PKG)
    for _ in range(60):
        output = logs()
        if 'done '+mode in output: break
        time.sleep(.4)
    print(output,flush=True)
    assert 'done '+mode+' saved='+str(len(expected))+' active=0' in output
    assert not wake_held()
    assert b'isForeground=true' not in adb('shell','dumpsys','activity','services',PKG)
    for counter in expected:
        assert 'title='+counter+' ' in output
    if sleep_screen:
        assert 'active=0 awake=false' in output
finally:
    if sleep_screen:
        adb('shell','input','keyevent','KEYCODE_WAKEUP')
