import unittest

from check_route3_slot_dex import CHAIN, LAUNCHER, slot_contract


class SlotDexContractTest(unittest.TestCase):
    def setUp(self):
        self.base = 'Lcom/android/launcher3/Launcher;'
        self.classes = {child: (parent, {}, {}) for child, parent in zip(CHAIN, CHAIN[1:])}
        self.classes[LAUNCHER] = (self.base, {}, {})
        self.methods = {('getDragLayer', '()' + CHAIN[0]): 0x1}
        self.classes[self.base] = (None, self.methods, {})

    def test_inherited_exact_public_getter_is_accepted(self):
        self.assertTrue(slot_contract(self.classes))

    def test_generic_bridge_without_public_exact_getter_is_rejected(self):
        self.methods.clear()
        self.methods[('getDragLayer', '()' + CHAIN[2])] = 0x1041
        self.assertFalse(slot_contract(self.classes))

    def test_different_layout_inheritance_is_rejected(self):
        self.classes[CHAIN[2]] = (CHAIN[4], {}, {})
        self.assertFalse(slot_contract(self.classes))
