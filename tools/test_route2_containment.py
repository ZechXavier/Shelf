"""Tripwire for the quarantined route-two binary. This is source wiring, not a device test."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / 'app/src/main/java/dev/roy/applibrary'


class Route2ContainmentTest(unittest.TestCase):
    def test_only_module_entrypoint_stays_guarded(self):
        init = ROOT / 'app/src/main/resources/META-INF/xposed/java_init.list'
        self.assertEqual(init.read_text().split(), ['dev.roy.applibrary.AppLibraryModule'])
        module = (APP / 'AppLibraryModule.kt').read_text()
        for name in ('onModuleLoaded', 'onPackageReady', 'tryInstall'):
            with self.subTest(callback=name):
                self.assertRegex(module, rf'fun {name}\([^)]*\)\s*\{{\s*(?://[^\n]*\s*)*if \(BuildConfig.ROUTE2_LIBRARY_BUILD\) return\b')
        self.assertNotIn('Route2LibraryHook.install', module)

    def test_ui_does_not_publish_or_advertise_an_enabled_preference(self):
        ui = (APP / 'SettingsActivity.kt').read_text()
        self.assertRegex(ui, r'fun pushToFramework\(\): Boolean\s*\{\s*(?://[^\n]*\s*)*if \(BuildConfig.ROUTE2_LIBRARY_BUILD\) return false')
        self.assertRegex(ui, r'toggle = Switch\(this\)\.apply\s*\{\s*isEnabled = !BuildConfig.ROUTE2_LIBRARY_BUILD\s*isChecked = isEnabled &&')
        self.assertRegex(ui, r'if \(BuildConfig.ROUTE2_LIBRARY_BUILD\)\s*\{[^{}]*heroStatusView.text = "路线二已隔离"')
        self.assertIn('if (!BuildConfig.ROUTE2_LIBRARY_BUILD) setOnClickListener { showInteractionDebug() }', ui)

    def test_experiment_does_not_reintroduce_startup_writes(self):
        route = APP / 'lsp/route2'
        self.assertFalse((route / 'Route2StandardModel.kt').exists())
        self.assertFalse((route / 'Route2LibraryHook.kt').exists())
        self.assertFalse((route / 'Route2NativeDriver.kt').exists())
        for name in ('Route2CategorySlot.kt', 'Route2OemDrawerPort.kt'):
            source = (route / name).read_text()
            self.assertNotRegex(source, r'preBindAllApps|shouldBindAllAppsForTaskbar|warmHidden|\.requestLayout\(')

    def test_passive_drawer_experiment_is_not_installed(self):
        for owner in ('AppLibraryModule.kt', 'lsp/route2/Route2Observer.kt'):
            self.assertNotRegex((APP / owner).read_text(), r'Route2OemDrawerPort|Route2OemTerminalInput')
        input_port = (APP / 'lsp/route2/Route2OemTerminalInput.kt').read_text()
        self.assertNotRegex(input_port, r'MotionEvent\.obtain|dispatchTouchEvent\(|installFast|\.setAction\(')
        self.assertIn('observer.dispatch(sample, { eligibility(sample) }, original)', input_port)
        port = (APP / 'lsp/route2/Route2OemDrawerPort.kt').read_text()
        self.assertNotRegex(port, r'installFast|switchLauncherMode|showAllAppsFromIntent|switchToTab|createAnimationToNewWorkspace|reapplyState')
        self.assertEqual(1, port.count('api.goToState.invoke('))

    def test_artifact_distinct_from_faulty_entry_build(self):
        gradle = (ROOT / 'app/build.gradle.kts').read_text()
        self.assertRegex(gradle, r'versionCode = when \{[^\n]*route2LibraryBuild -> (?:18|19|[2-9][0-9]+)\b')
        self.assertIn('val route2LibraryBuild = !route2ProbeBuild && !legacyBuild && !drawerDemoBuild', gradle)
        self.assertIn('providers.gradleProperty("shelfDrawerDemo").orNull == "true"', gradle)
        self.assertIn('route2LibraryBuild -> "1.5.0-route2-contained.1"', gradle)


if __name__ == '__main__':
    unittest.main()
