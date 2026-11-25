#!/usr/bin/env python3
"""Extract ONEXTBox RightmostCategories into dev.roy.applibrary.

Copies 13 audited files (+ DexThreadPolicy, required by ApkDexSession),
renames package com.mi.onextbox -> dev.roy.applibrary, applies the two
approved bug fixes (B1 drawer-scope rescue, B8 .single{} -> firstOrNull),
and strips dead references (HookConfigSnapshot/BuildConfig/RuntimeDiagnostics/
ModernHookBridge) per EXTRACTION_AUDIT.md.
"""
import re
import shutil
from pathlib import Path

UP = Path.home() / "workspace/ios-applibrary-module/upstream"
DST = Path.home() / "workspace/ios-applibrary-module/app-library"
SRC_ROOT = UP / "app/src/main/java/com/mi/onextbox"
OUT_ROOT = DST / "app/src/main/java/dev/roy/applibrary"

COPIES = [
    ("lsp/LauncherCategoryPageHooker.kt", "lsp/LauncherCategoryPageHooker.kt"),
    ("lsp/LauncherCategoryPanel.kt", "lsp/LauncherCategoryPanel.kt"),
    ("lsp/LauncherCategoryTopBlur.kt", "lsp/LauncherCategoryTopBlur.kt"),
    ("lsp/LauncherCategoryModeScope.kt", "lsp/LauncherCategoryModeScope.kt"),
    ("lsp/LauncherCategoryStateReapply.kt", "lsp/LauncherCategoryStateReapply.kt"),
    ("lsp/LauncherCategoryPageRules.kt", "lsp/LauncherCategoryPageRules.kt"),
    ("lsp/LauncherDexResolver.kt", "lsp/LauncherDexResolver.kt"),
    ("lsp/LauncherDynamicTargets.kt", "lsp/LauncherDynamicTargets.kt"),
    ("lsp/LauncherModeApi.kt", "lsp/LauncherModeApi.kt"),
    ("lsp/ApkDexSession.kt", "lsp/ApkDexSession.kt"),
    ("lsp/DexDescriptorStore.kt", "lsp/DexDescriptorStore.kt"),
    ("lsp/DexThreadPolicy.kt", "lsp/DexThreadPolicy.kt"),
    ("lsp/compat/ModernReflect.kt", "lsp/compat/ModernReflect.kt"),
    ("lsp/HostClassLookup.java", "lsp/HostClassLookup.java"),
]

TESTS = [
    ("lsp/LauncherCategoryPageRulesTest.kt", "lsp/LauncherCategoryPageRulesTest.kt"),
    ("lsp/LauncherCategoryModeScopeTest.kt", "lsp/LauncherCategoryModeScopeTest.kt"),
]


def rename(text: str) -> str:
    return text.replace("com.mi.onextbox", "dev.roy.applibrary")


def fix_dex_resolver(text: str) -> str:
    text = text.replace(
        "import dev.roy.applibrary.lsp.compat.HookConfigSnapshot\n", "")
    text = text.replace(
        'val generation = HookConfigSnapshot.int("developer_dex_cache_generation", 0) ?: 0',
        "val generation = 0 // standalone module: no developer dex-cache generation key")
    text = text.replace(
        'saved.optLong("moduleBuild") == com.mi.onextbox.BuildConfig.APP_BUILD_TIMESTAMP',
        'saved.optLong("moduleBuild") == dev.roy.applibrary.BuildConfig.APP_BUILD_TIMESTAMP')
    # fully-qualified BuildConfig reference after package rename is already
    # dev.roy.applibrary.BuildConfig; the line above only matched the old one,
    # so handle the renamed form too.
    text = text.replace(
        'saved.optLong("moduleBuild") == dev.roy.applibrary.BuildConfig.APP_BUILD_TIMESTAMP',
        'saved.optLong("moduleBuild") == dev.roy.applibrary.BuildConfig.APP_BUILD_TIMESTAMP')
    text = text.replace(
        'saved.optString("adaptation") == HookConfigSnapshot.adaptationVersion().name)',
        'saved.optString("adaptation") == ADAPTATION)',
        )
    text = text.replace(
        '.put("moduleBuild", dev.roy.applibrary.BuildConfig.APP_BUILD_TIMESTAMP)',
        '.put("moduleBuild", dev.roy.applibrary.BuildConfig.APP_BUILD_TIMESTAMP)')
    text = text.replace(
        '.put("adaptation", HookConfigSnapshot.adaptationVersion().name)',
        '.put("adaptation", ADAPTATION)')
    # Add the ADAPTATION constant next to SCHEMA.
    text = text.replace(
        "    private const val SCHEMA = 2\n",
        "    private const val SCHEMA = 2\n"
        "    // Standalone module only supports ColorOS 17 (see BUILD_NOTES.md H5).\n"
        "    private const val ADAPTATION = \"ColorOs17\"\n")
    return text


