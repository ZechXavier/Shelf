# ONEXTBox 仿 iOS 资源库 — 独立 LSPosed 模块抽取审计

- **审计对象**：`MiToverG422/ONextBox`，commit `0e7eaaa`（`fix:correct ColorOS 17 card corners and add a smoothing toggle`），GPL-3.0
- **本地上游**：`~/workspace/ios-applibrary-module/upstream`
- **功能**：`仿 IOS 资源库（实验性）`，开关 `LauncherFeature.RightmostCategories`，key `launcher_rightmost_categories`
  （`app/src/main/res/values-zh-rCN/strings.xml:798-799`：“在桌面最后一页继续左滑进入资源库，支持标准模式和抽屉模式，此功能目前尚未完善”）
- **审计方式**：只读。未改任何上游文件。行号均为该 commit 下的实际行号。
- **目标机**：OPPO Find X9s Pro（PME110），ColorOS 17。注意：上游 README 称当前主要实机测试设备是 **OPPO Find X9 Ultra**，不是 PME110（见 §6）。
- **结论速览**：可抽。6 个 Category 核心文件 + 3 个 Dex/Mode 解析文件 + 若干基础文件可原样复制；
  热重载/适配门控/诊断等约 10 个文件可整体丢弃，另有 6 处用 ≤20 行 shim 替代；
  最大风险是 **NativeApi 构造期硬编码类名/方法名，任一不存在即整功能静默关闭**，且 PME110 的桌面 APK 未在上游实测过。

---

## 1. 入口与包名分发链

### 1.1 模块声明

| 位置 | 内容 |
|---|---|
| `app/src/main/resources/META-INF/xposed/java_init.list` | 入口类 `com.mi.onextbox.lsp.OosLspModuleEntry` |
| `app/src/main/resources/META-INF/xposed/module.prop` | `minApiVersion=102`，`targetApiVersion=102`，`staticScope=false`，`exceptionMode=protective`，`autoHotReload=true` |
| `app/src/main/resources/META-INF/xposed/scope.list` | 约 60 个包名；与本功能相关的只有 `com.android.launcher`。独立模块的 scope.list 应只留 `com.android.launcher` |
| `app/src/main/AndroidManifest.xml` | `application android:name=".ONextBoxApplication"`；`MainActivity` 带 `de.robv.android.xposed.category.MODULE_SETTINGS` intent-filter；另有大量与本功能无关的 provider/receiver/service（推送、钱包、OTA、eSIM、诊断等），独立模块全部不要 |

### 1.2 分发链（`OosLspModuleEntry.kt`，615 行，`class OosLspModuleEntry : XposedModule()`）

```
XposedModule.onModuleLoaded(param)                                  # L49
  └─ attachRuntime()                                                # L63
       ├─ ModernHookRuntime.attach(this)
       ├─ SafeModeRuntime.initialize(processName, systemServer)
       └─ getRemotePreferences("lsp_features")                      # L68，libxposed API 102
            └─ HookConfigSnapshot.attach(prefs) + 监听
               __onextbox_api102_snapshot_ready                     # 变化时 replayWhenPreferencesReady
XposedModule.onPackageReady(param)                                  # L159（注意：不是 onPackageLoaded）
  ├─ packageName == "android" 时直接 return（SystemUI 后续加载 framework 包的回调要排除）
  └─ HotReloadDispatchMailbox.submit(ReloadTarget(packageName, classLoader, sourceDir))
       └─ dispatchLifecycle(target)                                 # L182
            ├─ HookConfigSnapshot.isAvailable == false → deferLifecycle()，等配置就绪再重放
            ├─ dispatchedPackages 按 "包名@ClassLoader identity" 去重
            └─ dispatchPackage(target)                              # L207
                 └─ ApkDexSession.withSession(sourceDir) { dispatchPackageHooks(target) }  # DexKit 会话
                      └─ dispatchPackageHooks(target)               # L219
                           ├─ 守卫：processName.substringBefore(':') == "com.android.launcher"
                           │   且 packageName != "com.android.launcher" 时 return
                           │   （拒绝其他包共享 launcher 进程时的误分发）
                           ├─ SystemAdaptationDetector.initialize(packageName, classLoader)
                           ├─ AdaptationHookGate.bind() / isActive(profile)，不通过则 return
                           ├─ AdaptationRuntimePolicy.allowsPackage(profile, packageName)
                           ├─ profile == ColorOs16 时走 ColorOs16 专属分支并 return
                           │   （该分支只调 ColorOs16SettingsLauncherHooks，不含 Category）
                           └─ when (packageName) {
                                PACKAGE_LAUNCHER ("com.android.launcher") -> {   # L332-346
                                  runCatching { LauncherDexResolver.bind(classLoader, target.sourceDir) }
                                    .onFailure { HookLog.w(TAG, "Launcher APK metadata unavailable", it) }
                                  LauncherHooker.hook(classLoader)               # 搜索框/设置入口等，与 Category 无关
                                  LauncherFeaturesHooker.hook(classLoader, target.sourceDir)
                                  LauncherGestureHooker.hook(classLoader)
                                  LauncherHomePredictionHooker.hook(classLoader)
                                  …（角标、文件夹、最近任务等其他桌面 hook）
                                }
                              }
```

### 1.3 RightmostCategories 的唯一注册点

`LauncherFeaturesHooker.kt:31`（`fun hook(classLoader, apkPath)`，`LauncherFeaturesHooker` 另在 L52 有 `hookColorOs16`，其中**没有** Category 调用）：

```kotlin
if (enabled(LauncherFeature.RightmostCategories)) LauncherCategoryPageHooker.hook(classLoader)
```

其中 `enabled()`（`LauncherFeaturesHooker.kt:347`）即 `LspConfig.isLauncherFeatureEnabledXposed(feature)`。
**独立模块不要调用 `LauncherFeaturesHooker.hook()`**——它会无条件装上网格、文件夹、Dock、模糊、最近任务等十余组 hook；独立入口应只做：

```kotlin
// 伪代码：独立模块的 PACKAGE_LAUNCHER 分支
LauncherDexResolver.bind(loader, sourceDir)   // runCatching 包裹
if (config.isRightmostCategoriesEnabled()) LauncherCategoryPageHooker.hook(loader)
```

`LauncherHooker.hook()`（671 行，搜索栏模式/设置入口/小组件标签等）与 Category 功能无共享状态，**不需要**。Category 的全部 hook 由 `LauncherCategoryPageHooker.hook(loader)` 自行安装（见 §2.1）。

### 1.4 目标进程包名

- 唯一目标：**`com.android.launcher`**（`OosLspModuleEntry.PACKAGE_LAUNCHER`，L605）。ColorOS 17 的桌面就是这个包名；
  `com.oplus.launcher` / `com.oneplus.launcher` 只出现在 `AndroidManifest.xml` 的 `<queries>` 里，不是 hook 目标。
- scope.list 与分发守卫双重限定：即使 LSPosed 勾选了其他作用域，`dispatchPackageHooks` 也会挡掉。

---

## 2. 每个 Category 文件依赖的外部符号清单

### 2.1 `LauncherCategoryPageHooker.kt`（1387 行）——逐项

**Android / AndroidX import**：`android.animation.*`（Animator/ValueAnimator）、`android.app.Activity`、`android.appwidget.AppWidgetHostView`、`android.content.Context`、`android.content.res.Configuration`、`android.graphics.*`（Canvas/Color/LinearGradient/Rect/Shader）、`android.view.*`（MotionEvent/VelocityTracker/View/ViewConfiguration/ViewGroup）、`androidx.core.view.ViewCompat`、`androidx.core.view.WindowInsetsCompat`、JDK `java.lang.reflect.*`、`java.util.*`、`java.util.concurrent.*`、`kotlin.math.abs`。

**上游内部符号**：

| 符号 | 用途 / 出现位置 |
|---|---|
| `LspConfig.LauncherFeature` + `LspConfig.isLauncherFeatureEnabledXposed(RightmostCategories)` | hook() 内 3 次开关检查（L67、L74、L84）：标准模式预绑定、dispatchTouchEvent 入口 |
| `ModernHookRegistry.installFast(key, method, hooker)` | 全部 hook 安装。key 格式 `"$TAG:${method.toGenericString()}"`，TAG=`"LauncherCategoryPage"`（L59-60） |
| `HotReloadLifecycle.register("launcher:category-page", canReload, detach)` | L48：canReload 要求 `pendingPaletteJobs==0` 且全部 session 可重载；detach 释放全部 session |
| `ModernHookRuntime.requireModule().deoptimize(method)` | 3 处（见 §2.1.1） |
| `ModernReflect.*` | 全部反射：findClass/findClassIfExists/getObjectField/setObjectField/getIntField/callMethod/callStaticMethod/newInstance/findMethodExact（见 §3） |
| `HookLog.d/w/i` | 约 30 处诊断日志，TAG 均为 `"LauncherCategoryPage"` |
| `LauncherDexResolver.type(loader, "category-home-return")` | L221-226：`com.android.quickstep.r3` 类不存在时的 DexKit 兜底（按字符串 `"resetFullscreenProgress, state ="` 定位返回目标方法） |
| `LauncherDynamicTargets.assets/updateAssets/executor` | `NativeApi.prepareStandardCategories()`：标准模式下加载分类数据与调色板线程池 |
| `LauncherModeApi(loader)` | `NativeApi.mode`：标准/抽屉/简易模式判定 |
| `LauncherCategoryModeScope` / `LauncherCategoryStateReapply` / `LauncherCategoryPageRules` / `LauncherCategoryPanel` / `LauncherCategoryTopBlur`（经 Panel 间接） | 见 §2.2-2.6 |

