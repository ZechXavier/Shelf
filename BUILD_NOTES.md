# 仿 iOS 资源库独立模块 — BUILD NOTES

独立抽取自 MiToverG422/ONextBox（GPL-3.0，commit 0e7eaaa）的「仿 iOS 资源库（实验性）」
功能。只含这一个功能，不含 ONEXTBox 其他功能，不含 Astra 灵动岛（后做）。

## 交付物（v1.0.3，2026-11-25）— 最终包

- APK（最终包）：`app/build/outputs/apk/debug/app-debug.apk`
  - 绝对路径：`/home/hatch/workspace/ios-applibrary-module/app-library/app/build/outputs/apk/debug/app-debug.apk`
  - md5：`7e90516630ad108150412322b85c0107`（8,423,796 字节）
  - applicationId `dev.roy.applibrary`，versionName `1.0.3`，versionCode `4`
  - minSdk 35 / targetSdk 36 / compileSdk 37，arm64-v8a，debug 签名
  - 含精致深色版自适应图标（用户 2026-11-25 选定的候选 3，深色/浅色双版）。
- 单元测试：`./gradlew testDebugUnitTest` —— **61/61 通过，0 失败**
  （`LauncherCategoryPageRulesTest` 45 + `LauncherCategoryModeScopeTest` 4 +
  `FeatureConfigTest` 4 + `HookStatusTest` 8；Rules 新增：文件夹返回窗口 2 个、
  下拉搜索阈值 1 个）
- 本次构建：2026-11-25，`assembleDebug` BUILD SUCCESSFUL（1m 51s）
- 可用性测试计划：[USABILITY_TEST_PLAN.md](USABILITY_TEST_PLAN.md)（已更新到 v1.0.3）

## v1.0.3 改了什么（相对 v1.0.2）

六项一次发版。同步/状态上报逻辑（XposedService）未动，未加新的日志钩子。

### 1. 设置页按 LuckyTool Reborn 规范重做（`SettingsActivity.kt` + 颜色/图标资源）

- 目标样式以用户发来的 LuckyTool Reborn 设置页截图为准：浅色底 `#F2F2F7`、
  卡片纯白、大圆角约 24dp；顶部 hero 状态卡（大号粗体状态标题 + 下方小字
  说明行 + 右侧大号对勾圆圈）；信息卡是带小图标的 label/value 行 + 分隔线；
  再加“支持开发”式卡片（心形图标 + 标题行）。
- 实现：`res/values/colors.xml`（浅色）+ `res/values-night/colors.xml`（深色，
  OLED 纯黑：页面底 `#000000`、卡片 `#1C1C1E`）；强调色蓝色（浅色 `#1E88E5` /
  深色 `#42A5F5`）。Activity 无 `configChanges`，系统切深浅色时重建并重新
  解析 night 资源；manifest 加 `android:forceDarkAllowed="false"`，防止系统
  force-dark 二次处理写死的显式颜色。`SettingsActivity.kt` 里不再有写死的
  深色色值（静态核查：grep `#0E0E0E|#1C1C1E|#4CAF50|#F44336` 应只剩注释里的历史说明）。
- 保留：全部文案（`strings.xml` 未动）、开关行为、同步/状态逻辑（`save` /
  `pushToFramework` / `remotePrefsOrNull` / `refreshStatus` /
  `frameworkSwitchText` / service 绑定 / onResume 幂等重推原样未动）。hero 卡保留
  “桌面端状态 / 框架侧开关”两行与 v1.0.2 版本 chip；小状态圆点改为 hero 卡右侧
  的大对勾圆圈（圆环 + ✓，颜色随 hook 状态：蓝 = 已安装、红 = 出错、灰 = 尚未上报）；
  开关 tint 由 KernelSU 绿改为蓝色强调色。信息卡改为 LuckyTool 式结构：图标 +
  粗体 label，value 在 label 下方（5 个手写 stroke vector 图标：包名/版本/作用域/
  框架/来源 + 心形）。
- 未在真机验证：浅色/深色/OLED 纯黑三态的实际观感、图标在深浅色下的对比度、
  系统切深浅色时 Activity 重建后开关与状态是否保持（见测试计划 §2）。

### 2. 图标换成用户选定的精致深色版（候选 3）

- 几何（两版相同，512px 预览图等比缩到 108x108dp 视口）：方块区域 280px→59.06dp
  居中（偏移 24.47dp），边长 131px→27.66dp，间距 18px→3.80dp，圆角 30px→6.33dp。
- 深色版：背景 `#0D1B2E`→`#080D13` 垂直渐变；三个方块上 `#EDEFF2`→下 `#D6DBE2`；
  右下角强调色上 `#72B8F7`→下 `#42A5F5`。
- 浅色版：背景 `#F4F7FB`→`#E8EEF4`；三个方块上 `#26313F`→下 `#1C2733`；右下角
  强调色上 `#5FA9F0`→下 `#1E88E5`。
- 实现：自适应图标（vector 前景 + shape 背景，无 PNG），两套 night 变体
  （`ic_launcher_foreground[_night].xml`、`ic_launcher_background[_night].xml`）；
  背景两套的渐变色值与候选 3 一致（v1.0.2 已是该色值，未动）；前景两套按新几何
  与每方块垂直渐变重写。manifest `android:icon` 保持 `@mipmap/ic_launcher`。
  aapt2 核查：两套 mipmap 均在包内（见“静态核查清单”）。

### 3. 修复“从资源库打开应用、返回后背景模糊卡一下”

推理链（已按任务要求重新核实）：
- `LauncherCategoryTopBlur.applyEffect()` 有缓存守卫（fadeStart/宽高与已应用值
  相同就跳过），只在 `updateFade()` 与 `onSizeChanged()` 里触发；原来没有任何
  attach/detach 处理。
- 上游自己的模糊 view（`ColorOsAppBarBlurView`、`ColorOsBottomBarMaterialView`）
  都在 `onAttachedToWindow()` 里 post 重设 effect、`onDetachedFromWindow()` 里清掉
  ——即 vendor 的 background RenderEffect 是跟 window/surface 走的，surface 重建后会丢。
- 返回路径：`getFirstMatchForAppClose` hook 与 B1 救援（`onNativeStateComplete`
  里 NORMAL + retainsAppReturn 时 goToState 到 ALL_APPS + `prepareIconReturn()`）
  都会调 `prepareIconReturn()` → `applyLayout()` → `updateFade(statusTop)`；
  但几何没变时缓存守卫拦住重设，模糊缺失一拍，直到某次布局变化才补上。
- 修复：`LauncherCategoryTopBlur` 加 `invalidateBlur()`（appliedStart/Width/Height
  置 -1）+ `onAttachedToWindow()`（post 重设）+ `onDetachedFromWindow()`（清 effect +
  失效缓存）；`LauncherCategoryPanel.prepareIconReturn()` 开头先调
  `topBlur?.invalidateBlur()` 再 `applyLayout()`，让 effect 在返回动画第一帧前
  （关闭应用开始时 `getFirstMatchForAppClose` 即调 `prepareIconReturn()`，给合成器
  留出整个关闭动画时间预热）就重设，而不是事后补。
