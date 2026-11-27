"""Verify only the declarations needed by the unregistered terminal dispatch observer."""
import hashlib
from pathlib import Path
import sys
from zipfile import ZipFile

from check_route2_entry_dex import declarations
from check_route3_slot_dex import SHA

OWNER = 'Lcom/android/launcher3/views/BaseDragLayer;'
FIELDS = (
    ('mTouchDispatchState', 'I', 0x2),
    ('mActiveController', 'Lcom/android/launcher3/util/TouchController;', 0x4),
    ('mProxyTouchController', 'Lcom/android/launcher3/util/TouchController;', 0x4),
    ('mLastHandleProxyTouchEventConsumer', OWNER[:-1] + '$ProxyTouchEventConsumer;', 0x2),
)
METHODS = (
    ('Lcom/android/launcher/Launcher;', 'dispatchTouchEvent'),
    ('Lcom/android/launcher3/OplusWorkspace;', 'onTouchEvent'),
)


def require(classes):
    fields = classes.get(OWNER, (None, {}, {}))[2]
    for name, descriptor, flags in FIELDS:
        if fields.get((name, descriptor)) != flags:
            raise ValueError(f'changed native controller field: {name}')
    for owner, name in METHODS:
        if classes.get(owner, (None, {}, {}))[1].get((name, '(Landroid/view/MotionEvent;)Z')) != 0x1:
            raise ValueError(f'changed native observer method: {owner}.{name}')


def main(apk):
    with apk.open('rb') as source:
        if hashlib.file_digest(source, 'sha256').hexdigest() != SHA:
            raise ValueError('observer is pinned to the saved Launcher 17.3.12')
    with ZipFile(apk) as archive:
        classes = dict(item for name in archive.namelist() if name.endswith('.dex')
                       for item in declarations(archive.read(name), typed_fields=True))
    require(classes)
    print('OK: exact terminal dispatch declarations and controller fields; original method semantics audited separately')


if __name__ == '__main__':
    main(Path(sys.argv[1]))