**hook() 安装的方法（约 40 处，均经 `install()` → `installFast`）**：`OplusBaseLoaderResults.shouldBindAllAppsForTaskbar`、`OplusStandardLoaderResults.preBindAllApps`、`Launcher.dispatchTouchEvent`、`Launcher.onBackPressed`、`Launcher.onPause/onDestroy/onConfigurationChanged`、`StateManager.onStateTransitionStart/End/getStateHandlers/goToState(4参)/getRestState/createAnimationToNewWorkspace*/goToStateAnimated/goToToggleStateWithSpringStart`、quickstep r3 的 HOME 返回目标方法、`StateManagerInjector.injectReapplyState`、`OplusDrawerCanBeBlockedUtilsKt.isDrawerOpenGestureAtCollapsedProgress`、三类 TouchController 的 `canInterceptTouch$2` / `onControllerInterceptTouchEvent`、`OplusLauncherAllAppsContainerView.resetToMainPageWhenSupportCategory`、多处 `getAppsList/getTargetPredictedApps/isNeedRefillPredictionsApps`、`OplusCategoryItemTouchHelperCallback.onSelectedChanged/onViewReleased`、`BaseAllAppsAdapter.swapPosition`、`AppCategoryType.saveItemsOrder`、`OplusAlphabeticalAppsList.notifyCategoryPageUpdate`、`AllAppsStore.notifyUpdate`、`OplusAllAppsStore.addOrUpdateApps/setApps(4参)`、`LauncherAllAppsGridAdapter.getItemCount`、两类 HeaderAdapter 的 `getEmptyHeaderHeight`、`TaskbarUtils.getScreenWidth`、`LauncherModeApi` 的 drawer/standard、`LauncherAppsSearchContainerLayout` 的 `setupColorFilter/resetColorFilter/inflateSearchViewAnimate*/onLayout/resetSearchBoxToOriginalWidthInNonColorMode/onSearchBarClick`、`OplusAllAppsTransitionController.uninterested/setState/setStateWithAnimation`、`onStartingActivity`、`CategoryFolder.closeQuitAllApp/closeComplete`、`Launcher.onNewIntent/closeOpenFolder`（仅 deoptimize，不 install）、`Launcher.isBackToAllApps`、`COUISearchBar.onLayout`、`Launcher.getFirstMatchForAppClose`、`SearchListUtils.getSearchListTargetTranslateY`、`TranslateInsetsAnimationCallback.onPrepare/onStart/onProgress/onEnd/updateTranslateY/startSearchViewAndRecyclerViewAnim`、`AdapterHolder.applyPadding`、`OplusColorFilterPagedView.updateLayoutForPage/updateListLayoutParam/updateTitleLayoutParam/updateSwitchPageAnimParam`、`OplusAllAppsRecyclerView.shouldInterceptBeyondTopAndBottom/getTopFadeHeightLimit/getBottomFadeLimit/draw`、`OplusAllAppsState.getWorkspaceScrimColor`、`BaseAllAppsContainerView.drawOnScrim`、`OplusCategoryPagedView.onInterceptTouchEvent/onTouchEvent`。

**hook() 的整体兜底**（L575-579）：整个 `hook()` 包在 `runCatching { …; HookLog.i(TAG, "Rightmost category page hooks installed") }.onFailure { ModernHookRegistry.unhookPrefix("$TAG:"); HookLog.w(TAG, "Rightmost category page hooks unavailable", it) }`。即：**安装期任何一步抛异常 → 已装的全部卸掉，功能整体关闭**，桌面不受影响。

#### 2.1.1 `deoptimize` 的 3 处（libxposed `XposedModule.deoptimize(Method): Boolean`）

| 位置 | 方法 | 目的 |
|---|---|---|
| L399 | 搜索容器的 `resetColorFilter` / `resetSearchBoxToOriginalWidthInNonColorMode` | 原生宽度查询可能被 AOT 内联；反优化后 hook 才能拦截到调用方，保住独立搜索行宽度 |
| L442-445 | `Launcher.onNewIntent` / `Launcher.closeOpenFolder`（`Launcher` 与 `com.android.launcher3.Launcher` 两个类） | Home 回调可能内联文件夹关闭；反优化后保留独立返回态检查 |
| L460 | `Launcher.getFirstMatchForAppClose` | 应用关闭动画找原始图标时，须经过 hook 才能拿到 panel 内的图标几何 |

失败时只记 `HookLog.w("…deoptimization unavailable")`，不阻断安装——但对应功能会静默退化（见 §7 H1）。

#### 2.1.2 `NativeApi`（L583 起，构造期解析，**无逐项 try/catch**）

构造即解析（任一抛异常 → 整个 `hook()` 失败 → 功能关闭）：`com.android.launcher.Launcher`、`com.android.launcher3.statemanager.StateManager/BaseState`、`com.android.launcher3.LauncherState`、`com.android.launcher3.states.StateAnimationConfig`、`LauncherModeApi(loader)`、`com.android.launcher3.AbstractFloatingView`、`com.android.launcher3.views.ActivityContext`、`com.android.launcher3.anim.AnimatorPlaybackController`，以及方法 `StateManager.createAnimationToNewWorkspace(BaseState, StateAnimationConfig)`、`goToState(BaseState, boolean)`、`getState()`、`AnimatorPlaybackController.setPlayFraction(float)/dispatchOnStart/dispatchOnCancel/dispatchEnd`、`AbstractFloatingView.getTopOpenView(ActivityContext)`、`LauncherCategoryStateReapply(StateManager)`。
可选（runCatching）：`AnimStateQueryUtil.isAppClosing(Launcher)`（不存在则 `appClosing=null`）、`OplusRecentsViewImpl.isGustureActive`（注意原生方法名拼写就是 `isGustureActive`，不是 `isGestureActive`）。

#### 2.1.3 `Session`（每 Activity 一个，`sessions: ConcurrentHashMap<Activity, Session>`）

构造即反射调用 `activity.getStateManager/getWorkspace/getAppsView/getAllAppsController/getHotseat`，`workspace.getPageIndicator`、`workspace.getMDefaultInterpolator`；字段 `mFlingThresholdVelocity`（取不到则退回 `scaledMinimumFlingVelocity`）。状态字段见 §7。

### 2.2 `LauncherCategoryPanel.kt`（613 行）

import：`android.app.Activity`、`android.graphics.Rect`、`android.os.Build`、`android.view.*`、`android.widget.RelativeLayout/FrameLayout`、`androidx.core.view.ViewCompat/WindowInsetsCompat`、`org.json.JSONArray`、`com.mi.onextbox.lsp.compat.ModernReflect`。
外部符号：`ModernReflect`（全部字段/方法读写）、`HookLog.w/d`（TAG `"LauncherCategoryPage"`）、`LauncherCategoryPageRules`（`searchRowWidth/layout/contentPadding/listImeInset/colorLayout/topFade/categoryOrder/sameAppSnapshot`）、`LauncherCategoryModeScope`（构造参数传入）、`LauncherCategoryTopBlur`（`prepare()` 中实例化并加到 `apps_view_translate` 内）。
**不依赖 LspConfig / HookRegistry / HotReload / DexKit。**
触碰的原生字段/方法（均为字符串名 + 反射）：`mAppsView`、`mAllAppsController`、`mTranslateAppsView`、`mScrimView`、`mInsets`、`mFolderIcon`、`sOPlusFolderExtV2`、`mFolderAninatorManager`（原生拼写含 `Aninator`）、`mAllAnimIconBubbleTextView`、`mBackgroundAnimationManager`、`mBlur`、`mStateHandlers`、`mListeners`、`mTopFadeShader`、`mCustomTopFadeHeight`、`mCustomBottomFadeHeight`、`mTopFadeHeight`、`mBottomFadeHeight`、`mNeedRefreshFadeHeight`（经 `NativeApi.preparePanelFade`）、`viewType`、`enumType`、`categoryFolderOrder`、`isNeedAnimation`、`serachContainerCenterHeight`（原生拼写 `serach`，L477）。
资源名（`getIdentifier(name, "id"/"layout"/"dimen", "com.android.launcher")`）：layout `all_apps`、id `b_level_apps_view_translate` / `apps_view_translate` / `all_apps_content` / `search_container_all_apps` / `all_apps_search`、dimen `category_folder_padding_start` / `all_apps_category_search_container_margin_bottom_search`。
**自有持久化**：`activity.getSharedPreferences("onextbox_category_page", MODE_PRIVATE)`，key `folder_order`（JSONArray 字符串，存分类文件夹自定义顺序）。注意这是**在桌面进程内**以桌面应用身份读写的文件，不在模块应用的数据目录；卸载模块不清除它，清除桌面数据会丢顺序。