- 仍未验证：vendor effect 是否真在 surface 重建时丢（静态推断 + 上游先例，无真机
  证据）。`releaseClosedFolder()` 里对 `mBackgroundAnimationManager` 置 `mBlur=0f`
  并对 `apps_view_translate` 调 `setRenderEffect(null)`——这是文件夹关闭路径的清理，
  mBlur 很可能是文件夹层面的 blur 而非整页背景 blur，未凭推测改；整页背景 blur 的
  重驱动走原生 `OplusAllAppsTransitionController.setState` / `reapply`。若 v1.0.3 后
  卡顿仍在，下一个嫌疑是 mBlur 重驱动时机，判别法：顶部条带模糊了但整页没模糊 =
  TopBlur 已修好、问题在 mBlur；整页都没模糊 = 两处都要再查。

### 4. 资源库页面下拉打开应用搜索

- 原生抽屉下拉触发搜索的机制：模块已 hook
  `OplusAllAppsRecyclerView.shouldInterceptBeyondTopAndBottom` 并对 panel 返回 false
  （上游原样，目的是不让原生抽屉的竖向拦截接管）；不能直接改成 true（原生拦截
  行为未知，可能收起抽屉）。所以在 panel 克隆体里自己接等价处理。
- 实现：`LauncherCategoryPanel` 里对分类 RecyclerView（取不到时回落主
  RecyclerView）挂 `View.OnTouchListener`——只观察、永不消费事件，列表保持自己的
  滚动与 overscroll 光晕，Session 的横向/返回手势不受影响（Session 里竖向移动本来
  就不认领，`handle()` 里竖向直接 return false）。ACTION_DOWN 时记下指针与 Y、
  确认列表在顶（`!canScrollVertically(-1)`）且未在搜索态；上滑超 slop 则取消跟踪；
  ACTION_UP 时下拉距离 ≥ 阈值（96dp，`LauncherCategoryPageRules.PULL_TO_SEARCH_DP`，
  按 density 换算，`shouldOpenPullSearch` 做边界判断）就调 `openSearch()`。
- `openSearch()`：未在搜索态时找搜索容器——先取 `search_container_all_apps`（应为
  `LauncherAppsSearchContainerLayout`，类名逐字核对），找不到则从 `getSearchView()`
  沿 parent 链上找；再在 `modeScope.withDrawer{}` 里调 `onSearchBarClick()`（与用户
  点搜索栏同一入口，hook 里已有同款包法）。找不到容器返回 false，不崩。
- 挂接点：`activate()` 末尾 `attachPullToSearch()`（幂等，`pullSearchTarget` 守卫），
  `dispose()` 开头 `detachPullToSearch()`（置 null）。依赖里没有 recyclerview，所以
  没用 `OnItemTouchListener`（那需要新依赖且离线仓库未必有），`View.OnTouchListener`
  不需要新依赖。
- 单测：`LauncherCategoryPageRulesTest` 新增下拉搜索阈值测试（pull == threshold →
  true；threshold-1 → false；负数 → false；density 0/NaN 回落 1f）。

### 5. 文件夹返回逻辑（5 秒阈值）

- 现象（用户截图为证）：从资源库文件夹里打开一个应用（B站），退出应用时返回动画
  目标定在文件夹里那个应用图标的位置，但文件夹已经关闭了，于是卡在那个位置一会儿
  （截图里 B站图标飞回时叠在 1Password 位置上；另一张截图里叠在拍摄美化文件夹上；
  还有一次直接落到了工作区）。
- 根因链（静态核实，见截图与代码对照）：
  1. `Session.releaseClosedFolder` 在 folder == returningFolder 时把
     `launchedFromPanel`/`returningFolder` 清掉——文件夹在应用还开着时关闭（启动时
     或返回 settle 期间），就把整个返回状态卸了：B1 救援与 `getRestState` 不再认
     “从资源库来”，返回落到工作区（NORMAL）而不是资源库。
  2. `shouldKeepExpandedFolder` 原先复用 `retainsAppReturn`，而后者含 `!transitioning`
     一项；`closeQuitAllApp` 恰在退出 settle 进行中被调（`direction != null`），保留
     条件恒为假，文件夹留不住。
  3. `getFirstMatchForAppClose` 返回的 in-folder 图标在文件夹已摘掉（`releaseClosedFolder`
     把 view 从父级移除）后没有有效屏幕位置，图标飞到陈旧坐标、卡住。
  审计 `EXTRACTION_AUDIT.md` §7.4 已预言过第 1 点（“若返回动画先触发文件夹关闭，
  retainsAppReturn 已为 false，文件夹不保留”）。
- 修复（按用户要的逻辑）：
  - `LauncherCategoryPageRules.FOLDER_RETURN_THRESHOLD_MS = 5_000L`（常量，改阈值只改
    这一处；`shouldReturnToFolder(elapsedMs, thresholdMs)` 做边界判断，默认 5 秒，
    `elapsed <= threshold` 为“回文件夹”）。
  - `onStartingPanelActivity` 记录打开应用的时刻（`SystemClock.elapsedRealtime()`，
    单调时钟，含锁屏时间）。
  - `shouldKeepExpandedFolder` 改用新增的 `retainFolderForReturn(...)`：保留条件不再
    含 `transitioning`，只看 panel 活跃 + 从边缘进入 + 从 panel 打开 + 同一文件夹 +
     elapsed ≤ 5 秒。
  - `releaseClosedFolder` 不再清 `launchedFromPanel`/`returningFolder`（文件夹在应用
    还开着时关闭也不卸返回状态；这两个标志仍由返回后第一次触摸（`handle()` 的
    ACTION_DOWN）、`finish()`、`abort()` 清掉，与非文件夹打开应用一致）。
  - `getFirstMatchForAppClose` hook 在原生 proceed 后调新增的
    `Session.folderReturnTarget(result)`：若返回值在 returningFolder 内，且（elapsed >
    5 秒 或文件夹 view 已 detach），就替换为文件夹图标（`mFolderIcon`，分类页上的
    文件夹图标 view），并清掉 returningFolder；文件夹仍在且在阈值内时保持原生返回值
    （文件夹接住图标）。
- 未在真机验证：文件夹在启动时到底关没关（`closeComplete` 是否在启动时跑）——若
  启动时已关，阈值内“文件夹重新展开接住图标”做不到（重开需要原生 open 入口，未
  查到可安全调用的方法名，不敢凭推测调），此时退化为回文件夹图标（位置正确，不再
  叠在错误位置上）；若启动时没关、只在返回时关，则阈值内文件夹保留、图标飞回
  文件夹内。两种情形下“超过 5 秒回文件夹图标”都成立。真机复测时按测试计划 §5
  的两条分别报。

### 6. 返回后空白抽屉

- 现象（用户截图为证）：从资源库打开一个应用再退出之后，出现应用抽屉的空白界面
  ——“全部/分类”切换条和右侧 A-Z 字母索引都在，但列表内容是空的。截图里切换条
  可见（panel 会把 drawer_tab_view/category_tab 设 GONE，空白页是原生抽屉而非
  panel 克隆体），背景有壁纸模糊，说明容器活着、列表没数据。