def fix_apk_dex_session(text: str) -> str:
    # Drop the RuntimeDiagnostics.event call (diagnostics shim is intentionally
    # not shipped); keep session cleanup semantics identical.
    text = re.sub(
        r"            if \(session\.bridge != null\) dev\.roy\.applibrary\.diagnostics\.RuntimeDiagnostics\.event\(\"dex\", \"DexKit session\",\n"
        r"                \"Shared APK queries and session cleanup\", android\.os\.SystemClock\.elapsedRealtime\(\) - session\.started\)\n",
        "", text)
    return text


def fix_modern_reflect(text: str) -> str:
    # findAndHookMethod / ModernHookBridge / ModernMethodHook are unused by the
    # Category code; the bridge pulls in AdaptationHookGate + HotReloadSession.
    # Strip them instead of copying the whole hot-reload chain.
    start = text.find("    fun findAndHookMethod(")
    end = text.find("    internal fun findMethodExact(")
    assert start != -1 and end != -1 and start < end, "ModernReflect anchors not found"
    text = text[:start] + text[end:]
    text = text.replace(
        "/** Reflection helpers required by ONextBox hook targets, with no legacy API dependency. */",
        "/** Reflection helpers for the App Library hook targets (from ONEXTBox, GPL-3.0). */")
    return text


def fix_state_reapply(text: str) -> str:
    # B8: .single{} throws when PME110's StateManager has a different
    # reapplyState overload set -> whole feature dies at NativeApi construction.
    # Take the first match; null means "reapply unavailable", warned at call time.
    old = """internal class LauncherCategoryStateReapply(owner: Class<*>) {
    private val boolean = Boolean::class.javaPrimitiveType!!
    private val int = Int::class.javaPrimitiveType!!
    private val methods = owner.declaredMethods.filter { it.name == "reapplyState" && it.returnType == Void.TYPE }
    val method = methods.firstOrNull { it.parameterCount == 0 }
        ?: methods.firstOrNull { it.parameterTypes.contentEquals(arrayOf(int, boolean)) }
        ?: methods.firstOrNull { it.parameterTypes.contentEquals(arrayOf(boolean)) }
        ?: methods.single { it.parameterTypes.contentEquals(arrayOf(boolean, int)) }
    private val defaults = Array<Any>(method.parameterCount) { if (method.parameterTypes[it] == boolean) false else 0 }

    fun invoke(manager: Any) {
        method.invoke(manager, *defaults)
    }
}"""
    new = """internal class LauncherCategoryStateReapply(owner: Class<*>) {
    private val boolean = Boolean::class.javaPrimitiveType!!
    private val int = Int::class.javaPrimitiveType!!
    private val methods = owner.declaredMethods.filter { it.name == "reapplyState" && it.returnType == Void.TYPE }
    // B8 fix (was .single{}): on some ROMs (e.g. PME110) the (boolean, int)
    // overload set differs and .single{} threw, killing the whole feature at
    // NativeApi construction time. Take the first match; null = unavailable.
    val method: java.lang.reflect.Method? = methods.firstOrNull { it.parameterCount == 0 }
        ?: methods.firstOrNull { it.parameterTypes.contentEquals(arrayOf(int, boolean)) }
        ?: methods.firstOrNull { it.parameterTypes.contentEquals(arrayOf(boolean)) }
        ?: methods.firstOrNull { it.parameterTypes.contentEquals(arrayOf(boolean, int)) }
    private val defaults: Array<Any>
        get() {
            val m = method ?: return emptyArray()
            return Array(m.parameterCount) { if (m.parameterTypes[it] == boolean) false else 0 }
        }

    fun invoke(manager: Any) {
        val m = method
        if (m == null) {
            HookLog.w("LauncherCategoryPage",
                "reapplyState not found on ${owner.name}; skipping state reapply (B8)")
            return
        }
        m.invoke(manager, *defaults)
    }
}"""
    assert old in text, "LauncherCategoryStateReapply body not found"
    return text.replace(old, new)