### 2.3 `LauncherCategoryTopBlur.kt`（65 行）

import：`android.content.Context`、`android.graphics.*`（BlendMode/Canvas/Color/LinearGradient/RenderEffect/Shader）、`android.os.Build`、`android.view.View`、`ModernReflect`。
唯一外部硬编码：`com.oplus.view.OplusViewBackgroundRenderEffect` + 静态方法 `setBackgroundRenderEffect(RenderEffect, View)`。`Build.VERSION.SDK_INT < S` 直接 return；`setBackgroundRenderEffect` 失败时 `disabled=true` 并记 `HookLog.w`，之后不再尝试——**自带降级**。

### 2.4 `LauncherCategoryModeScope.kt`（17 行）

零依赖。纯 `ThreadLocal<Boolean>` 抽屉上下文：`active`、`withDrawer(block)`（try/finally 恢复）。

### 2.5 `LauncherCategoryStateReapply.kt`（16 行）

零依赖（仅 JDK 反射）。在宿主类上按名找 `reapplyState`，按优先级取：0 参 → `(int, boolean)` → `(boolean)` → 否则 `methods.single { (boolean, int) }`。**注意最后一个分支是 `single`：若目标 ROM 有多个 `(boolean, int)` 签名会直接抛异常**（见 §6）。

### 2.6 `LauncherCategoryPageRules.kt`（126 行）

零依赖（仅 `kotlin.math.abs/roundToInt`）。纯函数：`showCategories/handOffDesktopTouch/canClaimSwipe/retainAppReturn/retainExpandedFolder/isPanelTouch/categoryOrder/shouldBindApps/layout/searchRowWidth/contentPadding/colorLayout/topFade/listImeInset/isAtEntryEdge/supportsMode/isRightmostPage/entryPage/continuedDelta/sameAppSnapshot/forwardDistance/canStart/progress/shouldComplete/offsets/settleDuration`。**判定语义见 §7.2**。

### 2.7 支撑文件（Category 间接依赖）

| 文件 | 行 | 依赖 |
|---|---|---|
| `LauncherDexResolver.kt` | 101 | DexKit（`DexKitBridge`）、`ApkDexSession`、`DexDescriptorStore.fingerprint`、`HookConfigSnapshot.int("developer_dex_cache_generation")`、`com.mi.onextbox.BuildConfig.APP_BUILD_TIMESTAMP`、`HostClassLookup`、`HookLog`。缓存文件 `<桌面 dataDir>/code_cache/onextbox-launcher-targets.json`，schema=2，按 APK 指纹 + generation + 模块构建时间 + 适配版本校验。API：`bind(loader, path)`、`scan(loader, action)`、`type/method/field(loader, key, query)` |
| `LauncherDynamicTargets.kt` | 84 | `ModernReflect`、`LauncherDexResolver`。`largeDisplay/focusPage/autoFocusGates/workFlag/assets/updateAssets/executor`；硬编码兜底见 §6 |
| `LauncherModeApi.kt` | 40 | `ModernReflect`、`LauncherDexResolver`、`HostClassLookup`。优先用 `com.android.launcher.mode.LauncherModeManager`；无则 DexKit 按字符串 `"change but idp is null"` 定位；谓词 `isInSimpleMode/isStandardMode/isInDrawerMode`，枚举 `com.android.launcher.mode.LauncherMode` 的 `Simple/Standard/Drawer` |
| `HostClassLookup.java` | ~20 | 仅 JDK。`Class.forName(name, initialize, loader)` 三个重载。`ModernReflect.findClass` 的唯一底层 |
| `ApkDexSession.kt` | ~60 | DexKit（`DexKitBridge.create(path)`、`System.loadLibrary("dexkit")`）、`DexDescriptorStore`、`RuntimeDiagnostics.event`（可删）。`withSession(apkPath, threadCount, action)`：ThreadLocal 会话，结束时 `bridge.close()` |
| `DexDescriptorStore.kt` | 124 | **纯 JDK**（`java.io/java.nio/java.security.MessageDigest/java.util.zip.ZipFile` + 反射）。无上游内部依赖，可干净复制 |

### 2.8 入口/配置链文件（Category 不直接依赖，但独立模块需要其功能）

| 文件 | 行 | 与 Category 的关系 |
|---|---|---|
| `LspConfig.kt` | 4627 | `LauncherFeature` 枚举（L633：`RightmostCategories("launcher_rightmost_categories")`，另有 `propertyKey="oost.$key"`、`persistPropertyKey="persist.sys.oost.$key"`、`settingsKey="oost_$key"`）；`isLauncherFeatureEnabledXposed`（L670）→ `readXposedBoolean`（L4525）→ `LspXposedReads.boolean` |
| `LspXposedReads.kt` | ~40 | 回退链：`HookConfigSnapshot.boolean` → `persist.sys.oost…` 系统属性 → `oost…` 系统属性 → `Settings.Global oost_…` → `ModernRemotePreferences("lsp_features").getBoolean` |
| `LspPreferenceStore.kt` | 176 | 应用侧 `PREFS_NAME="lsp_features"`；`readSystemPropertyToggle/readSettingsGlobalToggle`（500ms 缓存）；`setSyncedBooleanPreference`（见 §4） |
| `ModernXposedPreferenceSync.kt` | 312 | 应用侧同步：`syncNow(context)`（`LspConfig.syncReadableState` L3744 调用）；用 libxposed service 的 `getRemotePreferences(GROUP)` 把本地 prefs 推送成带 `__onextbox_api102_snapshot_ready=true` + `__onextbox_api102_snapshot_revision` 自增版本号的快照 |
| `compat/HookConfigSnapshot.kt` | 128 | 快照：`MODERN_PREFERENCES_READY_KEY` 为 true 前 `values=null`（不可用）；`boolean/int/float/long/string/stringSet` 均先过 `AdaptationRuntimePolicy.allowsFeatureValue` |
| `compat/ModernRemotePreferences.kt` | 21 | `ModernHookRuntime.remotePreferences(group)` 的只读门面（getBoolean/getInt/getFloat/getString/getStringSet） |
| `SystemAdaptationDetector.kt` + `SystemAdaptationDetection.kt`（45）+ `SystemAdaptationVersion.kt` | ~80 | 版本探测：`Build.DISPLAY` + 系统属性 → `ColorOs17/ColorOs16`；`current()` 默认 `ColorOs17`；`initialize()` 再用 `LauncherSearchTargets.forVersion(candidate).isAvailable(loader)` 做 API 探针 |
| `compat/AdaptationRuntimePolicy.kt` | 39 | 门控：C17 全放行；C16 只放行 `ColorOs16Capabilities` 白名单内的包/key |
| `compat/ColorOs16Capabilities.kt` | 547 | C16 白名单。**`launcher_rightmost_categories` 不在其中**（grep 无结果）——与 `hookColorOs16` 不含 Category、以及 `docs/COLOROS16_ADAPTATION.md:216`“目标未核准，关闭 | 仿 IOS 资源库 | DesktopPages | com.android.launcher”一致 |

---

## 3. 复制 vs shim（逐项）

约定：**复制** = 原样带走（同包名 `com.mi.onextbox.lsp` 可直接编译；建议保持包名，因为各文件间大量 `internal` 交叉引用，改包名会增加工作量）；
**shim** = ≤20 行的替代实现，只提供 Category 代码实际调用的 API；
**丢弃** = 独立模块不需要的功能。

### 3.1 复制（13 个文件；另有 2 个单测文件可直接带走，见 §5.3）

| 文件 | 行 | 复制说明 |
|---|---|---|
| `LauncherCategoryPageHooker.kt` | 1387 | 核心。不改逻辑；只把 LspConfig/Modern*/HotReload/HookLog 的 import 指向 shim 或同名替代 |
| `LauncherCategoryPanel.kt` | 613 | 核心。**注意**：`folder_order` 偏好文件在桌面数据目录，包名改动不影响它 |
| `LauncherCategoryTopBlur.kt` | 65 | 核心（65 行，无需拆） |
| `LauncherCategoryModeScope.kt` | 17 | 核心 |
| `LauncherCategoryStateReapply.kt` | 16 | 核心 |
| `LauncherCategoryPageRules.kt` | 126 | 核心 |
| `LauncherDexResolver.kt` | 101 | 复制，但需把 `HookConfigSnapshot.int("developer_dex_cache_generation")` 换成常量（或删掉该缓存键），把 `BuildConfig.APP_BUILD_TIMESTAMP` 换成本模块的版本号/构建时间常量 |
| `LauncherDynamicTargets.kt` | 84 | 复制 |
| `LauncherModeApi.kt` | 40 | 复制 |
| `ModernReflect.kt`（`compat/`） | 266 | **必须复制，不可 shim**。Category 依赖它的全部能力：`findClass`/`findClassIfExists`、`get/setObjectField`、`get/setIntField`、`getStaticIntField`、`callMethod`/`callStaticMethod`（**最佳匹配重载评分 + 缓存**——4 参 `setApps`、`goToState` 多重载都靠它）、`newInstance`、`findAndHookMethod`（返回不透明 handle）、`findMethodExact`/`findDeclaredMethodExact`。20 行写不出等价物；简化它等于引入新的重载解析 bug |
| `HostClassLookup.java`（`compat/`） | ~20 | 复制（ModernReflect 的唯一底层） |
| `ApkDexSession.kt` | ~60 | 复制（DexKit 会话管理）；内部的 `RuntimeDiagnostics.event` 调用删掉即可 |
| `DexDescriptorStore.kt` | 124 | 复制（纯 JDK，无内部依赖） |