- 根因（静态推断，未在真机验证）：`Panel.syncStore` 在 panel→drawer 方向读的是
  `getApps()`，而 drawer→panel 方向读 `getAllApps()`。`getApps()` 可能返回当前
  过滤/当前视图（搜索/分类态），`ensureCategories()` 的 `onAppsUpdated` →
  `notifyUpdate` → `syncStore(panelStore)` 会把这个过滤后的子集写进 drawer store，
  把原生抽屉的数据覆盖成子集甚至空；drawer store 只在原生重绑（装/卸应用、重启
  桌面）时才恢复，所以空白会一直留着，而 panel 自己的 store 不受影响（分类照常显示）。
- 修复（两处，都是最小且安全的）：
  1. `Panel.syncStore` 两方向都读完整列表 `getAllApps()`（`storeFullApps()`，
     取不到时回落 `getApps`，即旧行为）。若两方法在 PME110 上返回同一东西，
     此改动无行为变化。
  2. `Panel.deactivate()` 末尾调新增的 `restoreDrawerStoreIfEmpty()`：仅当 drawer
     store 为空 且 panel store 非空时，把 panel 的完整列表写回 drawer store；drawer
     有数据时是 no-op，绝不会覆盖健康的 drawer。覆盖面板消失的全部路径
     （`finish(!showCategories)` / `abort(closeLibrary)` / `onNativeStateComplete`
     第二分支）。
- 未在真机验证：`getApps()` 与 `getAllApps()` 在 PME110 桌面上的确切语义（静态
  推断）；若 v1.0.3 后空白仍在，下一步是确认空白的是 drawer store 还是 adapter
  （判别法见测试计划 §6：空白页点“分类”能否切过去、切过去有没有内容）。

### v1.0.3 静态核查清单（交付前逐项过）

- [ ] `gradle testDebugUnitTest assembleDebug` BUILD SUCCESSFUL，单测 61/61
- [ ] aapt2 核查：versionName 1.0.3 / versionCode 4 / label Shelf
- [ ] aapt2 核查：两套 mipmap（`mipmap-anydpi-v26/ic_launcher.xml` 与
      `mipmap-night-anydpi-v26/ic_launcher.xml`）均在包内；前景/背景 drawable
      的颜色值为候选 3（深色前景 `#EDEFF2/#D6DBE2` + `#72B8F7/#42A5F5`，
      浅色前景 `#26313F/#1C2733` + `#5FA9F0/#1E88E5`）
- [ ] `SettingsActivity.kt` 无写死色值（grep `#0E0E0E|#1C1C1E|#4CAF50|#F44336`
      只剩注释里的历史说明；其余颜色走 `R.color.shelf_*`）
- [ ] `strings.xml` 未动；同步/状态逻辑未动（`save` / `pushToFramework` /
      `remotePrefsOrNull` / `refreshStatus` / `frameworkSwitchText` 与 v1.0.2 一致）
- [ ] `FOLDER_RETURN_THRESHOLD_MS` 默认 5000（`LauncherCategoryPageRules.kt`）

## 交付物（v1.0.2，2026-11-25）— 最终包

- APK（最终包）：`app/build/outputs/apk/debug/app-debug.apk`
  - 绝对路径：`/home/hatch/workspace/ios-applibrary-module/app-library/app/build/outputs/apk/debug/app-debug.apk`
  - md5：`70dbc34b7fb31e6b0cf8905314aa17d0`（8,342,364 字节）
  - applicationId `dev.roy.applibrary`，versionName `1.0.2`，versionCode `3`
  - minSdk 35 / targetSdk 36 / compileSdk 37，arm64-v8a，debug 签名
  - 含最终自适应图标（方案 A，蓝色，深色/浅色双版，见下文“图标”一节）。
- 单元测试：`./gradlew testDebugUnitTest` —— **59/59 通过，0 失败**
  （`LauncherCategoryPageRulesTest` 43 + `LauncherCategoryModeScopeTest` 4 +
  `FeatureConfigTest` 4（新增）+ `HookStatusTest` 8（新增））
- 本次构建：2026-11-25，`assembleDebug` BUILD SUCCESSFUL
- 可用性测试计划：[USABILITY_TEST_PLAN.md](USABILITY_TEST_PLAN.md)

## v1.0.2 改了什么（相对 v1.0.1）

### 根因：开关只写了本地文件，从没送到框架守护进程

v1.0.0/v1.0.1 在 PME110 上“完全不生效”，设置页“桌面端状态”一直“尚未上报”，
用户手动步骤全合规。根因已定位：libxposed API 102 的 RemotePreferences 存在
框架守护进程的数据库里（LSPosed/Vector 的 daemon SQLite store），模块应用本地的
`shared_prefs/lsp_features.xml` 只是缓存。v1.0.0/v1.0.1 的 SettingsActivity 只写了
本地文件，从没推送给守护进程；hook 侧 `XposedModule.getRemotePreferences` 读的是
守护进程数据库，永远读到关；hook 侧写回的状态也在守护进程数据库里，设置页只读
本地文件所以永远看不到——两个症状，同一个根因。审计 §4“只写本地文件就够了”
的说法是错的，见 EXTRACTION_AUDIT.md §4 末尾的 2026-11-25 勘误。

### 1. 经 XposedService 同步开关到守护进程（`SettingsActivity.kt`）

- onCreate 里 `XposedServiceHelper.registerListener` 拿 service 实例存起来
  （字节码核实：`registerListener` 会把已缓存的 service 立即回放给新监听器，
  所以服务已连接时注册后立刻就能拿到，不用等下一次绑定；回调可能在 binder
  线程，内部用 `runOnUiThread` 切回主线程）。service 未就绪时开关照常可拨
  （先写本地文件做缓存）。
- `save(checked)`：先按老方式写本地文件（commit + READY/revision 握手，revision
  只在这里 +1）；随后立即把同一份值（KEY + READY + REVISION）写进
  `service.getRemotePreferences("lsp_features")`，`commit()` 同步提交；写守护进程
  失败时 `syncFailed` 标志置位，状态区显示“同步到框架失败，请重试”（不静默吞掉）。
- onResume 时若 service 已就绪，把本地值再向守护进程推一次（幂等同步，覆盖
  “先拨开关、后连上服务”的时序）；service 绑定回调里同样先推一次再刷新。
- 状态行改从守护进程读：`refreshStatus` 里 `remote ?: prefs`，hook_status /
  hook_status_detail / hook_status_time 优先读守护进程，service 不可用时回落本地。
- 新增“框架侧开关：开 / 关 / 未知”一行，直接读守护进程里 KEY 的值——开关到底
  有没有送到框架的铁证。
- hook 逻辑、补装 hook、B1/B8 均未动。

### 2. 与上游同步语义对照（ModernXposedPreferenceSync.syncNow）

逐项对照 `upstream/.../ModernXposedPreferenceSync.kt`（`syncNow` /
`setBooleanAndSync` / `copyAll` / `stampPublication`），结论：推送语义一致，
差异只在工程规模（单开关 vs 全量镜像），见下表。

