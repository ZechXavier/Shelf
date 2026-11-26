"""External, single-action laboratory baseline. No Shelf hooks, logcat, screenshots or installation.
Run ONLY on a separate test device with explicit serial. Only write: one HOME intent if opted in.
A positive result is evidence for that intent, NOT for a physical navbar gesture or first boot.
"""
import argparse
import json
import re
import subprocess
import sys
import time
from dataclasses import dataclass

SHELF = 'dev.roy.applibrary'
LAUNCHER = 'com.android.launcher'
COMP = r'[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+'


class Inconclusive(Exception):
    pass


def canonical(raw):
    if not re.fullmatch(COMP, raw):
        raise Inconclusive('unrecognized_component')
    pkg, cls = raw.split('/')
    return pkg + '/' + (pkg + cls if cls.startswith('.') else cls)


def one(values, reason):
    unique = set(values)
    if len(unique) != 1:
        raise Inconclusive(reason)
    return unique.pop()


def focused(window_dump):
    display = one(re.findall(r'\bmTopFocusedDisplayId=(\d+)\b', window_dump), 'unknown_focused_display')
    if display != '0':
        raise Inconclusive('not_primary_display')
    return one([(int(u), canonical(c)) for u,c in re.findall(
        rf'\bmCurrentFocus=Window\{{[^}}\n]*?\bu(\d+) ({COMP})\}}', window_dump)], 'ambiguous_or_missing_focus')


def resumed(activity_dump):
    return one([(int(u),canonical(c)) for u,c in re.findall(
        rf'\b(?:topResumedActivity|mTopResumedActivity)=ActivityRecord\{{[^}}\n]*?\bu(\d+) ({COMP})(?=\s|\}})',activity_dump)], 'ambiguous_or_missing_resumed_activity')


def layer_for(names, target):
    pkg,cls = target.split('/')
    variants = [target]
    if cls.startswith(pkg+'.'):
        variants.append(pkg+'/'+cls[len(pkg):])
    # Require an actual app buffer layer, not a task leash, splash screen, or wallpaper.
    pattern = r'^(?:'+'|'.join(map(re.escape, variants))+r')\(BLAST\)#\d+$'
    return one([n for n in names.splitlines() if re.fullmatch(pattern,n)], 'missing_or_ambiguous_home_buffer_layer')


def last_presented(latency):
    rows = latency.strip().splitlines()
    if not rows or not rows[0].strip().isdigit():
        raise Inconclusive('frame_history_unavailable')
    times = []
    for line in rows[1:]:
        items = line.split()
        if len(items) != 3 or not all(x.isdecimal() for x in items):
            raise Inconclusive('unrecognized_frame_history')
        desired,actual,ready = map(int,items)
        if all(0 < x < 2**63-1 for x in (desired,actual,ready)):
            times.append(actual)  # second column: actual presentation time; ignore pending fences.
    return max(times,default=0)


@dataclass(frozen=True)
class Sample:
    instance: tuple   # PID + /proc/PID/stat starttime; PID alone is not sufficient.
    focus: tuple
    resumed: tuple


def evaluate(start, before, after, manager, home, old_frame, new_frame):
    if start.focus != manager or start.resumed != manager:
        return 'wrong_foreground_at_start'
    if start.instance != before.instance or start.instance != after.instance:
        return 'launcher_restarted'
    if before.focus != home or after.focus != home or before.resumed != home or after.resumed != home:
        return 'home_not_stably_focused_and_resumed'
    if new_frame <= old_frame or new_frame == 0:
        return 'no_fresh_home_frame'
    return 'home_intent_handoff_observed'