### 3.2 shim（6 个，每处 ≤20 行）

| shim | 替代的原文件 | 必须提供的 API（Category 代码实际调用的） |
|---|---|---|
| **HookLog** | `HookLog.kt`（50） | `d(tag, msg)` / `i(tag, msg)` / `w(tag, msg, throwable?)` / `e(tag, msg, throwable?)`；TAG 固定 `"ONextBox-LSP"`。shim：直接 `Log.d/i/w/e` + `module.log(...)`（如需）。原实现里 `d` 受 `developer_debug_logging` + `DiagnosticRules.temporaryLogging` 门控、`i` 受 `RuntimeDiagnostics.allowInformationalLog` 门控、`w/e` 会调 `HostDexMetadata.noteResolutionWarning()` + `RuntimeDiagnostics.event`——**全部丢弃**，诊断分级不再需要 |
| **HotReloadLifecycle** | `HotReloadLifecycle.kt`（319） | `register(key, canReload, detach)` → 空实现（不注册）；`withInfrastructureHook` / `withHook` → 直接执行传入的 block；`isRetiring` → 恒 `false`；`resumeAfterRejection` 等全部不要。**后果**：失去热重载；改开关/改代码后需重启桌面进程（或重启作用域）才能生效。`LauncherCategoryPageHooker` 的 `canReload` 回调（pendingPaletteJobs==0 且 sessions 可重载）随之失效——接受即可 |
| **ModernHookRegistry** | `ModernHookRegistry.kt`（42） | `installFast(key, executable, hooker)` → 直接 `requireModule().hook(executable).setId(key).setExceptionMode(PROTECTIVE).intercept(hooker)`，并把返回的 handle 存进一个 `ConcurrentHashMap<String, handle>`；`unhookPrefix(prefix)` → 遍历该 map 对匹配前缀的 handle 调 `unhook()`（供 hook() 失败回滚用）；`installCompat` 不需要（Category 只用 `installFast`）。原实现的“同 key 去重”语义：独立模块的 hook() 只跑一次，去重不是必需的 |
| **ModernHookRuntime** | `ModernHookRuntime.kt`（42） | `attach(module)` / `requireModule()`（未 attach 时抛错）/ `log(priority, tag, msg, throwable?)`（→ `module.log` 或 `android.util.Log`）/ `remotePreferences(group)` 的持有（见 §4）。这是所有 hook 的根依赖，必须最先接好 |
| **LspConfig（精简版）** | `LspConfig.kt`（4627） | 只需要：`enum LauncherFeature { RightmostCategories("launcher_rightmost_categories") }` + `isLauncherFeatureEnabledXposed(feature): Boolean`（见 §4）。4627 行里的其他 200+ 个功能开关、系统属性镜像、Settings.Global 镜像全部不要 |
| **RuntimeDiagnostics** | `diagnostics/RuntimeDiagnostics.kt` 等 | `measure(block)` → 直接执行 block 并返回结果；`event(...)` / `target(...)` / `config(...)` → 空实现。Category 代码里只有 `ApkDexSession`、`HookLog`、`ModernHookBridge` 零星调用，全部可空实现 |

### 3.3 丢弃（独立模块不需要）

| 文件 | 行 | 丢弃理由 |
|---|---|---|
| `ModernHookBridge.kt`（130）+ `ModernHotReloadSession.kt`（134） | 264 | 它们是 HotReload 的安装层；shim 后的 `installFast` 直接调 libxposed API，不再经过它们。`HookFailureLimiter`（31）与 `SafeModeRuntime`（91）随之丢弃 |
| `HookConfigSnapshot.kt`（128）+ `LspXposedReads.kt` + `ModernRemotePreferences.kt`（21）+ `ModernXposedPreferenceSync.kt`（312） | ~500 | 被 §4 的单源 RemotePreferences 方案替代。**注意**：`ModernXposedPreferenceSync` 的 READY/revision 握手机制是上游为解决“文件观察竞态”专门加的；替代方案必须保留等价的握手（见 §4），不能直接删了事 |
| `SystemAdaptationDetector.kt` / `SystemAdaptationDetection.kt` / `SystemAdaptationVersion.kt` / `AdaptationRuntimePolicy.kt`（39）/ `AdaptationHookGate.kt` / `ColorOs16Capabilities.kt`（547） | ~700 | ColorOS 16 的全部适配门控与白名单。独立模块只支持 ColorOS 17，见 §6 的替代门控方案 |
| `LspPreferenceStore.kt`（176） | 176 | 应用侧的系统属性/Settings.Global 读取 + 500ms 缓存；独立模块的设置页直接读写 RemotePreferences，不需要这套回退 |
| `OosLspModuleEntry.kt` 的其余部分、全部其他 `*Hooker.kt`、`LauncherHooker.kt`（671）、`LauncherFeaturesHooker.kt`、全部 `ui/`、`docs/` 的其他适配文档 | — | 与 Category 无关 |

**计数**：复制 **13 个**文件（+2 个单测，见 §5.3）；shim **6 个**；丢弃约 **10 个**文件（约 1700 行）。

---

## 4. 配置开关的最小替代方案（推荐）

### 4.1 推荐：单源 libxposed RemotePreferences

**唯一配置源**：libxposed API 102 的 RemotePreferences，group 名沿用 `"lsp_features"`，key 沿用 `launcher_rightmost_categories`（保持与上游设置页/旧快照的键名兼容，便于用户从 ONEXTBox 迁移时开关状态无缝继承）。

**理由**：
- 上游已经验证可行：入口 `OosLspModuleEntry.onModuleLoaded`（L68）调用 `XposedModule.getRemotePreferences("lsp_features")`；应用侧写自己的 `lsp_features` SharedPreferences 文件后由 `ModernXposedPreferenceSync.syncNow(context)` 推送快照。
- 这是 API 102 的官方跨进程机制，LSPosed 服务端负责把模块应用的 prefs 映射给目标进程，**不需要**模块应用常驻、不需要 root、不需要世界可读文件。

**被否决的替代**：
- 传统 `XSharedPreferences`（读 `/data/data/<模块包>/shared_prefs/*.xml`）：API 102 下已过时；ColorOS 17 的 SELinux 策略下桌面进程读不到模块应用的私有文件，且模块应用卸载/重装后文件权限会变。
- ContentProvider：要多写一个 provider + 每回调一次 IPC，且 Hooker 的 `dispatchTouchEvent` 入口在主线程高频读开关，IPC 延迟不可接受。
- 系统属性镜像（`persist.sys.oost.*`）：应用侧 `setprop` 需要 root 权限（模块应用没有）；且属性会跨卸载残留，开关状态与模块生命周期脱节。

### 4.2 具体做法（API 102）

1. **入口**（`XposedModule.onModuleLoaded`）：`val prefs = getRemotePreferences("lsp_features")`；取 `prefs.getBoolean("launcher_rightmost_categories", false)` 存入一个 `@Volatile var` 缓存；并注册 `prefs.registerOnSharedPreferenceChangeListener`，变化时刷新缓存（Hooker 的开关检查走缓存，不走 IPC）。
2. **设置页**（模块应用内，见 §5.1）：写自己的 `lsp_features` SharedPreferences（`MODE_PRIVATE`），`editor.commit()`（必须同步提交，不能用 `apply()`，否则推送时读不到），随后执行上游同款握手：`putBoolean("__onextbox_api102_snapshot_ready", true)` + `putLong("__onextbox_api102_snapshot_revision", revision + 1)`——**不要假设“只写 key 就够了”**。上游加这套 READY/revision 握手正是为了解决纯文件观察的竞态；独立模块保留等价握手（可把 key 前缀改成自己的，如 `__applib_snapshot_ready`），并在真机上验证：改开关后**不重启桌面**，观察 `logcat -s ONEXTBox-LSP`（或新 TAG）里 `Rightmost category page hooks installed` 是否在下一次桌面进程启动时正确反映新值；以及开关关闭后重启桌面，资源库入口是否消失。
3. **入口守卫**：`onPackageReady` 里 `packageName == "com.android.launcher"` 才走 Category 分支；开关关闭时不调用 `LauncherCategoryPageHooker.hook()`（与上游 `LauncherFeaturesHooker:31` 的行为一致：关闭 = 不装 hook，而不是装了再禁用）。
4. **默认值**：`false`（与上游一致：实验性功能默认关闭）。

### 2026-11-25 勘误：只写本地 SharedPreferences 不能同步到 API 102 的 RemotePreferences