| 语义点 | 上游 | 本模块 v1.0.2 | 结论 |
|---|---|---|---|
| group / key | `lsp_features` / `launcher_rightmost_categories` | 相同（`FeatureConfig.GROUP` / `KEY`） | 一致 |
| 推送通道 | `service.getRemotePreferences(GROUP)`（XposedService） | 相同（`pushToFramework()`） | 一致 |
| 同步提交 | `editor.commit()`，`check(commit())` 失败抛错 | `commit()`，返回 Boolean，失败置 `syncFailed` 并显示 | 一致（失败处理按单开关 UI 改写：抛错改为状态区提示） |
| READY 握手 | `MODERN_PREFERENCES_READY_KEY=true`（未 ready 时才写） | `READY_KEY=true`（每次都写，幂等） | 一致（本模块每次写 true 与上游“未 ready 才写”效果相同） |
| revision 戳 | `stampPublication`：`max(prev+1, now)` | 本地 revision +1（只在 `save()` 里 bump，`pushToFramework` 复用同一值） | 一致（单写者场景下单调递增；只有设置页写这三个 key） |
| 推送触发 | 本地 prefs 监听 → 16ms 防抖 → `copyAll` 全量镜像；`set*AndSync` 串行提交 | 开关事件立即推；onResume / service 绑定时幂等重推 | 等价（本模块只有一个开关，全量镜像无意义；重推覆盖时序） |
| 服务绑定 | `XposedServiceHelper.registerListener`，绑定后 `copyAll` | 相同（绑定回调里 `pushToFramework()` + 刷新） | 一致 |
| 失败可见性 | `ConfigSyncStatus.failed(...)`（诊断事件） | 状态区“同步到框架失败，请重试” | 一致（面向用户可见） |

### 3. 静态核查清单（交付前逐项过）

- [x] 合并后 AndroidManifest.xml 里有 XposedProvider：
  `aapt2 dump xmltree --file AndroidManifest.xml app-debug.apk` 验证——
  `io.github.libxposed.service.XposedProvider`，`exported=true`，
  authorities `dev.roy.applibrary.XposedService`，由 service AAR 的 manifest
  自动合并进来，**无需手动补**。
- [x] APK 里 `META-INF/xposed/module.prop`（minApiVersion=102、targetApiVersion=102、
  staticScope=false、exceptionMode=protective）、`scope.list`（仅
  `com.android.launcher`）、`java_init.list`
  （`dev.roy.applibrary.AppLibraryModule`）齐全；versionName 1.0.2 / versionCode 3
  （`aapt2 dump badging` 核实，label 已是 Shelf）。
- [x] grep 确认 SettingsActivity：开关写入走了
  `service.getRemotePreferences`（`pushToFramework()`，`getRemotePreferences(FeatureConfig.GROUP)`）
  + 本地文件两路；onResume 有幂等重推（`pushToFramework()`）；状态行优先读守护
  进程（`remote ?: prefs`）；全仓 grep 唯一的本地 KEY 写入口是 `save()`，
  且同一方法内随后立即调 `pushToFramework()`——**没有任何只写本地文件就当
  同步完成的代码路径**。
- [x] 开关“关”的路径走通（代码走读，依据如下）：
  `save(false)` → 本地 KEY=false + revision+1 commit → `pushToFramework()`
  把 false 推到守护进程；hook 侧 `AppLibraryModule.tryInstall()` 在 onPackageReady
  时 `refresh()` 读到守护进程 KEY=false → `enabled=false` →
  `reportStatus(STATUS_DISABLED)` 后直接 return，`NativeApi` 构造、`LauncherDexResolver.bind`、
  `LauncherCategoryPageHooker.hook()` 都不执行，桌面进程里不装任何 hook；若桌面
  进程已在运行且 hook 已装，`FeatureConfig` 监听到 true→false（`onEnabled` 只在
  false→true 时触发，不会重装），`dispatchTouchEvent` hook 每次检查
  `LspConfig.isLauncherFeatureEnabledXposed` 为 false 即 dispose session，
  资源库入口立即消失；重启作用域后 tryInstall 直接跳过。无崩溃路径：
  早 return 发生在任何反射之前，`reportStatus` 本身 runCatching 包裹。
- [x] 单测 59/59（新增 `FeatureConfigTest` 4：推送条目组装、关态条目、group/key、
  状态常量；`HookStatusTest` 8：五种状态文案、时间后缀、圆点颜色、短状态词）。
- [x] 图标：最终版已实现并打进包（用户选定方案 A，颜色由绿改蓝，深色/浅色自动切换）。
  自适应图标 + night 变体，全部 vector/shape drawable，无 PNG：
  `res/mipmap-anydpi-v26/ic_launcher.xml`（浅色版）与
  `res/mipmap-night-anydpi-v26/ic_launcher.xml`（深色版）；前景为 2x2 圆角方块
  vector（`ic_launcher_foreground[_night].xml`），背景为垂直渐变 shape
  （`ic_launcher_background[_night].xml`）。几何按 512px 预览图等比缩放到
  108x108dp 视口（方块区域 65.81dp 居中、边长 30.80dp、间距 4.22dp、圆角
  7.17dp）。颜色（与两张预览图逐项核对一致）：深色版背景 #0D1B2E→#080D13、
  三白 #F5F5F5 + 右下角浅蓝 #42A5F5；浅色版背景 #F4F7FB→#E8EEF4、三深海军
  #1C2733 + 右下角深蓝 #1E88E5；图标里无绿色残留（grep #4CAF50 无命中）。
  manifest `android:icon` 已改为 `@mipmap/ic_launcher`。设置页的绿 #4CAF50
  强调色保持不动（用户只让图标改蓝）。
  验证：`aapt2 dump badging` label Shelf、icon `res/mipmap-anydpi-v26/ic_launcher.xml`；
  `unzip -l` 两套 mipmap ic_launcher.xml + 前景/背景共 4 个 drawable 均在包内；
  `aapt2 dump xmltree` 两套 adaptive-icon 各自引用不同的前景/背景资源 id；
  编译后 drawable 实测颜色：浅色前景 3×#1C2733 + 1×#1E88E5、深色前景
  3×#F5F5F5 + 1×#42A5F5、浅色背景 #F4F7FB→#E8EEF4、深色背景 #0D1B2E→#080D13。
  预览图：`icon-preview-a-dark.png` / `icon-preview-a-light.png`。
- [x] 品牌：应用 label 已改为 **Shelf**（`app_name` 字符串；包名
  `dev.roy.applibrary` 不变），设置页顶部标题 Shelf + 副标题“仿 iOS 资源库 ·
  独立模块”，`xposed_description` 开头加 Shelf；设置页升级为 hero 状态卡
  （大字状态 + 彩色圆点 + v1.0.2 chip，圆角 20dp）与 Shark 式信息行卡
  （模块包名 / 版本 / 作用域 / 框架 Vector · API 102 / 来源 ONEXTBox GPL-3.0，
  label/value 行 + 分隔线）；配色 #0E0E0E 底 / #1C1C1E 卡 / 绿 #4CAF50；
  开关卡、说明卡结构与全部文案、同步/状态逻辑不变。

### v1.0.2 新的验证方法

装好 → 开开关 → 看“框架侧开关：开”→ 重启作用域 → 再进设置页看
“桌面端状态：已安装”。完整步骤、返回场景复核（B1 重影）、关开关反向验证、
ONEXTBox 冲突前置项，见 [USABILITY_TEST_PLAN.md](USABILITY_TEST_PLAN.md)，
每个失败分支都写明了要报回来的那行字，不用抓 logcat。

## 交付物（v1.0.1，2026-11-25）

