"""Check read-only route-three host and workspace members against the saved firmware APK."""
import hashlib
from pathlib import Path
import sys
from zipfile import ZipFile
from check_route2_entry_dex import declarations, has_public_method
from check_route3_slot_dex import CHAIN, LAUNCHER, SHA, slot_contract

VERIFIED = {
    SHA: (170030012, "17.3.12"),
    "e666e1756cb683ebe5fbb5cdf2b297610f13f4d2cfe2e72412ae38462e848870": (170050004, "17.5.4"),
}

MANAGER = 'Lcom/android/launcher3/statemanager/StateManager;'
MODE = 'Lcom/android/launcher/mode/LauncherModeManager;'
STATE = 'Lcom/android/launcher3/LauncherState;'
WORKSPACE = 'Lcom/android/launcher3/OplusWorkspace;'
DRAG = 'Lcom/android/launcher3/dragndrop/OplusDragController;'
FLOATING = 'Lcom/android/launcher3/AbstractFloatingView;'
CONTEXT = 'Lcom/android/launcher3/views/ActivityContext;'

METHODS = [
    (LAUNCHER, 'getDragLayer', '()' + CHAIN[0], False),
    (LAUNCHER, 'getStateManager', '()' + MANAGER, False),
    (LAUNCHER, 'getWorkspace', '()' + WORKSPACE, False),
    (LAUNCHER, 'getDragController', '()' + DRAG, False),
    (LAUNCHER, 'isWorkspaceLoading', '()Z', False),
    (LAUNCHER, 'isAllAppsViewInSelectState', '()Z', False),
    (DRAG, 'isDragging', '()Z', False),
    (MANAGER, 'getSequenceId', '()J', False),
    (MANAGER, 'isInStableState', '(Lcom/android/launcher3/statemanager/BaseState;)Z', False),
    (MANAGER, 'isInTransition', '()Z', False),
    (MANAGER, 'isUserControlledAnimationActive', '()Z', False),
    (MANAGER, 'getState', '()Lcom/android/launcher3/statemanager/BaseState;', False),
    (MODE, 'getCurLauncherMode', '()Lcom/android/launcher/mode/LauncherMode;', False),
    (MODE, 'isStandardMode', '()Z', False),
    (MODE, 'isInDrawerMode', '()Z', False),
    (MODE, 'isInSimpleMode', '()Z', False),
    (MODE, 'isChangingMode', '()Z', False),
    (FLOATING, 'getTopOpenView', f'({CONTEXT}){FLOATING}', True),
    (FLOATING, 'getAnyCategory', f'({CONTEXT})Lcom/android/launcher3/allapps/categoryfolder/CategoryFolder;', True),
    (FLOATING, 'getAnyFolder', f'({CONTEXT})Lcom/android/launcher3/folder/Folder;', True),
    (WORKSPACE, 'getScreenIdForPageIndex', '(I)I', False),
    (WORKSPACE, 'getScrollForPage', '(I)I', False),
    (WORKSPACE, 'isSwitchingState', '()Z', False),
    (WORKSPACE, 'isPageInTransition', '()Z', False),
] + [(WORKSPACE, name, '()I', False) for name in ('getCurrentPage', 'getNextPage', 'getPageCount', 'getPanelCount')]


def main(apk):
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    if digest not in VERIFIED:
        raise ValueError('host read contract requires an audited firmware SHA')
    version, label = VERIFIED[digest]
    modern = version == 170050004
    methods = METHODS
    if modern:
        methods = [entry for entry in METHODS if entry[0] != MODE and entry[1] != 'isUserControlledAnimationActive']
        methods += [('Lpp5;', name, '()Z', False) for name in ('o', 'l', 'm')]
        methods += [(LAUNCHER, name, desc, False) for name, desc in (
            ('onNewIntent', '(Landroid/content/Intent;)V'), ('onCreate', '(Landroid/os/Bundle;)V'),
            ('onResume', '()V'), ('onPause', '()V'),
            ('onBackPressed', '()V'), ('dispatchTouchEvent', '(Landroid/view/MotionEvent;)Z'))]
    with ZipFile(apk) as z:
        classes = dict(x for n in z.namelist() if n.endswith('.dex') for x in declarations(z.read(n), typed_fields=True))
    missing = [(o, n, d) for o, n, d, static in methods if not has_public_method(classes, o, n, d, static=static)]
    if missing or not slot_contract(classes):
        raise ValueError(f'host read method or slot chain mismatch: {missing}')
    fields = [(STATE, 'NORMAL', STATE, 0x19)]
    if modern:
        animation = 'Lcom/android/launcher3/statemanager/StateManager$AnimationState;'
        fields += [
            ('Lpp5;', 'z', 'Lpp5;', 0x49), ('Lpp5;', 'u', 'Ly;', 0x1),
            ('Lpp5;', 't', 'Lcom/android/launcher/mode/LauncherMode;', 0x1), ('Lpp5;', 'v', 'Z', 0x1),
            (MANAGER, 'mConfig', animation, 0x11),
            (animation, 'playbackController', 'Lcom/android/launcher3/anim/AnimatorPlaybackController;', 0x1),
            (animation, 'multiAnimatorSet', 'Lon6;', 0x1),
        ]
        if classes[animation][0] != 'Lcom/android/launcher3/states/StateAnimationConfig;':
            raise ValueError('animation state superclass changed')
    else:
        fields += [(MODE, 'sInstance', MODE, 0x4a), (MODE, 'mAbsLauncherMode', 'Lcom/android/launcher/mode/a;', 0x2)]
    for owner, name, kind, access in fields:
        if classes[owner][2].get((name, kind)) != access:
            raise ValueError(f'host field contract mismatch: {owner}.{name}:{kind}')
    print(f'OK {label} ({version}): {len(methods)} public read/lifecycle methods, {len(fields)} exact fields and slot chain; no runtime claims')


if __name__ == '__main__':
    main(Path(sys.argv[1]))