> 本节 §4.1–§4.2 的原说法（“应用侧写自己的 `lsp_features` SharedPreferences 文件后由
> `ModernXposedPreferenceSync.syncNow(context)` 推送快照”“设置页写 prefs 时按 §4.2 的
> commit + 握手顺序执行”）在 v1.0.0/v1.0.1 的实现里被误读为“只写本地文件就够了”，
> 是错的，已在 PME110 真机上证伪：v1.0.0/v1.0.1 开关已开、作用域已勾、重启作用域后
> 仍完全不生效，设置页“桌面端状态”一直“尚未上报”。
>
> 真实机制：libxposed API 102 的 RemotePreferences 存在框架守护进程（LSPosed/Vector
> 的 lspd）的数据库（SQLite store）里，模块应用本地的 `shared_prefs/lsp_features.xml`
> 只是缓存；hook 侧 `XposedModule.getRemotePreferences` 读的是守护进程数据库。
> 应用侧必须经 `XposedService.getRemotePreferences("lsp_features")` 把值推送进守护进程
> （上游 `ModernXposedPreferenceSync.syncNow` / `setBooleanAndSync` 就是这么做的：
> `XposedServiceHelper.registerListener` 拿 service，`service.getRemotePreferences(GROUP)`
> 后 `commit()` 同步提交，带 READY + revision 戳）。只写本地文件时，守护进程数据库里
> 永远是默认值 false，hook 侧永远读到关；反过来 hook 侧写回的状态也在守护进程数据库里，
> 设置页只读本地文件所以也永远看不到——v1.0.0/v1.0.1 的两个症状是同一个根因。
>
> 修正（v1.0.2）：`SettingsActivity` 经 `XposedService` 推送开关（`pushToFramework()`，
> save / onResume / service 绑定回调三处触发），状态行优先读守护进程，并新增
> “框架侧开关”一行直接显示守护进程里的 KEY 值。`FeatureConfig.pushEntries` 与
> `HookStatus` 的映射已有单测覆盖。READ/revision 握手语义本身没错，错的是“写本地文件
> = 完成同步”这个实现假设。

---

## 5. 抽取后仍缺的拼图

### 5.1 UI 设置页（上游有，独立模块需重写）

上游的设置行在 `ui/screens/LauncherFeatureRows.kt:37`（`LauncherFeature.RightmostCategories` 一行，带开关 + 摘要）+ `DesktopFeaturesPage.kt` / `ColorOs16DesktopFeatures.kt`；字符串在 `app/src/main/res/values-zh-rCN/strings.xml:798-799` 与 `values/strings.xml:803-804`（英文：`iOS-style App Library (experimental)`）。
独立模块只需要一个**最小设置 Activity**：一个开关 + 一行说明文字，纯 Android View 即可（不要 Compose，不要 COUI）。Manifest 里注册该 Activity 并带 `de.robv.android.xposed.category.MODULE_SETTINGS` intent-filter，LSPosed 会在模块详情页显示入口。设置页写 prefs 时按 §4.2 的 commit + 握手顺序执行。

### 5.2 Gradle 依赖（来自 `gradle/libs.versions.toml` 与 `app/build.gradle.kts`）

| 依赖 | 版本 | 说明 |
|---|---|---|
| AGP | 9.1.0 | `com.android.library` 插件（独立模块是 library 形态的 Xposed 模块；上游是 application） |
| Kotlin | 2.4.10 | `jvmTarget = JVM_21`，JDK 21，Gradle wrapper 9.3.1 |
| `compileSdk` / `targetSdk` / `minSdk` | 37 / 36 / 35 | `minSdk 35` 即 Android 15（ColorOS 17 的基线）；`targetSdk 36` |
| `io.github.libxposed:api` | 102.0.0 | `compileOnly` + `testImplementation` |
| `io.github.libxposed:service` | 102.0.0 | `implementation`——仅 §4.2 的设置页同步路径用到；若设置页直接用 `getRemotePreferences` 写而不走 service，可降级为 `compileOnly`，但需真机验证 |
| `androidx.core:core-ktx` | 1.18.0 | Panel 用 `ViewCompat` / `WindowInsetsCompat` |
| `org.luckypray:dexkit` | 2.3.0 | 仅当保留 DexKit 兜底（quickstep r3、LauncherModeManager、DexResolver 缓存）时需要；若接受“这些类不存在即功能关闭”，可去掉 DexKit，但 `LauncherDexResolver`/`LauncherDynamicTargets`/`LauncherModeApi` 的 DexKit 分支要一并删掉 |
| JUnit | 4.13.2 | 仅测试 |
| abi | `arm64-v8a` only | 上游 `ndk.abiFilters` |

**不需要**：Compose BOM / Material3、8 个本地 COUI 模块（`:coui-ui`、`:coui-preference`、`:coui-blur`、`:coui-icons`、`:coui-navigation3-ui` 等）、libsu、hidden-api-bypass、kotlinx.serialization、navigation3、dynamicanimation（Hooker 用的是 framework `ValueAnimator`，不是该库）。上游 `app/build.gradle.kts` 里的 smali 任务（`c16StackedSignal`）、COUI/browser/twemoji 许可证资源、release 签名（`signing.properties`）、`verifyLocalCoui` 任务均不需要。

**META-INF**：独立模块需自备 `META-INF/xposed/java_init.list`（写自己的入口类名）、`module.prop`（`minApiVersion=102`、`targetApiVersion=102`、`staticScope=false`、`exceptionMode=protective`；`autoHotReload` 建议去掉，因为 shim 后已无热重载）、`scope.list`（只留 `com.android.launcher`）。

### 5.3 测试文件清单

| 文件 | 行 | 能否带走 |
|---|---|---|
| `app/src/test/java/com/mi/onextbox/lsp/LauncherCategoryPageRulesTest.kt` | 327 | **可直接带走**。约 35 个纯 JVM 测试：retain 判定、入口边、RTL、手势阈值、布局/insets。零 Android 依赖 |
| `app/src/test/java/com/mi/onextbox/lsp/LauncherCategoryModeScopeTest.kt` | 58 | **可直接带走**。纯 JVM |
| Hooker / Panel | — | 上游**无**单测（需要桌面运行时）。独立模块的真机验证见 §6、§7 |

---

## 6. 风险点：ColorOS 17 / PME110

### 6.1 写死的类名与方法名（必须存在于 ColorOS 17 桌面 APK，否则整功能关闭）

- **类**：`com.android.launcher.Launcher`、`com.android.launcher3.statemanager.StateManager`、`com.android.launcher3.statemanager.BaseState`、`com.android.launcher3.LauncherState`、`com.android.launcher3.states.StateAnimationConfig`、`com.android.launcher3.AbstractFloatingView`、`com.android.launcher3.views.ActivityContext`、`com.android.launcher3.anim.AnimatorPlaybackController`、`com.android.launcher3.util.OplusStandardLoaderResults`、`com.android.launcher3.util.OplusBaseLoaderResults`、`com.android.launcher3.app.OplusCategoryPagedView`、`com.android.launcher3.allapps.OplusLauncherAllAppsContainerView`、`com.android.launcher3.allapps.OplusAlphabeticalAppsList`、`com.android.launcher3.allapps.AllAppsStore`、`com.android.launcher3.allapps.OplusAllAppsStore`、`com.android.launcher3.folder.CategoryFolder`、`com.android.launcher3.model.data.AppCategoryType`、`com.android.launcher3.allapps.OplusAllAppsTransitionController`、`com.coui.appcompat.searchview.COUISearchBar`、`com.oplus.view.OplusViewBackgroundRenderEffect`。
- **字段**（约 30 个，均为字符串名反射）：`mAppsView`、`mAllAppsController`、`mAllAppsStore`、`mModelFlags`、`mInsets`、`mTranslateAppsView`、`mScrimView`、`mStateHandlers`、`mListeners`、`mTopFadeShader`、`mCustomTopFadeHeight`、`mFolderIcon`、`sOPlusFolderExtV2`、`mFolderAninatorManager`（原生拼写）、`mAllAnimIconBubbleTextView`、`mBackgroundAnimationManager`、`mBlur`、`mBackgroundRect`、`mFlingThresholdVelocity`、`mPageSnapAnimationDuration`。
- **方法**：`StateManager.createAnimationToNewWorkspace/goToState/getState`、`AnimatorPlaybackController.setPlayFraction/dispatchOnStart/dispatchOnCancel/dispatchEnd`、`StateManagerInjector.injectReapplyState`、`OplusLauncherAllAppsContainerView.resetToMainPageWhenSupportCategory`、`AppCategoryType.saveItemsOrder`、`OplusAllAppsStore.addOrUpdateApps/setApps(4参)` 等。

### 6.2 有兜底 / 可选的名称（不存在时功能降级，不整灭）

