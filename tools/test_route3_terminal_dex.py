import unittest
from check_route3_terminal_dex import OWNER, FIELDS, METHODS, require


class TerminalDexContractTest(unittest.TestCase):
    def classes(self):
        classes = {OWNER: (None, {}, {(n, t): a for n, t, a in FIELDS})}
        for owner, name in METHODS:
            classes.setdefault(owner, (None, {}, {}))[1][name, '(Landroid/view/MotionEvent;)Z'] = 0x1
        return classes

    def test_checks_controller_types_and_access_in_the_actual_declaring_class(self):
        classes = self.classes()
        require(classes)
        name, descriptor, access = FIELDS[1]
        classes[OWNER][2][name, descriptor] = 0x9
        with self.assertRaisesRegex(ValueError, 'mActiveController'):
            require(classes)

    def test_bridge_or_missing_method_cannot_be_used_as_native_observer(self):
        for flags in (0, 0x1041):
            classes = self.classes()
            owner, name = METHODS[0]
            classes[owner][1][name, '(Landroid/view/MotionEvent;)Z'] = flags
            with self.assertRaisesRegex(ValueError, 'dispatchTouchEvent'):
                require(classes)