- APK：`app/build/outputs/apk/debug/app-debug.apk`
  - 绝对路径：`/home/hatch/workspace/ios-applibrary-module/app-library/app/build/outputs/apk/debug/app-debug.apk`
  - md5：`4d4923fbc89920bbcd8a34db6e4b1680`（8,310,664 字节）
  - applicationId `dev.roy.applibrary`，versionName `1.0.1`，versionCode `2`
  - minSdk 35 / targetSdk 36 / compileSdk 37，arm64-v8a，debug 签名
- 单元测试：`./gradlew testDebugUnitTest` —— **47/47 通过，0 失败**
  （`LauncherCategoryPageRulesTest` 43 + `LauncherCategoryModeScopeTest` 4）
- 本次构建：2026-11-25，`assembleDebug` BUILD SUCCESSFUL

## v1.0.1 改了什么（相对 v1.0.0）

用户在 PME110 上反馈 v1.0.0“完全不生效”：开关已开、作用域已勾、重启作用域也出不来。
静态排查确认 APK 结构与 libxposed 回调无误，最可疑的缺口在配置同步链路：
v1.0.0 只在桌面进程启动那一刻读一次开关，若那时开关还没同步到（RemotePreferences
快照未就绪）或开关是之后才打开的，入口直接 return，此后再也没有人调 hook()。
本版修了这一缺口，并加了不用看日志的自检；设置页界面按 KernelSU Manager 风格重做。

1. **开关翻开后补装 hook**（`AppLibraryModule.kt`、`FeatureConfig.kt`）
   - 入口记 `installed` 原子标志 + 保存 onPackageReady 的 classLoader/sourceDir；
     “读开关 → 装 hook”抽成 `tryInstall()`（包名/进程名/SDK 守卫、
     DexResolver.bind runCatching、`LauncherCategoryPageHooker.hook()`，
     成功置 installed=true）。
   - onPackageReady 调一次 tryInstall()；FeatureConfig 的 listener 里开关由 false
     变 true 时，在主线程上再调一次 tryInstall()（重复安装由 installed 标志 +
     synchronized 挡住；安装失败不置 installed，允许下次重试）。
   - listener 注册失败时无额外报错：tryInstall 本身每次 onPackageReady 都读最新值，
     重启作用域即生效。
   - `LauncherCategoryPageHooker.hook()` 原先内部 runCatching 吞掉失败、只返回 Unit；
     本版改为返回 `Throwable?`（null = 装上），以便入口上报真实的安装失败原因。
     除返回值外 hook 逻辑未动。
2. **设置页 hook 状态自检**（`FeatureConfig.kt`、`SettingsActivity.kt`）
   - hook 侧每次 tryInstall 出结果后，把状态写回 RemotePreferences（经 service
     写回模块应用的 prefs 文件，写失败不影响安装）：
     `hook_status`（installed / disabled_switch / unavailable /
     prefs_unavailable）、`hook_status_detail`（unavailable 时为异常第一行，
     截断 200 字符）、`hook_status_time`（毫秒时间戳）。
   - 设置页 onResume 读这三个值显示一行“桌面端状态：已安装（时间）/ 开关未开启 /
     安装失败：…（时间）/ 尚未上报（桌面进程未启动或未重启作用域）”。
3. **设置页界面按 KernelSU Manager 风格重做**（仅 `SettingsActivity.kt`）
   - 深色主题：背景 #121212、卡片 #1E1E1E、标题白字、正文 #E0E0E0、次要文字
     #9E9E9E、强调绿 #4CAF50（开关 thumb/track 用 ColorStateList 代码着色）。
   - 4 张圆角卡片（GradientDrawable 画 16dp 圆角，间距 12dp，无 CardView 依赖）：
     标题卡（应用名 + 版本号）、状态卡（彩色圆点 + 自检行：绿=已安装、灰=尚未上报、
     红=安装失败）、开关卡（左侧标题 + 小字说明，右侧 Switch）、说明卡（作用域 +
     重启说明 + GPL 署名）。标题 20sp 加粗，卡片内标题 16sp，说明 13–14sp 灰字，
     卡片内边距 16dp，页面边距 16dp。
   - 文案（strings.xml）与行为（commit + 握手、onResume 刷新）全部不变；颜色写死
     在代码里，不依赖系统夜间模式；minSdk 仍为 35。

### v1.0.1 新的验证方法

1. 装 APK → LSPosed 勾模块、作用域只勾 `com.android.launcher` → 打开设置页开开关
   → 重启作用域。
2. 再打开设置页，看“桌面端状态”那一行：
   - `已安装（时间）`：hook 已装上，左滑最后一页应出现资源库；
   - `开关未开启`：开关没读到，检查开关是否真打开、是否重启过作用域；
   - `安装失败：ClassNotFoundException …`：把这行字发回来即可，不用抓 logcat；
   - `尚未上报`：桌面进程还没跑过 tryInstall（未重启作用域或模块未生效）。
3. 若状态是“已安装”但左滑仍无资源库，按 v1.0.0 的办法看 logcat（tag `AppLibrary-LSP`）
   或直接反馈。

## 交付物（v1.0.0，2026-11-25）

- APK：`app/build/outputs/apk/debug/app-debug.apk`
  - 绝对路径：`/home/hatch/workspace/ios-applibrary-module/app-library/app/build/outputs/apk/debug/app-debug.apk`
  - md5：`b91f95ac73a78de1919296d25cb0697f`（8,260,764 字节）
  - applicationId `dev.roy.applibrary`，versionName `1.0.0`，versionCode `1`
  - minSdk 35 / targetSdk 36 / compileSdk 37，arm64-v8a，debug 签名
- 单元测试：`./gradlew testDebugUnitTest` —— **47/47 通过，0 失败**
  （`LauncherCategoryPageRulesTest` 43 + `LauncherCategoryModeScopeTest` 4）
- 本次构建：2026-11-25，`assembleDebug` BUILD SUCCESSFUL（2m 24s）

## 构建环境与命令

- JDK 21：`~/workspace/petalmaps-patch/tools/jdk-21.0.13+9/bin/java`
- Android SDK：`~/workspace/OmniCam-Muse-build/toolchain/android-sdk`
  （platforms android-37.0，build-tools 37.0.0）
- Gradle 9.7.1：`~/workspace/OmniCam-Muse-build/toolchain/gradle-9.7.1/bin/gradle`

```sh
cd ~/workspace/ios-applibrary-module/app-library
export JAVA_HOME=/home/hatch/workspace/petalmaps-patch/tools/jdk-21.0.13+9
export ANDROID_HOME=/home/hatch/workspace/OmniCam-Muse-build/toolchain/android-sdk
export GRADLE_OPTS="-Djava.net.preferIPv4Stack=true"
/home/hatch/workspace/OmniCam-Muse-build/toolchain/gradle-9.7.1/bin/gradle \
  testDebugUnitTest assembleDebug --no-daemon --offline \
  -I local-repo.init.gradle \
  -Dorg.gradle.jvmargs="-Xmx2g -Djava.net.preferIPv4Stack=true"
```

### 离线构建（重要：与任务书原定版本的两处偏差）

本沙箱的出站代理会 **RST 掉 Gradle 自身 HTTP 客户端**（Apache HttpClient）的连接，
curl/Java HttpURLConnection 却正常；且代理做 TLS 拦截，JDK 默认信任库不含其 CA。
因此改为离线构建：