| 名称 | 兜底 |
|---|---|
| `com.android.quickstep.r3` | DexKit 按字符串 `"resetFullscreenProgress, state ="` 定位；找不到则 home 返回目标不重写（见 §7 H2） |
| 混淆名 `s2.l`（旧版资源）、`ej.a`（旧版执行器） | `LauncherDynamicTargets` 里的旧版硬编码兜底；C17 上应走 DexKit 主路径 |
| `LauncherModeManager` | DexKit 按字符串 `"change but idp is null"` 定位 |
| `AnimStateQueryUtil.isAppClosing` | runCatching → null（应用关闭态判定缺失） |
| `OplusRecentsViewImpl.isGustureActive` | `findClassIfExists` → null |

### 6.3 结构性风险

1. **H1 — 安装期 all-or-nothing**：`NativeApi` 构造期解析无逐项保护；`hook()` 任一步失败 → `unhookPrefix` 卸掉全部 → 功能整体关闭。桌面本身不受影响（hook 装不上而已），但用户看到的只是“开关开了没反应”，无任何可见报错。建议独立模块在设置页里加一个“自检”入口：读桌面进程日志或在 `hook()` 成功后写一个状态文件，让用户能区分“没装上”和“装上但行为异常”。
2. **H2 — `.single{}` 解析**：`LauncherCategoryStateReapply` 的 `(boolean, int)` 分支用 `.single{}`；`LauncherModeApi` 的实例解析、`getFirstMatchForAppClose` 的解析同样用 `.single{}`。OTA 若给目标方法加一个重载，解析直接抛异常 → 整个 `hook()` 失败（H1）。这是**最大风险点**：一次 ColorOS 小版本更新就可能让整个资源库功能静默消失，且与 PME110 无关、与版本号无关。
3. **H3 — PME110 未实测**：上游主要实机是 Find X9 Ultra（骁龙）；PME110 是天玑 9500。桌面 APK 理论上同属 ColorOS 17 家族，但构建号/版本漂移可能导致 §6.1 的类名/方法名在 PME110 上不存在或签名不同。DexKit 指纹缓存是按 APK 指纹的，首次运行会重新解析，不会把 Ultra 的解析结果误用到 PME110 上——但解析失败时同样是 H1 的整灭。**抽取后第一步真机验证**：在 PME110 上装独立模块，开关打开后重启桌面，`logcat -s ONEXTBox-LSP`（或新 TAG）确认出现 `Rightmost category page hooks installed`；若出现 `Rightmost category page hooks unavailable`，把紧随其后的异常堆栈贴出来，逐项核对 §6.1 的类名。
4. **H4 — `exceptionMode=protective` 的副作用**：hook 回调抛异常不会让桌面崩溃，但会留下半应用状态（例如 panel 已激活而 state 仍是 NORMAL——这正是 §7 的重影 bug 的土壤）。见 §7。
5. **H5 — ColorOS 16 不支持**：`launcher_rightmost_categories` 不在 C16 白名单，`hookColorOs16` 也不含 Category，`docs/COLOROS16_ADAPTATION.md:216` 明确写“目标未核准，关闭”。独立模块应明确只支持 ColorOS 17，入口处直接按 `Build.DISPLAY` / 系统属性做版本门控，C16 上不装 hook（不要复用上游 547 行的白名单文件）。
6. **H6 — 桌面数据目录的残留**：`folder_order` 存在桌面数据目录（`onextbox_category_page`）；`LauncherDexResolver` 的 DexKit 缓存也在桌面 `code_cache`。模块卸载后这两处残留无害，但重装后旧缓存可能被命中——缓存键含 APK 指纹 + 模块构建时间，换版后自动失效；若怀疑缓存污染，清除桌面应用数据即可。

### 6.4 降级机制盘点（Hooker 里已有的 try/catch）

- `hook()` 外层 `runCatching` + `unhookPrefix` 回滚（L575-579）：安装期全灭式降级。
- `NativeApi` 内两个可选解析用 `runCatching`（`isAppClosing`、`isGustureActive`）。
- `deoptimize` 失败只记 warning（L399、L442-445、L460）：功能退化但不阻断。
- `TopBlur` 失败后 `disabled=true`：模糊降级为不模糊。
- `LauncherDexResolver.bind` 在入口处已用 `runCatching` 包裹（`OosLspModuleEntry:334`）：DexKit 绑定失败不阻断 hook 安装（但 r3/ModeApi 的 DexKit 兜底会随之失效）。
- **没有的兜底**：`NativeApi` 构造期、`Session` 构造期、`reapplyState` 的 `.single{}`、以及所有“进入资源库后”的运行时回调——这些位置抛异常时，`protective` 模式只保证桌面不崩，不保证 panel 状态一致。**这正是 §7 的 bug 所在的区域**。

---

## 7. 已知适配 bug：从资源库打开应用再返回桌面时画面卡一下 / 重影错位

> 本节是 2026-11-25 用户新报问题的追踪审计。用户原话：“在资源库界面打开应用，再返回桌面时画面会卡一下。”
> 截图：`~/workspace/user/files/2344_0_xhcq.jpg`（正常态）、`~/workspace/user/files/2343_1_5im2.jpg`（故障态），两张均已读图核实。
> 上游状态：README 无已知问题清单；GitHub Issues（state=all，#1–#29，共 30 项）中**没有**此 bug 的报告（见 §7.8）；仓库内 “尚未完善 / 实验性” 只出现在功能字符串本身。

### 7.1 故障态截图的视觉诊断

故障图（2343）上同时出现两层画面，且垂直方向错位：

- **面板层**：分类文件夹（社交通讯 / 工具 / 拍摄美化 / 影音娱乐 / 购物与美食 / 游戏）互相重叠，分类名文字双份错位——这是 panel 的克隆分类页仍在显示。
- **原生层**：山景壁纸透出来，桌面图标从文件夹之间/后面露出来，“问小布”胶囊压在分类页上方。**“问小布”胶囊属于 workspace，在 ALL_APPS 态下本应隐藏**——它出现说明原生状态机已回到 NORMAL（或正在回 NORMAL 的动画中），而 panel 还没 deactivate。
- 壁纸是清晰的，没有模糊——TopBlur 嫌疑低（见 §7.7）。

即：**原生状态已回 NORMAL，panel 仍 active；且 scrim 是透明的**（`OplusAllAppsState.getWorkspaceScrimColor` 在 `hasActivePanel` 时返回 `TRANSPARENT`，`BaseAllAppsContainerView.drawOnScrim` 对 panel 视图返回 null），所以桌面直接透过 panel 显示出来。卡顿/重影不是渲染慢，而是**状态机与 panel 生命周期错位了一帧以上**。

### 7.2 返回链路（源码追踪）

**启动侧**（`LauncherCategoryPageHooker.kt`）：

- `onStartingActivity` hook（约 L408-418）→ `Session.onStartingPanelActivity(view)`（约 L1199）：`launchedFromPanel=true`，`returningFolder=panelFolderFor(view)`，`StateManager.setRestState(ALL_APPS)`。
- `getFirstMatchForAppClose` hook（约 L459-467）→ `prepareIconReturn()`（Panel L492：`applyLayout()` + 对 apps/folder 做同步 `measure`/`layout`）→ 在抽屉作用域内继续 → `recordIconGeometry("return")`。

**返回目标重写**（全部依赖 `retainsAppReturn` / `shouldReturnToPanel`，即 `state == NORMAL && retainsAppReturn`）：

- quickstep `r3` 的 home 目标（约 L219-240，仅 `GestureEndTarget == HOME` 且 `retainsAppReturn` 时重写）；
- `getRestState`（约 L199-201）；
- `isBackToAllApps`（约 L446-448）；
- 4 参 `goToState`（约 L177-198：NORMAL → ALL_APPS，在抽屉作用域内重写）；
- `createAnimationToNewWorkspace*` 家族（约 L203-216）。

**完成侧**：`onNativeStateComplete(state)`（约 L1175-1195）：

```kotlin
if (state == NORMAL && retainsAppReturn) {
    goToState(ALL_APPS, false)   // 救援：把状态拉回 ALL_APPS
    reapply                      // LauncherCategoryStateReapply
    prepareIconReturn()          // 同帧内做图标归位
} else if (state == NORMAL || state == OVERVIEW) {
    deactivate(); openedFromEdge = false
}
```

**判定**（`LauncherCategoryPageRules.kt`）：

```kotlin
retainAppReturn(panelActive, enteredFromEdge, launchedFromPanel, transitioning) =
    panelActive && enteredFromEdge && launchedFromPanel && !transitioning
retainExpandedFolder = retainingAppReturn && sameFolder
// Session 内：transitioning = changingState || direction != null
```

`launchedFromPanel` 的清除点：panel 触摸 ACTION_DOWN（约 L826-830，返回后第一次触摸即清）；`releaseClosedFolder` 在 folder == returningFolder 时（约 L1222-1225）；`abort()`（进入/关闭时）；`finish()` 在未显示分类时。

### 7.3 根因假设（按可能性排序；每个均附验证方法）

**B1 — 救援 `goToState` 未包在抽屉作用域内（最可疑，与截图的“垂直错位”直接对应）**