class Lab:
    def __init__(self, serial):
        self.serial = serial

    def sh(self, *args, timeout=5):
        # adb shell reparses its command; always quote every argument, including OEM layer names.
        import shlex
        try:
            p = subprocess.run(['adb','-s',self.serial,'shell',shlex.join(args)],capture_output=True,text=True,timeout=timeout)
        except (OSError,subprocess.TimeoutExpired):
            raise Inconclusive('adb_unavailable_or_timeout') from None
        if p.returncode:
            raise Inconclusive('diagnostic_command_failed')
        return p.stdout

    def identity(self):
        pid = self.sh('pidof',LAUNCHER).strip()
        if not pid.isdecimal(): raise Inconclusive('missing_launcher_process')
        stat = self.sh('cat','/proc/'+pid+'/stat').strip().rpartition(')')[2].split()
        if len(stat)<20 or not stat[19].isdigit(): raise Inconclusive('no_process_start_time')
        return pid, stat[19]  # field 22, suffix begins with field 3

    def sample(self):
        return Sample(self.identity(), focused(self.sh('dumpsys','window','displays')), resumed(self.sh('dumpsys','activity','activities')))

    def run(self, manual=False):
        uid = self.sh('am','get-current-user').strip()
        if not uid.isdecimal(): raise Inconclusive('unknown_user')
        options = ('-a','android.intent.action.MAIN','-c','android.intent.category.HOME')
        answer = self.sh('cmd','package','resolve-activity','--brief','--user',uid,*options)
        component = one([canonical(l.strip()) for l in answer.splitlines() if re.fullmatch(COMP,l.strip())], 'no_default_home')
        if component.split('/')[0] != LAUNCHER: raise Inconclusive('unexpected_default_launcher')
        home = (int(uid),component); manager = (int(uid),canonical(SHELF+'/.SettingsActivity'))
        start = self.sample()
        if start.focus != manager or start.resumed != manager: raise Inconclusive('wrong_foreground_at_start')
        # A layer may be created on return. Start with all OEM layer names (memory only).
        old_names = self.sh('dumpsys','SurfaceFlinger','--list').splitlines()
        if not old_names or any('Permission Denial' in n for n in old_names): raise Inconclusive('no_layer_inventory')
        if manual:
            print('基线已记录。请仅在独立测试设备上做一次手动 Home；完成或失败后按回车。',file=sys.stderr)
            try: input()
            except EOFError: raise Inconclusive('no_manual_observation') from None
        else:
            # Exactly one action. Timeout/ambiguous launch result is never retried.
            response = self.sh('am','start','-W','--user',uid,*options,timeout=12)
            if not re.search(r'^Status:\s*ok\s*$',response,re.M): raise Inconclusive('home_request_not_acknowledged')
        before = self.sample()
        if before.instance != start.instance: raise Inconclusive('launcher_restarted')
        if before.focus != home or before.resumed != home: raise Inconclusive('home_not_focused_and_resumed')
        layer = layer_for(self.sh('dumpsys','SurfaceFlinger','--list'),component)
        # Require forward progress AFTER focus; a static launcher with no new frames is unknown.
        frame0 = last_presented(self.sh('dumpsys','SurfaceFlinger','--latency',layer))
        time.sleep(0.3)
        frame1 = last_presented(self.sh('dumpsys','SurfaceFlinger','--latency',layer))
        if layer_for(self.sh('dumpsys','SurfaceFlinger','--list'),component) != layer: raise Inconclusive('replaced_home_layer')
        return evaluate(start,before,self.sample(),manager,home,frame0,frame1)


def main():
    p = argparse.ArgumentParser(description=__doc__); p.add_argument('--serial',required=True)
    mode = p.add_mutually_exclusive_group(required=True)
    mode.add_argument('--send-one-home-on-test-device',action='store_true')
    mode.add_argument('--observe-manual-home-on-test-device',action='store_true')
    a = p.parse_args(); manual = a.observe_manual_home_on_test_device
    try: result = Lab(a.serial).run(manual=manual)
    except Inconclusive as e: result = str(e)
    ok = result == 'home_intent_handoff_observed'
    if manual and ok: result = 'home_visible_after_operator_action'
    print(json.dumps({'action':'operator_reported_home' if manual else 'shell_home_intent','verdict':'observed' if ok else 'not_proven','reason':result}))
    return 0 if ok else 2

if __name__ == '__main__': sys.exit(main())
