# 从应用返回桌面“卡一下 / 画面重叠”——根因分析（静态审计）

- **对象**：`~/workspace/ios-applibrary-module/upstream`（ONextBox commit `0e7eaaa`），只读审计，未改上游文件。
- **现象**：用户 2026-11-25 在资源库打开应用再返回桌面时画面卡一下；故障截图（`~/workspace/user/files/2343_1_5im2.jpg`）显示分类文件夹互相重叠错位、分类名叠字、壁纸透出、“问小布”胶囊压在分类上、部分图标疑似双份偏移。
- **方法**：通读 `LauncherCategoryPageHooker.kt`（1387 行）、`LauncherCategoryPanel.kt`（613 行）、`LauncherCategoryPageRules.kt`（126 行）的返回链路。未在 PME110 真机验证，未读 logcat，未拿到 PME110 桌面 APK 的 dex——凡是依赖真机状态的结论下面都标了“待真机判别”。
- **结论先说**：最可能的根因是**返回先落到 NORMAL、再由 `onNativeStateComplete` 二次改道 ALL_APPS**，中间那一帧桌面与资源库两个副本同时可见；其次是**返回手势中途把 `launchedFromPanel` 提前清掉**导致改道根本不发生。两者都直接对应截图症状。下面按可信度排序，每条都给了在现有 HookLog 里判别的办法（不用加新钩子、不用向用户要 logcat——等用户下次发诊断包时对一下这几行即可）。

## 0. 先讲清结构：为什么“两个面板”会同时出现

`LauncherCategoryPanel.prepare()`（Panel L81-135）把 `all_apps` layout **再 inflate 一份**，以 `parent.addView(apps, parent.indexOfChild(drawer) + 1)`（Panel L115）叠在原生抽屉上面。也就是说同一时刻存在**两个内容相同的副本**：原生 `drawer` 和独立 `apps`。

- `activate()`（Panel L140-163）：`drawer.visibility = INVISIBLE`，面板接管。
- `deactivate()`（Panel L165-184）：`apps.visibility = INVISIBLE`，`drawer.visibility` 恢复。

任何一个让状态短暂落在 NORMAL、而面板还没藏好（或抽屉已恢复可见）的帧，两个副本就会以不同偏移同时画出来——这正是截图里“文件夹重叠、图标双份、分类名叠字”的结构成因。壁纸透出 + “问小布”胶囊压在分类上，则是同一帧状态为 NORMAL 的证据：NORMAL 下 workspace scrim 是透明的（见 Hooker L562-567 的 `getWorkspaceScrimColor` / `drawOnScrim` hook 只在面板态下改 scrim），工作区覆盖层（胶囊、热座、指示器）也随之可见。

## 1. 头号嫌疑：返回先落 NORMAL，`onNativeStateComplete` 再二次改道（A）

### 返回改道的完整链条（五处都依赖同一个谓词）

`retainsAppReturn`（Hooker L782-784）=

```kotlin
LauncherCategoryPageRules.retainAppReturn(hasActivePanel, openedFromEdge, launchedFromPanel, changingState || direction != null)
// Rules L16-17：panelActive && enteredFromEdge && launchedFromPanel && !transitioning
```

五处改道点，任一处在判定瞬间谓词为假，返回就先落 NORMAL：

| 位置 | 作用 |
|---|---|
| Hooker L222-240 | quickstep `r3` 的 home 返回目标方法：`retainsAppReturn` 才返回 `ALL_APPS`，否则走原生。整个安装包在 `runCatching` 里，失败只记 `HookLog.w("Category gesture return target unavailable")`，功能继续跑——**PME110 上这处 hook 是否装上，静态无法确认**（依赖 `com.android.quickstep.r3` 存在，或 DexKit 按字符串 `"resetFullscreenProgress, state ="` 能定位到方法）。 |
| Hooker L199-202 | `StateManager.getRestState`：`retainsAppReturn` 才返回 `ALL_APPS`。 |
| Hooker L446-448 | `Launcher.isBackToAllApps`：`retainsAppReturn` 才返回 true。 |
| Hooker L177-196 | `StateManager.goToState(4 参)`：`shouldReturnToPanel`（L1205：`state === normal && retainsAppReturn`）才把目标改写成 `ALL_APPS`。 |
| Hooker L204-216 | `createAnimationToNewWorkspace*` / `goToStateAnimated` / `goToToggleStateWithSpringStart`：同上改写。 |

### 兜底分支就是第二段过渡

`onNativeStateComplete`（Hooker L1176-1196）：

```kotlin
if (!changingState && state === normal && retainsAppReturn) {
    // Completion may still target NORMAL; restore the standalone page in the same frame.
    api.goToState.invoke(manager, allApps, false)
    api.reapply.invoke(manager)
    panel?.prepareIconReturn()
    return
}
if (!changingState && (state === normal || state === OVERVIEW) && !retainsAppReturn) {
    ... panel?.deactivate(); openedFromEdge = false ...
}
```