- 现象：返回后分类页与桌面图标垂直错位重叠，文件夹文字双份。
- 涉及：`LauncherCategoryPageHooker.kt` 约 L1175-1195（`onNativeStateComplete` 的救援分支） vs 约 L177-198（4 参 `goToState` hook）、`onStateTransitionStart/End`（约 L154-172）、`injectReapplyState`（约 L242-247）。
- 根因假设：`onNativeStateComplete` 里的救援 `goToState(ALL_APPS, false)` **没有**包在 `panelModeScope.withDrawer {}` 里，而 4 参 `goToState` hook、`onStateTransitionStart/End`、`injectReapplyState` hook 都有这个包装。作用域外时，模式 hook（`mode.drawer` / `mode.standard`，约 L386-389）汇报的是原生标准模式，于是原生把 ALL_APPS 按**标准模式的竖向抽屉**排布，而不是按 panel 期望的抽屉模式排布——分类页按抽屉模式的几何摆，桌面按标准模式的几何摆，两层垂直错位，正好是截图的样子。`finish()`（约 L1109 起）与 `abort()`（约 L1288-1330）里的 `goToState` 调用同样未包装，是同一类问题。
- 验证方法：真机复现——在开发者选项把“动画时长缩放”设为 5×，从资源库打开一个应用再按返回，全程录屏，逐帧看分类页是“整体下移错位”还是“淡入淡出”；同时 `logcat -s ONEXTBox-LSP` 抓 `Category native state` 与 `Category app return` 两行，看救援分支是否在 `state==NORMAL` 时触发、以及触发前后 `getState()` 的返回值。若把救援分支临时包进 `withDrawer` 后错位消失，即可确认。

**B2 — 返回手势进行中 `direction != null` 导致 `retainsAppReturn` 为 false，NORMAL 直接提交**

- 现象：偶发——有时返回正常，有时卡住/重影；快速滑动返回时更容易出现。
- 涉及：`LauncherCategoryPageRules.kt`（`retainAppReturn` 的 `!transitioning` 条件）；`Session` 内 `transitioning = changingState || direction != null`；`handle()`（约 L785 起）的手势状态机。
- 根因假设：返回手势进行期间 `direction != null`，此时 `retainsAppReturn` 为 false；若原生在这段窗口内调用 `goToState`（或 `getRestState`），NORMAL→ALL_APPS 的重写被跳过，NORMAL 直接提交；等手势结束 `direction` 清掉时，`onNativeStateComplete` 才看到 `state==NORMAL && retainsAppReturn` 为真，再走 B1 的救援——救援与原生动画之间有一帧以上的窗口，panel 与桌面同时可见。
- 验证方法：慢速 vs 快速两种返回手势各测 10 次，统计重影出现率；`logcat` 抓 `Category app return` 日志，看失败那次 `retainsAppReturn` 在返回瞬间是否为 false；再测“按 Home 键返回”（不经过手势）是否从不出现——若 Home 返回稳定、手势返回偶发，即支持本假设。

**B3 — `onPause` 的 `abort(restoreState=true)` 用入口时的旧快照恢复视图**

- 现象：从资源库打开应用后，返回瞬间分类页“闪一下旧位置”再卡住。
- 涉及：`onPause` hook（约 L133-151）→ `abort(restoreState=true, closeLibrary=false)`；`Session.restoreViews()` 恢复的是**进入手势 `begin()` 时捕获的 `ViewState` 快照**（translation/alpha/scale/visibility），到返回时已过期。
- 根因假设：启动应用触发 `onPause` 时无活动手势，`abort` 只做 `restoreViews()` + 取消播放动画，把 panel 各视图恢复到进入时的旧几何；随后返回动画又要从当前几何开始，两次几何跳变之间出现一帧错位。
- 验证方法：对比两种返回——从资源库打开应用后**立即**返回 vs 在应用内停留 5 秒再返回；若前者重影更明显，支持本假设（快照越旧，跳变越大）。`logcat` 抓 `Failed to restore drawer entry`（`abort` 失败时的日志）。

**B4 — `onNativeStateChange` 的 `ownsGesture → abort(restoreState=false)` 取消动画且不转状态**

- 现象：返回手势中途松手/改向后画面定格在半透明重叠态。
- 涉及：约 L1168-1173（`onNativeStateChange`：`if (ownsGesture) abort(restoreState=false)`）。
- 根因假设：`abort(restoreState=false)` 取消正在跑的 animator，并把视图恢复到**过期的快照**，且不做任何状态转移；原生状态机仍停在过渡态，panel 仍 active——两层画面定格重叠，直到下一次状态变化才解开。
- 验证方法：返回手势做到一半松手（不完成），看是否定格重影；再补一个完整返回，看是否恢复。`logcat` 抓 `Category native state` 前后是否有对应的 `abort` 日志。

**B5 — `AllAppsStore` 同步在返回动画中途触发 panel 重新布局**

- 现象：返回时分类页内容“抖一下”或文件夹顺序闪变；刚装/更新过应用后更容易出现。
- 涉及：`AllAppsStore.notifyUpdate`（约 L342-347）、`OplusAllAppsStore.setApps` 4 参（约 L356-362）→ `session.syncStore` 同步调用；`LauncherCategoryPanel.syncStore`（L266：对另一 store 调 `setApps`，触发 adapter 重新绑定）；`notifyCategoryPageUpdate`（约 L333-339）→ `restoreCategoryOrder` + `syncCategoryPageFingerprintAfterFolderReorder`；`ensureCategories()`（Panel L286：仅当 items 为空且已安装非空时才绑定，**非空旧数据永不刷新**）。
- 根因假设：`syncStore` 是同步的，若在返回动画中途触发（例如应用启动后 store 更新），panel 会在动画中途重新绑定 adapter、重排文件夹；`ensureCategories` 又不刷新非空旧数据，新旧数据混排。
- 验证方法：先装一个新应用（或更新一个），立刻从资源库打开另一应用再返回，连续测 5 次；`logcat` 抓 `Category content:` 与 `Failed to refresh/bind category app list`，看重影那次是否恰好有 store 同步。

**B6 — Panel 的 pre-draw 监听与原生应用关闭动画抢同一批视图属性**

- 现象：返回动画全程“卡一下”（掉帧感），而非定格；图标归位动画被打断。
- 涉及：`LauncherCategoryPanel.kt` 的 `OnPreDrawListener`（约 L60-75）：激活期间每帧执行 `clampVerticalTransforms()`（强制 `translationY=0, scale=1`，Panel L321）+ 脏时 `applyLayout()`。
- 根因假设：原生应用关闭动画正是对同一批视图做 scale/translation 的缩放归位；panel 的 pre-draw 每帧把它强制拉回 `translationY=0, scale=1`，两边每帧互搏，动画表现为卡顿/抖动。
- 验证方法：动画时长 5× 下录屏，逐帧看图标归位是“平滑缩放”还是“每帧跳变”；临时注释 `clampVerticalTransforms` 后复测，若卡顿消失即确认。注意：注释后需检查进入手势是否出现纵向漂移（`clampVerticalTransforms` 本来的作用）。

**B7 — `finish()` 的状态校验抛异常 → `abort(closeLibrary=true)` 在动画中途 deactivate**

- 现象：返回偶发“分类页突然消失、桌面直接出现”，中间没有过渡动画。
- 涉及：`Session.finish()`（约 L1109 起）：`getState == expected` 否则抛 `Native launcher rejected category destination`；`settle` 的 `onAnimationEnd` 捕获后调 `abort(closeLibrary=true)`。
- 根因假设：返回动画结束时原生状态尚未到达期望值，`finish()` 抛错，`abort` 立即 `deactivate()`，panel 在应用关闭动画还没跑完时就被移除，视觉上就是“闪回桌面”。
- 验证方法：`logcat` 抓 `Native launcher rejected category destination` 与 `Failed to complete category transition`；出现这两行且与重影同时发生，即支持。

**B8 — `LauncherCategoryStateReapply` 的 `.single{}` 在 PME110 上解析失败**

- 现象：返回后**必现**重影（不是偶发），且 `logcat` 里有 `reapply` 相关异常。
- 涉及：`LauncherCategoryStateReapply.kt`（16 行）：`(boolean, int)` 分支用 `.single{}`；若 PME110 桌面 APK 的 `reapplyState` 重载集合与 Ultra 不同，解析直接抛异常，救援路径的 `reapply` 失败。
- 根因假设：PME110 未在上游实测（见 §6.3 H3），`reapplyState` 的重载集合可能多一个或少一个，导致 `.single{}` 抛错；`onNativeStateComplete` 的救援分支在 `reapply` 处中断，`prepareIconReturn()` 没跑到，状态停在半完成。
- 验证方法：在 PME110 上 `logcat -s ONEXTBox-LSP` 搜 `reapply` / `Failed to`；若必现且伴随异常堆栈，用 `dexdump` 或 `apktool` 核对 PME110 桌面 APK 里 `StateManager.reapplyState` 的全部重载签名。

### 7.4 判定条件漏掉的返回场景

`retainAppReturn` 要求四者同时成立：`panelActive && enteredFromEdge && launchedFromPanel && !transitioning`。漏掉的场景：

