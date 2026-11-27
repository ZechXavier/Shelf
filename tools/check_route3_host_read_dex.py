"""Check read-only route-three host and workspace members against the saved firmware APK."""
import hashlib
from pathlib import Path
import sys
from zipfile import ZipFile
from check_route2_entry_dex import declarations, has_public_method
from check_route3_slot_dex import CHAIN, LAUNCHER, SHA, slot_contract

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
    if hashlib.sha256(apk.read_bytes()).hexdigest() != SHA:
        raise ValueError('host read contract is for the inspected 17.3.12 artifact only')
    with ZipFile(apk) as z:
        classes = dict(x for n in z.namelist() if n.endswith('.dex') for x in declarations(z.read(n), typed_fields=True))
    missing = [(o, n, d) for o, n, d, static in METHODS if not has_public_method(classes, o, n, d, static=static)]
    if missing or not slot_contract(classes):
        raise ValueError(f'host read method or slot chain mismatch: {missing}')
    if classes[MODE][2].get(('sInstance', MODE)) != 0x4a:
        raise ValueError('existing mode manager is not the expected private static volatile field')
    if classes[MODE][2].get(('mAbsLauncherMode', 'Lcom/android/launcher/mode/a;')) != 0x2:
        raise ValueError('mode identity is not the expected private instance field')
    if classes[STATE][2].get(('NORMAL', STATE)) != 0x19:
        raise ValueError('NORMAL is not the expected public static final native state')
    print(f'OK: {len(METHODS)} exact public read methods, native NORMAL, private mode identity and slot chain; no runtime claims')


if __name__ == '__main__':
    main(Path(sys.argv[1]))
