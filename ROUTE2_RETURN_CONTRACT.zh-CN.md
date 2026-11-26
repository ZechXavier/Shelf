# 原生启动与返场：仅观察已发生的 OEM 事务

适用：本地分析的 ColorOS Launcher 17.3.12。此处是后续验收合同，不是让 Shelf 接管应用启动或 Home 的实现；没有写入型 Hook、功能发布或手机测试。

## 不把 OEM 内部方法当探针

| 核实到的路径 | 合同 |
|---|---|
| `ItemClickHandler.onClick` 检查原始 View 有 window token，Launcher context 有效、桌面切换完成。分类和常规应用通过宿主的 `AppInfo`/`WorkspaceItemInfo`，搜索动作可能有独立启动路径。普通 `startAppShortcutOrInfoActivity` 在调用具体启动之后无条件返回 true；`Launcher.executeIconLaunch` 可先排队。 | 原始点击、原生接受请求、原生任务真实到前台是三个事实。保留每条原生路径，不重发 Intent，也不把返回 true、onPause 或同包窗口当成完成。 |
| `BaseQuickstepLauncher` 245–256 在启动 options 添加原生 cookie 和 source display；`getLaunchCookie` 674–735 有写入全局辅助器的副作用，弱 cookie 还会退化成哨兵。OEM `StartActivityCookieHelper` 主要按包改写候选。 | 只有能够从**原生已经发出的启动**和任务观察关联出同一 cookie/代次，且完整 ComponentName 和 UserHandle 一致，才构成关联。不能为了观测主动调用 helper、匹配包名、构造 cookie 或靠毫秒间隔猜测。 |
| 实际覆盖 `com.android.launcher.Launcher.getFirstMatchForAppClose(int,String,UserHandle,boolean)` 5186–5282 会选分支，可能把文件夹翻页、生成图标；常规 all-apps 查找也会关闭文件夹、滚动或淡入，查找不是 getter。`Launcher3` 基类条件与具体 OEM 覆盖不同，不能只读最后一个 boolean 推来源。 | 验证只观察原生已发生调用的一次结果，不调第二遍、不写返回值、不将命中其它视图误报成元图标。常规 Home、搜索和应用抽屉都有不同的原生路径。 |
| `QuickstepTransitionManager.findLauncherView`、Quickstep Home 手势、`FloatingSurfaceView.updateIconLocation` 是不同事件流；后者会隐藏或恢复图标并改 SurfaceControl。`AppCloseAnimatorCreator.create` 可能 cancel/reapply 宿主 StateManager，并使用已有的 native animation record。 | 不能合并成一个“返场动画”或者为了读取信息在回调外主动触发。实际 source icon 与 native animation delegate 也可能不一样。只能关联真实动画请求、原有 window/目标有效性和正常 noncancel 终态。 |

## 实验室证据的最窄模型

- **外层先证明可用**：第一次 Home 和默认抽屉实验已完成，对这项未通过时不上架、不安装任何带启动或返场 Hook 的产物。来源必须是后续独立证明的同一分类会话；默认抽屉请求或确认本身不能冒充分类来源。
- **启动**：同一窗口代次、原生绑定对象身份、完整组件 + user、原始请求 token。真实 Task/task generation 与那次原生 cookie 同时出现才报告前台已观察。若应用切换、工作资料事件、布局更换或无法读证明，丢弃而不是用启动时间猜测。
- **返回**：原生请求观察出的 animation/Surface session 与真实 task 对上，使用原生选定且仍有效的 View/tag 验证 icon；只接受未取消的真实结束，再确认原默认桌面得到 focus/resume、这次之后实际呈现一帧。显式 OEM 普通返场是允许的降级；单个 null 或不确定不是对降级的正面证明。
- **输出/隐私**：只输出分类结果、原因及有限相对耗时；不输出原始应用、用户、组件、task ID 或搜索词。`Route2JourneyEvidence` 只识别这些证据，既没有宿主调用，也不能主动补齐丢失证据。当前连观察式注册也未启用。

下一步要区分：原生返回到了 Launcher 的哪种内容状态，还是确实回到同次 Shelf 分类的正确图标。前者不依赖 Shelf，可作为基线；后者要真实分类会话与同一启动链完整，不能用独立单元测试替代。