| 场景 | 漏在哪里 | 后果 |
|---|---|---|
| **从展开的文件夹内打开应用再返回** | `retainExpandedFolder = retainsAppReturn && sameFolder`；但 `launchedFromPanel` 在 `releaseClosedFolder`（folder == returningFolder 时，约 L1222-1225）被清掉——若返回动画先触发文件夹关闭，`retainsAppReturn` 已为 false，文件夹不保留，panel 期望与原生行为错位 | 文件夹态返回后分类页与文件夹层叠（与故障图的文件夹重叠一致） |
| **从搜索态返回** | `isSearching()`（`hasEnterSearchMode`）会让 `candidateAt` / `canBegin` / `handleBack` / `handleHomeDestination` 直接跳过 panel 返回路径；搜索框 + 输入法弹起时，IME hook 只在 `isPanelIme` 时强制 `updateTranslateY(0f, 0f, …)` | 搜索打开 + 键盘弹起时返回，panel 返回路径整体不走，表现为直接回桌面、分类页残留 |
| **从抽屉模式返回** | 模式 hook 只在 `panelModeScope.active` 时“撒谎”；返回路径上任何在作用域外的调用（B1 的救援分支、`finish`/`abort`）看到的都是原生模式 | 抽屉模式下返回的错位比标准模式更明显（标准模式下原生 ALL_APPS 本来就是竖向抽屉，错位较小） |
| **返回手势被新触摸抢占** | `handle()` 的 animator 分支在退出动画中途收到新 ACTION_DOWN 时结束/取消正在跑的 animator，并从**动画中途的 transform** 重新开始追踪 | 快速连续滑动时动画状态机被打断，`direction` 与 `changingState` 的组合进入 `retainsAppReturn` 未覆盖的中间态 |
| **横竖屏切换** | `onConfigurationChanged` 直接 `abort` + `dispose`，`closeLibrary=true` | 旋转时资源库预期关闭；若重影恰好在旋转后出现，先排除旋转场景再按 B1-B8 查 |

**验证方法（通用）**：按上表逐场景复现——文件夹内图标返回、文件夹顶层图标返回、搜索态返回、标准模式 vs 抽屉模式各 5 次、返回中途再滑一次、返回时旋转。记录每种场景的重影出现率，出现率最高的场景即最可能的根因方向。

### 7.5 同类 bug 扫查（同一批代码）

| # | 现象 | 涉及文件/行 | 根因假设 | 验证方法 |
|---|---|---|---|---|
| S1 | 进入资源库的手势与原生抽屉手势抢占：左滑到最后一页时偶尔直接进了抽屉而非资源库 | Hooker 约 L253-272（TouchController 的 `canInterceptTouch$2` / `onControllerInterceptTouchEvent`）、约 L540（`shouldInterceptBeyondTopAndBottom`） | `canClaimSwipe` 的阈值（Rules `shouldComplete` 40% 宽度）与原生抽屉手势阈值重叠；`isRightmostPage` 判定在 RTL/多页时边界不清 | 在最后一页用不同速度/距离左滑各 10 次，统计进资源库 vs 进抽屉的比例；RTL 语言下复测 |
| S2 | 文件夹展开后按返回，文件夹关不掉或分类页一起消失 | Hooker 约 L421-440（`closeQuitAllApp` / `closeComplete`）、Panel L209（`releaseClosedFolder`） | `closeQuitAllApp` 在 `shouldKeepExpandedFolder` 时吞掉关闭；但 `launchedFromPanel` 若已被清（见 §7.4），`retainExpandedFolder` 为 false，文件夹被强制关闭而 panel 以为还开着 | 文件夹内打开应用返回、文件夹内按返回、文件夹外按返回，三种各测 5 次 |
| S3 | 搜索框 + 输入法：键盘弹起时分类列表被顶出可视区，或收起键盘后搜索行高度错乱 | Hooker 约 L498-520（IME 回调）、Panel `listImeInset`（Rules） | IME hook 只在 `isPanelIme` 时强制 `updateTranslateY(0f,0f,…)`；非 panel IME 态下 inset 计算走原生路径，panel 的 `contentPadding` 与之不一致 | 资源库内点搜索、输文字、收键盘、按返回，全程录屏看列表位置 |
| S4 | 壁纸模糊：资源库顶部模糊偶尔失效（顶部露出清晰壁纸）或整页变糊 | `LauncherCategoryTopBlur.kt`（65 行）、Panel `prepare()` | `setBackgroundRenderEffect` 失败后 `disabled=true` 且**永不重试**；若某次桌面进程启动时序导致首次调用失败，之后整进程生命周期都没模糊 | 重启桌面后立刻进资源库看顶部模糊；连续进出 10 次看是否某次失效；`logcat` 搜 TopBlur 的 warning |
| S5 | 抽屉模式下分类页入口消失或进错页 | Hooker 约 L386-389（`mode.drawer` / `mode.standard`）、`LauncherModeApi.kt` | 模式判定依赖 DexKit 兜底的字符串 `"change but idp is null"`；若 PME110 上该字符串不存在，模式判定回退错误，`showCategories` 的模式分支走错 | 设置里切标准模式/抽屉模式各进资源库 5 次；`logcat` 看模式判定日志 |
| S6 | 应用图标归位动画找不到原始图标（图标从屏幕中央飞回而非从分类文件夹飞回） | Hooker 约 L459-467（`getFirstMatchForAppClose` + deoptimize）、Panel L492（`prepareIconReturn`） | `deoptimize(getFirstMatchForAppClose)` 失败（L460 只记 warning）时，hook 拦截不到调用方，图标几何取的是抽屉里的而非 panel 里的 | 动画时长 5× 下看图标归位起点是否在分类文件夹内；`logcat` 搜 deoptimization warning |

### 7.6 建议的修复方向（供后续实现参考，不属于本次审计的改动）

1. **B1 优先**：把 `onNativeStateComplete` 救援分支、`finish()`、`abort()` 里的 `goToState`/`reapply`/`prepareIconReturn` 全部包进 `panelModeScope.withDrawer {}`，与 4 参 `goToState` hook 保持一致。
2. **B2**：`retainsAppReturn` 的 `transitioning` 判定应区分“进入手势进行中”与“返回手势进行中”——返回手势期间不应让 `direction != null` 否决返回目标重写；或在手势结束时补一次 `getRestState` 重算。
3. **B6**：`clampVerticalTransforms` 只在进入手势期间生效，应用关闭动画期间暂停（用 `isAppClosing` 或 animator 运行态做门控）。
4. **B5**：`syncStore` 改为在动画空闲时执行，或加 `changingState/direction` 门控，禁止在返回动画中途重绑 adapter。
5. **B8**：`LauncherCategoryStateReapply` 的 `.single{}` 改为“取第一个匹配的、找不到则返回 null 并记 warning”，避免整功能失败。

### 7.7 TopBlur 的嫌疑评估

低。故障图里壁纸是**清晰**的而非模糊，说明 blur 视图本身没在错误位置糊住；TopBlur 的视图高为 0、只影响顶部渐隐，且失败时 `disabled=true` 是静默降级，不会产生重影。S4 的失效模式是“没模糊”而非“重影”，与本次故障无关。

### 7.8 上游已知问题清单核查

- `README.md`：无已知问题 / known issues / 实验性说明章节；唯一与“尚未完善”相关的是功能字符串本身（`values-zh-rCN/strings.xml:798-799`）。
- GitHub Issues（API，state=all，#1–#29，共 30 项，截至 2026-11-25）：**无**“从资源库打开应用返回卡顿/重影”的报告。最接近的是 #27（启动时 SIGSEGV）、#26（OnePlus 13 不工作）等无关崩溃/适配问题，另有多项功能请求。
- `docs/COLOROS16_ADAPTATION.md:216`：仿 IOS 资源库在 ColorOS 16 上标注为“目标未核准，关闭”。
- 结论：**该 bug 在上游无已知记录**，是本次审计首次定位的问题；修复验证需在 PME110 真机上按 §7.3–§7.4 的方法复现确认。

---

## 8. 审计结论

1. **可抽**：核心 6 文件 + 支撑 7 文件复制（13 个），6 处 shim，约 10 个文件丢弃；配置走单源 RemotePreferences（§4）；设置页与 META-INF 需新建（§5）。
2. **最大风险**：`NativeApi` 构造期硬编码解析 + `.single{}` 重载解析——一次 ColorOS 小版本更新或 PME110 桌面 APK 的签名差异即可让整功能静默关闭，且无可见报错（§6.3 H1/H2/H3）。
3. **已知 bug**：返回重影最可疑的是 B1（救援 `goToState` 未包抽屉作用域）与 B2（返回手势期间 `retainsAppReturn` 为 false）；修复前先按 §7.3 的方法在 PME110 上复现确认，不要凭推测改代码。
4. **未核实项**：PME110 桌面 APK 的类名/方法名是否与上游一致（需真机 `logcat` + dex 核对，见 §6.3 H3）；RemotePreferences 的 READY/revision 握手在独立模块上是否生效（需真机验证，见 §4.2）；DexKit 在 PME110 上的首次解析耗时（影响首次进入资源库的延迟）。

*审计完成。未修改任何上游文件。*