注释自己承认了“仍可能先落 NORMAL”。一旦走第一分支，**一次返回手势里发生两次状态提交**：NORMAL 已提交并画了一帧（壁纸透出、胶囊出现、抽屉副本可见），随后 `goToState(ALL_APPS)` + `reapply` 再把面板贴回来——两帧在一次返回动画里叠加，就是用户拍到的那一帧。`prepareIconReturn()`（Panel L492-503）此时还会对 `apps` / 文件夹强行 `measure()` + `layout()`，与 RecyclerView 自己的布局打架，加重错位。

### 真机判别（只看已有日志，不用新钩子）

- 若一次故障返回里出现 `Category native state end: state=NORMAL, return=true` 后紧跟 `goToState(ALL_APPS)`，且**没有** `Category app return target: ALL_APPS` / `Category app return animation: ...`——A 成立，且 r3 预选或 4 参改道在 PME110 上没生效。
- 若连 `Category gesture return target unavailable` 都出现——r3 hook 在 PME110 上根本没装上，A 的上游原因即在此。
- 若五处改道日志齐全仍出故障——A 排除，往下看 B、C。

## 2. 二号嫌疑：`launchedFromPanel` 在返回中途被提前清掉（B）

武装点在 `onStartingPanelActivity`（Hooker L1198-1203）：从面板打开应用时置 `launchedFromPanel = true`，并 `setRestState(ALL_APPS)`。但 `handle()` 的 ACTION_DOWN 分支（Hooker L826-832）会提前解除武装：

```kotlin
// App return gestures also dispatch desktop touches; do not clear the return target early.
if (launchedFromPanel && hasActivePanel && api.getState.invoke(manager) === allApps &&
    api.isPanelTouch(activity)) {
    launchedFromPanel = false
    returningFolder = null
}
```

`isPanelTouch`（Hooker L626-643 → Rules L19-20）要求 `appClosing == false && returnGestureActive == false`。这两个查询都是可选的：

- `AnimStateQueryUtil.isAppClosing`（Hooker L615-618）找不到时 `appClosing = null`，此时 `null == false` 为假，守卫成立——**安全方向**。
- 但如果 PME110 上该方法存在、且在“应用窗口已关、StateManager 尚未完成回切”这个窗口里已经返回 false，同时 `OplusRecentsViewImpl.isGustureActive`（注意原生拼写 `isGustureActive`）或兜底的 `isAppAnimRunning` 也返回 false，那么返回手势自身派发的一次 ACTION_DOWN 就会清掉 `launchedFromPanel`。此后 `retainsAppReturn` 恒假，返回落 NORMAL 并走 `onNativeStateComplete` 的第二分支 `panel?.deactivate()`——资源库直接消失回桌面（若用户下次看到的是桌面而非重叠画面，就是 B 的表现）。

**修复方向**：解除武装的条件应再加一道“本次返回过渡已结束”的确认（例如 StateManager 已稳定在 ALL_APPS 且 `isAppClosing` 连续两次为 false），而不是单次 ACTION_DOWN + 单次查询就清；或者把清除推迟到一次确认的面板内点击之后。判别日志：`Category app return released by panel touch` 若出现在故障返回的手势流里，B 成立。

## 3. 三号嫌疑：原生返回动画进行中，模块动画被 `abort()` 截断（C）

`onStateTransitionStart` hook（Hooker L154-162）先调 `session.onNativeStateChange` 再 `chain.proceed()`。`onNativeStateChange`（Hooker L1170-1175）：

```kotlin
if (changingState) return
if (ownsGesture) abort(restoreState = false)
```

场景：用户刚滑进资源库、模块自己的 settle 动画（`settle()`，Hooker L1064-1100，时长 120–600ms）还没跑完就做返回手势。此时 `ownsGesture`（`direction != null || animator != null`）为真，`abort(restoreState=false)` 取消 animator 并 `restoreViews()`（把 workspace/apps 的 translation/alpha/scale 恢复到 `begin()` 时的快照，Hooker L1351-1367 `ViewState`），但 `finish()` 永不执行——`openedFromEdge`、`launchedFromPanel`、`changingState` 的收尾状态全靠 `abort` 的 finally 块兜底，且 `restoreState=false` 时不做 `goToState`。面板可能留在一个快照恢复后的陈旧偏移上，正好撞上原生返回动画的第一帧。

另外 `retainsAppReturn` 里的 `transitioning` 参数就是 `changingState || direction != null`——**在模块动画尚未结束的窗口里，返回改道谓词恒为假**，A 与 C 在此处交汇：刚进库就返回，几乎必然先落 NORMAL。

**修复方向**：`onNativeStateChange` 里不要无条件 `abort`；若原生过渡目标是 ALL_APPS 且面板处于返回武装态，应让模块动画自然 `finish()`（或等一个 `settle` 完成）再交棒。判别：故障是否只在“刚进库立刻返回”时出现。

## 4. 同批扫出的其他问题（用户说“八成还有其他的 bug”）

按影响排序，均为静态读到的、抽取时顺手可修的：

