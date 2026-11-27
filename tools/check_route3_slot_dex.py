"""Verify the exact OEM slot getter and superclass chain against the saved 17.3.12 DEX."""
from pathlib import Path
import hashlib
import sys
from zipfile import ZipFile
from check_route2_entry_dex import declarations, has_public_method

LAUNCHER = 'Lcom/android/launcher/Launcher;'
CHAIN = (
    'Lcom/android/launcher3/OplusDragLayer;',
    'Lcom/android/launcher3/dragndrop/DragLayer;',
    'Lcom/android/launcher3/views/BaseDragLayer;',
    'Lcom/android/launcher3/InsettableFrameLayout;',
    'Landroid/widget/FrameLayout;',
)
SHA = 'af89139f18857f5c9e130cd492f08dc1a3e26b131aec74490432b2c590ac972e'


def slot_contract(classes):
    return has_public_method(classes, LAUNCHER, 'getDragLayer', '()' + CHAIN[0]) and all(
        child in classes and classes[child][0] == parent for child, parent in zip(CHAIN, CHAIN[1:])
    )


def main(apk):
    if hashlib.sha256(apk.read_bytes()).hexdigest() != SHA:
        raise ValueError('slot contract is for the inspected 17.3.12 artifact only')
    with ZipFile(apk) as z:
        classes = dict(x for n in z.namelist() if n.endswith('.dex') for x in declarations(z.read(n)))
    if not slot_contract(classes):
        raise ValueError('OEM drag layer getter or parent chain does not match')
    print('OK: exact public getDragLayer return type and four superclass edges; no runtime claims')


if __name__ == '__main__':
    main(Path(sys.argv[1]))