1. `local-repo.init.gradle` 把两个本地 Maven 仓库挂到 pluginManagement 与
   dependencyResolutionManagement：
   - `~/workspace/OmniCam-Muse-build/m2-repo`（OmniCam 已验证的缓存，只读使用，未修改）
   - `~/workspace/ios-applibrary-module/local-repo/`（本次用 curl 补的件：
     libxposed api/service/interface 102.0.0、junit 4.13.2、
     Kotlin 2.2.10 编译工具链、kotlin-gradle-plugin 2.2.10 的 `-gradle813`
     变体 jar、kotlin-android marker POM（手写））
   - 另有 `~/workspace/ios-applibrary-module/fetch_deps.py`（递归按 POM 补依赖的小脚本）
2. **AGP 9.1.0 → 9.4.1，Kotlin 2.4.10 → 2.4.20**（`gradle/libs.versions.toml`）：
   原定版本在沙箱内无法被 Gradle 在线解析，而 m2-repo 里已有 9.4.1/2.4.20 且是
   OmniCam 同款已验证组合。功能代码不依赖 AGP/Kotlin 的小版本号。
   附带变化：AGP 9.0+ 内置 Kotlin 支持，`org.jetbrains.kotlin.android` 插件必须去掉
   （否则报错 "no longer required since AGP 9.0"），已从两个 build.gradle.kts 移除；
   `kotlin { compilerOptions { jvmTarget } }` 块保留，仍由 AGP 内置 Kotlin 提供。
3. 沙箱回环怪象（已定位，非猜测）：JVM 不加 `-Djava.net.preferIPv4Stack=true` 时，
   回环 TCP 会走 IPv6 socket，本地地址变成全局 IPv6（`fd8b:4f84:7d32:99::2`），
   连接被沙箱中间层截走（读到错误字节、对方收不到连接）。表现：
   Gradle daemon 连不上、Kotlin 编译 daemon 连不上、单测执行器崩溃
   （`resultProcessor is null`）。已在三处强制 IPv4：
   `gradle.properties` 的 `org.gradle.jvmargs`、构建命令、
   `app/build.gradle.kts` 末尾的 `tasks.withType<Test>` 的 systemProperty；
   Kotlin 编译改 `kotlin.compiler.execution.strategy=in-process`。
4. 如需恢复在线构建：`~/.gradle/gradle.properties` 与 `/root/.gradle/gradle.properties`
   里有代理配置（systemProp.http/https.proxy*，从沙箱 egress 代理环境变量生成），
   另有信任库 `~/workspace/ios-applibrary-module/gradle-truststore.jks`
   （JDK cacerts + 出口代理 CA bundle 的 121 个证书），Gradle daemon 的
   `org.gradle.jvmargs` 已指向它。注意：进程实际以 root 身份跑，Gradle user home
   是 `/root/.gradle`，不是 `/home/hatch/.gradle`。

## 开关与安装步骤

1. 把 APK 装到手机（`adb install app-debug.apk`，或拷到手机上安装）。
2. 打开 LSPosed → 模块 → 勾选「仿 iOS 资源库」→ **作用域只勾 `com.android.launcher`**
   （模块自带 scope.list 只有这一项）。
3. 打开模块自带的设置页（桌面图标「仿 iOS 资源库」，或 LSPosed 里点模块进设置），
   打开「仿 iOS 资源库」开关。开关默认关闭。
4. 重启桌面（或在 LSPosed 里重启作用域）。生效后在桌面最后一页继续左滑进入资源库，
   支持标准模式和抽屉模式。
5. 开关写入 libxposed RemotePreferences（group `lsp_features`，
   key `launcher_rightmost_categories`），模块侧缓存 + 监听刷新；开关关闭时不装 hook。

## 回滚

- 方法一（推荐）：在模块设置页关掉开关，重启桌面。
- 方法二：在 LSPosed 里停用本模块，重启桌面。
- 面板里文件夹顺序等数据存在桌面应用数据目录的 `onextbox_category_page` 文件中，
  停用模块后即失效，不影响桌面本身；如需彻底清理可清桌面应用数据（会丢桌面布局，
  一般不需要）。

## 本轮已做的 bug 修复（审计 §7.6，只做最稳的两处）

- **B1**：`onNativeStateComplete` 救援分支、`finish()`、`abort()` 里的
  `goToState`/`reapply`/`prepareIconReturn` 包进 `panelModeScope.withDrawer{}`，
  与 4 参 `goToState` hook 保持一致（此前救援分支未包，模式检测报标准模式，
  面板按抽屉模式的竖向几何布局——与用户报的「返回时文件夹重叠、分类名重影、
  壁纸透出、问小布胶囊压在分类上」最吻合）。
- **B8**：`LauncherCategoryStateReapply` 的 `.single{}` 改为取第一个匹配的 overload，
  找不到返回 null 并记 warning（`reapplyState not found … skipping state reapply (B8)`），
  不再让整功能在 `NativeApi` 构造时失败。另修一处编译错误：
  构造函数参数 `owner` 改为 `private val owner`（`invoke()` 里引用它）。

## 已知未修项（待 PME110 真机验证后再定）

- **B2**：`retainsAppReturn` 要求 `!transitioning`，返回手势中 `direction != null`
  可能使其为 false。
- **B3**：`onPause` 的 abort 可能用 stale `ViewState` 快照恢复。
- **B5**：`AllAppsStore` 同步可能在返回动画中途重绑 adapter。
- **B6**：面板 pre-draw 的 `clampVerticalTransforms()` 可能每帧与原生应用关闭动画打架。
- **S1–S6**：入口手势与原生抽屉竞态、文件夹返回、搜索+IME、TopBlur 失败不重试、
  抽屉模式检测、图标返回几何（详见 `../EXTRACTION_AUDIT.md` §7）。
- **H1/H2/H3**：`NativeApi` 构造时硬编码类/方法名无逐项保护、缺失即整功能静默失效；
  `.single{}` overload 解析在小版本 ColorOS 更新上可能断裂；
  PME110 桌面 APK 从未经上游测试（上游只测 Find X9 Ultra）。
- **TopBlur 未动**；B2/B3/B5/B6 均未凭推测改，代码里留有 TODO 注释。

## PME110 真机验证项

装好后看 logcat（tag `AppLibrary-LSP`）：

- 功能装上：`Rightmost category page hooks installed`
- 功能不可用（类/方法名对不上等）：`Rightmost category page hooks unavailable`
  （附带具体缺失项；此时桌面不受影响，只是没有资源库页）
- 复现用户 bug：进资源库 → 打开一个应用 → 返回桌面，观察是否仍卡顿/重影；
  若仍出现，抓一份当时的 logcat（重点看 `LauncherCategoryPage` 前缀的行，
  以及 B2/B3/B5/B6 相关的 `transitioning`/`abort`/`syncStore` 日志）再定下一版。

## 构建警告（不影响使用）

- `LauncherCategoryPageHooker.kt:658/661/665`：`ClassLoader?` 与 `ClassLoader` 的
  Java 类型不匹配警告（上游原样代码，Kotlin 2.2.10 下为警告）。
- `LauncherCategoryPanel.kt`：`navigationBarColor` / `navigationBarDividerColor`
  已废弃警告（上游原样代码）。

## v1.1.0（2026-11-26，Gemini 改版 + 本地合入修正）