1. **`syncStore` 在返回动画中途重绑列表**（Hooker L341-360，Panel L266-284）。`AllAppsStore.notifyUpdate` / `OplusAllAppsStore.setApps` 每次都被 hook 并调 `session.syncStore()`，进而对面板 store 调 `setApps`。返回过程中原生加载器可能重新绑定应用，触发 adapter 重绑 + RecyclerView 重布局——文件夹视图在动画中途被重新排布，是“文件夹重叠、图标双份”的另一条独立成因。修复方向：返回过渡进行中（`launchedFromPanel` 且 StateManager 不在 ALL_APPS 稳态）暂缓 `syncStore`，等 `onNativeStateComplete` 后再同步一次。
2. **`LauncherCategoryStateReapply` 的 `single` 会抛异常**（Panel 依赖，`LauncherCategoryStateReapply.kt` L12-15）。前三个签名找不到时回退到 `methods.single { (boolean, int) }`——PME110 的 StateManager 若有多个该签名的方法，直接抛异常；而它是 `NativeApi` 构造期解析的（Hooker L609，无逐项 try/catch），一抛就导致整个 `hook()` 失败、功能整体静默关闭（Hooker L575-579 的兜底会卸掉全部 hook）。审计 §2.5 已提过，此处确认它与返回 bug 同属“PME110 适配”范畴，抽取时应改成 `firstOrNull` + 明确降级。
3. **每帧 pre-draw 强制归零垂直变换**（Panel L321-329 `clampVerticalTransforms` + L~70 `layoutListener`）。面板激活期间每次 pre-draw 都把 `apps_view_translate` 等的 `translationY/scale` 拉回 0/1——这是面板自己的副本，不直接打原生动画，但它与 `prepareIconReturn` 的强制 `measure/layout`、以及 `applyFullLayout`（Panel L330-480）里大量直接改 `layoutParams` / `padding` 的操作叠加，在返回那一帧里会产生多次布局抖动。修复方向：返回过渡期间暂停 `layoutListener` 的 `applyLayout()`，只保留 insets 变化时的那一次。
4. **`closeQuitAllApp` 的文件夹保留只看同一文件夹**（Hooker L426-436 + L1206-1207）。`retainExpandedFolder = retainsAppReturn && returningFolder === folder`——从文件夹内打开应用再返回时才保留；若用户是从文件夹外的图标进应用、文件夹却是展开态，返回时文件夹照常关闭。结合 `releaseClosedFolder`（Panel L209-231）会 `(folder.parent)?.removeView(folder)`，展开态文件夹的关闭动画节点可能被提前摘掉。属体验类问题，优先级低于 A/B/C。
5. **`deoptimize` 失败只记日志**（Hooker L399、L442-445、L460）。`getFirstMatchForAppClose`、`onNewIntent`/`closeOpenFolder` 的反优化失败时对应功能静默退化——返回动画找图标几何（`prepareIconReturn` / `recordIconGeometry`，Hooker L459-468）可能拿到错误目标。抽取版应在安装期把三处 `deoptimize` 结果汇总进一次启动自检，而不是只写日志。

## 5. 抽取版建议的修法清单（随独立模块一起做，不动上游）

- [ ] A：把返回目标改写从“五处各自查谓词”收敛到**状态提交前最后一道关口**（`onStateTransitionStart` / `goToState` 4 参处以 `retainsAppReturn` 的快照为准），并在 r3 hook 不可用时记一条启动期可见的降级说明；`onNativeStateComplete` 的 NORMAL→ALL_APPS 二次改道改为在**同一帧内**完成（先 `goToState` 再放行绘制，或在过渡开始前就把目标定死），避免 NORMAL 帧先行上屏。
- [ ] B：`launchedFromPanel` 的清除加“返回过渡已结束”确认，不再单凭一次 ACTION_DOWN + 单次 `isPanelTouch`。
- [ ] C：`onNativeStateChange` 在面板武装返回时不 `abort` 模块动画，改为等待 `settle` 完成再交棒；`retainsAppReturn` 的 `transitioning` 判断应区分“模块自身过渡”与“原生返回过渡”。
- [ ] 1：`syncStore` 在返回过渡期间暂缓，完成后补一次同步。
- [ ] 2：`LauncherCategoryStateReapply` 的 `single` 改 `firstOrNull` + 降级。
- [ ] 3：返回过渡期间暂停 `layoutListener` 的 `applyLayout()`。
- [ ] 5：三处 `deoptimize` 结果汇总进启动自检。

## 6. 未验证项（抽取/真机时必须先核）

- `com.android.quickstep.r3` 及其返回目标方法在 PME110 桌面 dex 里是否存在；DexKit 字符串 `"resetFullscreenProgress, state ="` 是否能定位到它。
- `AnimStateQueryUtil.isAppClosing` / `isAppAnimRunning` / `OplusRecentsViewImpl.isGustureActive` 在 PME110 上是否存在、返回时序如何。
- `StateManager.reapplyState` 在 PME110 上的重载情况（是否触发第 4 条的 `single` 异常）。
- 以上三项均无需用户抓日志：等用户下次在 PME110 上复现并随手发诊断包时，对照 §1–§3 的日志行即可判别；或在抽取版里把这三处解析结果写进启动自检页。