def fix_hooker_b1(text: str) -> str:
    # B1 fix: rescue/finish/abort goToState+reapply must run inside the drawer
    # mode scope, like the 4-arg goToState hook does; otherwise the native
    # mode hooks report standard mode and the panel is laid out with the
    # wrong (vertical drawer) geometry -> the return-from-app ghosting.
    # --- finish() ---
    old_finish = """                api.goToState.invoke(manager, if (showCategories) allApps else normal, false)
                api.reapply.invoke(manager)"""
    new_finish = """                // B1: run inside the drawer scope so mode hooks report drawer
                // mode while the state is restored (same as the goToState hook).
                api.panelModeScope.withDrawer {
                    api.goToState.invoke(manager, if (showCategories) allApps else normal, false)
                }
                api.panelModeScope.withDrawer { api.reapply.invoke(manager) }"""
    assert old_finish in text, "finish() goToState block not found"
    text = text.replace(old_finish, new_finish, 1)

    # --- onNativeStateComplete() rescue branch ---
    old_rescue = """                changingState = true
                try {
                    api.goToState.invoke(manager, allApps, false)
                    api.reapply.invoke(manager)
                    panel?.prepareIconReturn()
                } finally { changingState = false }"""
    new_rescue = """                changingState = true
                try {
                    // B1: rescue must run inside the drawer scope, otherwise the
                    // panel is laid out with standard-mode geometry (ghosting).
                    api.panelModeScope.withDrawer {
                        api.goToState.invoke(manager, allApps, false)
                        api.reapply.invoke(manager)
                        panel?.prepareIconReturn()
                    }
                } finally { changingState = false }"""
    assert old_rescue in text, "onNativeStateComplete rescue block not found"
    text = text.replace(old_rescue, new_rescue, 1)

    # --- abort() ---
    old_abort = """                    val restoreDesktop = active == Direction.Enter || closeLibrary
                    api.goToState.invoke(manager, if (restoreDesktop) normal else allApps, false)
                    if (restoreDesktop) panel?.deactivate()
                    else ModernReflect.callMethod(apps, "switchToTab", 1)
                    api.reapply.invoke(manager)"""
    new_abort = """                    val restoreDesktop = active == Direction.Enter || closeLibrary
                    // B1: same drawer-scope wrapping as finish()/rescue.
                    api.panelModeScope.withDrawer {
                        api.goToState.invoke(manager, if (restoreDesktop) normal else allApps, false)
                    }
                    if (restoreDesktop) panel?.deactivate()
                    else ModernReflect.callMethod(apps, "switchToTab", 1)
                    api.panelModeScope.withDrawer { api.reapply.invoke(manager) }"""
    assert old_abort in text, "abort() goToState block not found"
    text = text.replace(old_abort, new_abort, 1)
    return text


def main() -> None:
    for src_rel, dst_rel in COPIES:
        src = SRC_ROOT / src_rel
        dst = OUT_ROOT / dst_rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        text = src.read_text(encoding="utf-8")
        text = rename(text)
        if dst_rel.endswith("LauncherDexResolver.kt"):
            text = fix_dex_resolver(text)
        elif dst_rel.endswith("ApkDexSession.kt"):
            text = fix_apk_dex_session(text)
        elif dst_rel.endswith("ModernReflect.kt"):
            text = fix_modern_reflect(text)
        elif dst_rel.endswith("LauncherCategoryStateReapply.kt"):
            text = fix_state_reapply(text)
        elif dst_rel.endswith("LauncherCategoryPageHooker.kt"):
            text = fix_hooker_b1(text)
        dst.write_text(text, encoding="utf-8")
        print(f"copied {src_rel} -> {dst_rel}")

    test_root = DST / "app/src/test/java/dev/roy/applibrary"
    for src_rel, dst_rel in TESTS:
        src = UP / "app/src/test/java/com/mi/onextbox" / src_rel
        dst = test_root / dst_rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        dst.write_text(rename(src.read_text(encoding="utf-8")), encoding="utf-8")
        print(f"copied test {src_rel}")

    # Sanity: no stale upstream references remain in the copied tree.
    bad = []
    for p in OUT_ROOT.rglob("*"):
        if p.is_file():
            t = p.read_text(encoding="utf-8", errors="ignore")
            for token in ("com.mi.onextbox", "onextbox", "ONextBox",
                          "HookConfigSnapshot", "RuntimeDiagnostics",
                          "ModernHookBridge", "ModernMethodHook"):
                if token in t:
                    bad.append(f"{p.relative_to(DST)}: {token}")
    print("stale references:" if bad else "no stale upstream references")
    for b in bad:
        print("  " + b)


if __name__ == "__main__":
    main()