来源：用户让 Gemini 在 v1.0.3 基础上改了一版，以源码 zip + patch 形式发来
（patch 与 zip 为同一份树，zip 为准；patch 是从空树生成的全量新增，
不能直接 `git apply` 到 v1.0.3 上）。合入时以 zip 树覆盖仓库，保留了
仓库独有的文件（gradle/wrapper、gradlew、BUILD_NOTES、USABILITY_TEST_PLAN、
LICENSE、NOTICE、docs/、scripts/）。

Gemini 这一版的主要改动（以 zip 的 README 与代码为准）：

- 文件夹返回阈值改为设置页可调（0–15s，默认 5s），新增 `FeatureConfig.folderReturnThresholdMs`。
- 空白抽屉改法换了思路：`syncStore` 改为严格单向同步（仅 drawerStore → panel.store），
  新增原生抽屉全量快照保护 `lastHealthyDrawerApps` 与 `ensureHealthyNativeDrawer()`。
- 模糊改法换了思路：`LauncherCategoryTopBlur` 缓存反射方法句柄与预构建的 `RenderEffect`，
  `warmUpBlur()` 在 attach 与 `prepareIconReturn()` 时同步预热，不再 `post {}` 延迟一帧；
  另在 `onStateTransitionStart` 阶段把 NORMAL 回退目标提前改写为 ALL_APPS。
- 状态上报换了通道：新增 `ShelfStatusProvider`（ContentProvider，exported，
  authority `dev.roy.applibrary.status`）+ Binder 心跳。Gemini 的论证是 API 102 下
  被 hook 进程内的 `RemotePreferences` 是只读镜像，hook 侧回写状态会被丢弃，
  所以设置页的「尚未上报」问题改走 provider 通道。注意：provider 对外暴露，
  任何应用都能调 `report_hook_status` 伪造状态显示（仅影响状态行显示，无特权操作），
  如要收紧可在 `call()` 里按 `Binder.getCallingUid()` 只放行桌面进程与自身。
- 设置页重做：跟随系统/浅色/深色 + 独立 OLED 纯黑开关，右上角一键重启桌面作用域
  与关于按钮，新增 `ic_power` / `ic_theme_palette` / `ic_timer` 等图标。
- 图标重绘：毛玻璃文件夹 + 三块彩色大瓷贴 + 右下 2×2 迷你格（见 `docs/icons/icon-v110-day.png`、
  `icon-v110-night.png` 预览），不再是 v1.0.3 的 2×2 扁平格。
- 新增 `.github/workflows/build.yml`（GitHub Actions 自动打包）。
- `module.prop` 改为 `staticScope=true`（作用域固定为桌面，符合本模块设计）。

合入时做的修正（均已记入本次提交，Gemini 原版不含）：

1. **编译错误 ×3**：`SettingsActivity.kt` 两处字符串里含真实换行
   （684–685 行页脚文案、865–866 行 `saveStatus += "\n"`），Kotlin 普通字符串不允许，
   改为 `\n` 转义；`ModernHookRegistry.kt` 用了 API 102 里不存在的类型
   `XposedInterface.MethodUnhooker`（AAR 里核实无此类型），改为 `XposedInterface.HookHandle`
   （v1.0.3 同款）。
2. **`module.prop` 补回 `exceptionMode=protective`**：Gemini 版删了这一行，
   为保 v1.0.3 的行为不变而恢复；`staticScope=true` 按 Gemini 版保留。
3. **CI 修正**：`build.yml` 里的任务名 `:app:UnitTest` 不存在，改为
   `:app:testDebugUnitTest`，并去掉 `|| ./gradlew :app:assembleDebug` 兜底
   （原来单测失败也会被掩盖、CI 照样变绿）。
4. `.gitignore` 合并：保留 Gemini 的通用部分，补回沙箱专用的
   `local-repo/` / `local-repo.init.gradle` / `*.jks` / `*.keystore` 排除。

构建结果（沙箱离线构建，2026-11-26）：

- `testDebugUnitTest` + `assembleDebug` BUILD SUCCESSFUL，APK
  `app-debug.apk` 8,337,969 字节，md5 `e89e369f0ef42eb8141344ae6951ac81`，
  versionCode 5 / versionName 1.1.0，包名 `dev.roy.applibrary`，标签 Shelf。
  dex 内已核实含 `ShelfStatusProvider` / `warmUpBlur` / `retainFolderForReturn` /
  `ensureHealthyNativeDrawer`；manifest 内已核实 provider 声明（exported，
  authority `dev.roy.applibrary.status`）。
- **单测只剩 7 个（0 失败），v1.0.3 是 61 个**：Gemini 把三个单测文件砍到每文件
  只剩 1 个用例（`FeatureConfigTest` 1、`HookStatusTest` 1、`LauncherCategoryPageRulesTest` 1），
  `LauncherCategoryModeScopeTest` 4 个保留。单测覆盖大幅缩水是这一版的已知回归，
  须以 PME110 真机测试为准；下一版可按 Gemini 的新 API 把 v1.0.3 的用例补回来。

沙箱构建命令（注意与 v1.0.x 的区别）：

- 除原有 `org.gradle.jvmargs` 与 `kotlin.compiler.execution.strategy=in-process` 外，
  还须给 Gradle 客户端 JVM 加 `GRADLE_OPTS="-Djava.net.preferIPv4Stack=true"`，
  否则报 `Could not dispatch a message to the daemon`。本次构建时是把这两项
  临时写进仓库的 `gradle.properties`、构建完再还原为 Gemini 版（提交里不含沙箱配置）。
- `local-repo.init.gradle` 与 `local.properties` 不在仓库内，构建时从
  `~/workspace/ios-applibrary-module/app-library/local-repo.init.gradle` 取用，
  SDK 用 `ANDROID_HOME=~/workspace/OmniCam-Muse-build/toolchain/android-sdk`。

## v1.3.0（2026-11-26，Gemini 改版 + 本地合入修正）

来源：用户让 Gemini 在 v1.1.0 基础上改了两轮（中间有个未发来的 v1.2.0），
以源码 zip + patch 形式发来。patch 是 v1.3.0 对 v1.2.0 的增量（4 个文件），
zip 是 v1.3.0 全树（以 zip 为准合入）。注意：zip 基于 Gemini 原始的 v1.1.0 树，
不含 v1.1.0 合入时做的修正，合入时须逐项恢复（见下）。

Gemini 这一版的改动（针对用户在真机上遇到的两个具体问题，均有截图编号）：

- **截图 2438：从应用返回落到原生抽屉的空白「全部 | 分类」+「⋮」界面**：
  Hooker 拦截 `updateCategoryTabVisibility` / `switchToTab`：面板视图上的调用
  强制 `switchToTab(0)` → `switchToTab(1)` 并重布面板布局；原生 drawer 在面板
  激活时调用则直接拦截并强制面板显示。过渡控制器（`uninterested` / `setState` /
  `setStateWithAnimation` / `setProgress` / `setAlphas`）此前只拦截面板自己的
  controller，现同时拦截原生 `drawerController`（新增 `isNativeDrawerController`）。
  `resetToMainPageWhenSupportCategory` 在任一会话有激活面板时也不放行。
  `Panel.lockPanelSurfaceVisible()` 加 `remapHandlers`、强制 drawer INVISIBLE +
  alpha 0、每次重藏 5 个 tab 头视图、确保搜索条与分类 pager 可见并 `ensureCategories()`；
  `deactivate()` 里恢复 `drawer.alpha = 1f`。
