"""Route-three source isolation checks; complemented by packaged DEX verification."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / 'app/src/main/java/dev/roy/applibrary'

class Route3IsolationTest(unittest.TestCase):
    def test_no_route_three_registration_in_module(self):
        entry = (APP / 'AppLibraryModule.kt').read_text()
        self.assertNotIn('route3.', entry)
        self.assertNotIn('Route3', entry)

    def test_no_model_loader_or_state_hooks_in_new_components(self):
        root = APP / 'lsp/route3'
        sources = list(root.rglob('*.kt'))
        self.assertTrue(sources)
        for file in sources:
            with self.subTest(file=file.name):
                content = file.read_text()
                for forbidden in ('ModernHookRegistry', 'shouldBindAllAppsForTaskbar', 'mAppsView',
                                  'mAllAppsController', 'createAnimationToNewWorkspace', 'reapplyState('):
                    self.assertNotIn(forbidden, content)

if __name__ == '__main__': unittest.main()
