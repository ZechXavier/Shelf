import unittest

from check_route2_entry_dex import exact_drawer_contracts, has_public_method


class ExactDrawerContractTest(unittest.TestCase):
    def test_reject_wrong_return_private_bridge_and_static_mismatch(self):
        m = 'Lmanager;'
        classes = {m: (None, {('goToState', '(Z)Z'): 1, ('privateMethod', '()Z'): 2,
                              ('bridgeMethod', '()Z'): 0x1041, ('getInstance', '()Lmanager;'): 9}, {})}
        self.assertFalse(has_public_method(classes, m, 'goToState', '(Z)V'))
        self.assertFalse(has_public_method(classes, m, 'privateMethod', '()Z'))
        self.assertFalse(has_public_method(classes, m, 'bridgeMethod', '()Z'))
        self.assertFalse(has_public_method(classes, m, 'getInstance', '()Lmanager;'))
        self.assertTrue(has_public_method(classes, m, 'getInstance', '()Lmanager;', static=True))

    def test_inherited_public_descriptor_keeps_parameter_order(self):
        base = 'Lbase;'
        child = 'Lchild;'
        classes = {child: (base, {}, {}), base: (None, {('request', '(ZJ)V'): 1}, {})}
        self.assertTrue(has_public_method(classes, child, 'request', '(ZJ)V'))
        self.assertFalse(has_public_method(classes, child, 'request', '(JZ)V'))

    def test_empty_artifact_cannot_supply_any_exact_contract(self):
        count, missing = exact_drawer_contracts({})
        self.assertGreater(count, 0)
        self.assertEqual(count, len(missing))
        self.assertTrue(any(name == 'goToState' and 'AnimatorListener;' in desc for _, name, desc in missing))