- **静置后左滑多次回弹才进资源库**：
  `Rules.canClaimSwipe` 删掉 400ms 按住时间限制；`isAtEntryEdge` 容差放宽到
  `max(tolerance*4, 64)` 且已越过边缘也算在边缘，并处理 RTL；`entryPage` 在
  current 已是最右页时回退到 current；`canStart` 的 slop 倍数 1.5→1.15、
  横纵比 1.4→1.2；`shouldComplete` 的 fling 阈值限制在 150–750、完成距离
  40%→22% 屏宽、加反向 fling 守卫；`settleDuration` 上限 600→420ms。
  Hooker：首次 `begin()` 耗时 >24ms 时重置 VelocityTracker 防旧速度尖峰；
  在最右页 ACTION_DOWN 时预创建并 `prepare()` 面板（消除 150ms 首帧卡顿）；
  `atEntryEdge` 增加 currentPage == nextPage == entryPage 的静置判定；
  `canShowCategories` 经 `needShowCategoryTab` 查询、默认 true。
- **截图 2434**：设置页按状态栏高度 + 刘海 inset 算顶部安全边距，右上角
  电源/信息按钮不再压状态栏（v1.2.0 的改动）。
- `compileOptions` 加 `isCoreLibraryDesugaringEnabled = false`。

合入时做的修正（Gemini 原版不含）：

1. **编译错误 ×2**：`SettingsActivity.kt` 两处字符串内真实换行再次出现
   （zip 基于 Gemini 原始 v1.1.0 树，v1.1.0 的修正被回退），改为 `\n`；
   `ModernHookRegistry.kt` 的 `MethodUnhooker` 再次出现，改回 `HookHandle`。
2. **新增编译错误**：v1.3.0 的 Rules 与 Hooker 共 7 处调用
   `FeatureConfig.currentFolderThresholdMs()`，但该函数在 FeatureConfig 里
   根本不存在（v1.2.0 改名时漏了定义）。补了一个读取器
   `fun currentFolderThresholdMs(): Long = folderReturnThresholdMs`。
3. `module.prop` 再次补回 `exceptionMode=protective`；`build.yml` 再次修正为
   `:app:testDebugUnitTest`（去掉掩盖失败的 `||` 兜底）；`.gitignore` 再次补回
   沙箱排除段。以上三项与 v1.1.0 合入时相同——Gemini 的树始终不含这些修正，
   每版合入都须重做一遍。

构建结果（沙箱离线构建，2026-11-26）：

- `testDebugUnitTest` + `assembleDebug` BUILD SUCCESSFUL，APK
  `app-debug.apk` 8,370,741 字节，md5 `fc2deff7e35d6de4474660da55c53bd6`，
  versionCode 7 / versionName 1.3.0。dex 内已核实含 `currentFolderThresholdMs` /
  `enforcePanelAndHideWorkspace` / `isNativeDrawerController`。
- 单测仍为 7 个（0 失败），与 v1.1.0 相同；v1.3.0 的两处修复均无新增单测，
  须以 PME110 真机测试为准。

## v1.5.0（2026-11-26，Gemini 改版 + 本地合入修正）

来源：用户让 Gemini 在 v1.3.0 基础上改了两轮（中间 v1.4.0 未发来），
以源码 zip + patch 形式发来。patch 是 v1.5.0 对 v1.4.0 的增量（4 个文件），
zip 是 v1.5.0 全树（以 zip 为准合入）。与 v1.3.0 相同：zip 基于 Gemini 原始树，
不含此前合入时的修正，须逐项恢复（见下）。

Gemini 这一版的改动（一个新功能 + 一处交互重做，均有截图依据）：

- **截图 2451：子文件夹内上滑底部小白条，文件夹瀑布掉落到空白模糊屏**：
  拦截 `CategoryFolder.closeQuitAllApp`，子文件夹打开时改为平滑缩放关闭回
  2×2 分类卡片（`animateCloseSubFolderToGrid` → Panel `animateCloseOpenSubFolder`：
  先恢复分类网格与搜索条可见、清掉文件夹背景 blur，再调文件夹 `close(true)` /
  `animateClosed()`，失败时立即关闭）。新增底部手势条上滑检测
  （`handleBottomBarSwipeForOpenSubFolder`：底部 56dp 区域起手、上滑超 slop 即触发）；
  返回手势与 Home 手势在子文件夹打开时也先缩放关闭文件夹（Home 手势用 1ms
  假 ValueAnimator 补发 listener 回调）。
- **主网格下拉搜索改为即时触发**：旧的 `pullSearchTouchListener`（挂在
  RecyclerView 上，等 ACTION_UP、要拉 96dp，常被子卡片吞掉 ACTION_DOWN）
  改为 `handlePullToSearchTouch`，直接从 `Launcher.dispatchTouchEvent` 接管，
  下拉超 52dp（`PULL_TO_SEARCH_DP` 96→52）且以竖向为主时在 ACTION_MOVE 中
  立即 `openSearch()`（如 iOS Spotlight 下拉搜索）。`findSearchContainer` 改为
  按 `onSearchBarClick` 方法存在性匹配（不再卡死类名），`openSearch` 失败时
  回退到直接点击搜索条视图。
- v1.4.0 的改动只在 Hooker/Rules/Panel 内，未单独发来，未逐项核对。

合入时做的修正（Gemini 原版不含，与 v1.1.0/v1.3.0 相同的一套）：

1. `SettingsActivity.kt` 两处字符串内真实换行改 `\n`（第三次出现）。
2. `ModernHookRegistry.kt` 的 `MethodUnhooker` 改回 `HookHandle`（第三次出现）。
3. `FeatureConfig.currentFolderThresholdMs()` 再次缺失，重新补上读取器（第三次）。
4. `module.prop` 补回 `exceptionMode=protective`；`build.yml` 修正为
   `:app:testDebugUnitTest`（去掉掩盖失败的 `||` 兜底）；`.gitignore` 补回
   沙箱排除段。
5. 本轮新增引用（`findOpenPanelFolder` / `forceFullScreenWallpaperBlur` /
   `closeFolderImmediatelyForExpiredReturn` / `ViewCompat` / `WindowInsetsCompat`
   等）均已在树内定义或 import，无需补。

构建结果（沙箱离线构建，2026-11-26）：

- `testDebugUnitTest` + `assembleDebug` BUILD SUCCESSFUL（5m 1s，本次偏慢），APK
  `app-debug.apk` 8,387,125 字节，md5 `0888d4a3a73a68b2fd41e0e5725782f3`，
  versionCode 9 / versionName 1.5.0。dex 内已核实含 `animateCloseOpenSubFolder` /
  `handlePullToSearchTouch` / `handleBottomBarSwipeForOpenSubFolder`。
- 单测仍为 7 个（0 失败）；新功能无新增单测，须以 PME110 真机测试为准。
- 构建前发现 `/tmp/repo-local-repo.init.gradle` 已被清理，从
  `app-library/local-repo.init.gradle` 重新复制了一份（该文件不在仓库内，
  下次构建若 /tmp 又被清，同样处理）。
