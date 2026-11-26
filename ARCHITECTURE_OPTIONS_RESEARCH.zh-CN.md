# Shelf 路线二／三：开源架构调研与建议

本次工作为技术路线研究，没有替换手机安装，也没有把公开 Launcher 源码当成 ColorOS 兼容性证明。结合现有真机证据，建议以 **Shelf 自有内容 + 宿主单一系统转场所有者** 为主线；路线二作为有明确通过条件的原型。普通应用启动、系统 Home、侧边 Back、概览和快速切换应分别验证。

## 一、读到的实现及可迁移内容

### 1. AOSP：StateManager 是整个 Launcher 的状态协调者

StateManager 首次从容器收集并缓存 StateHandler 数组，非动画切换按 start → handlers.setState → end 同步执行，用户控制动画由同一管理器建立并处理取消、稳定状态与完成。重设目的地、替换 handler 和 reapply 都有全局影响。它没有外部动态页面注册合同。

**可迁移**：宿主全局状态只有一个提交者；业务事件和视觉子状态分开；同一次交互贯穿准备、推进、取消与完成。`getState()` 不等于状态已经稳定。更合适的转场原型应把用户手势接入一次 host transaction，避免先在 Shelf 播完再额外提交另一套重状态。

**需要验证**：ColorOS 17.3.12 是否保留这些方法合同、支持可控动画及怎样重入。给 StateHandler 缓存数组添加项、构造新 LauncherState 都不是经过证明的插件机制。

来源：[AOSP Android 15 StateManager](https://android.googlesource.com/platform/packages/apps/Launcher3/+/refs/tags/android-15.0.0_r1/src/com/android/launcher3/statemanager/StateManager.java)。

### 2. AOSP／Lawnchair：单一抽屉的内容是一起接线的

AOSP Android 16 ActivityAllAppsContainerView 持有 AllAppsStore、MAIN/WORK/SEARCH 的 AdapterHolder 和搜索转换控制器；搜索结果绑定会触发搜索态动画，切换结束更新内容可见性，并在需要时延后重绑适配器。AllAppsTransitionController 的 setProgress 还会触发系统 UI 更新；setupViews 绑定 scrim、视图及 MultiValueAlpha／MultiPropertyFactory。

Lawnchair 保持同一 All Apps 容器、数据源和搜索初始化合同。其分页类沿用个人／工作资料语义。tab 的编号、页面选择与 active recycler 有业务含义，不能据此推导外部任意页面可动态注册。

**路线二的合理形态**：保留宿主那一个 container/controller，在其已验证的分类内容层扩展；搜索、结果、folder 生命周期仍由同一个所有者协调。**适用条件**：能在少量、精确的内容入口和转场入口完成扩展；仍然需要两套 controller 或反复替换 Activity 字段时，这个原型没有证明路线二成立。

来源：[AOSP ActivityAllAppsContainerView](https://android.googlesource.com/platform/packages/apps/Launcher3/+/refs/heads/android16-release/src/com/android/launcher3/allapps/ActivityAllAppsContainerView.java)、[AllAppsTransitionController](https://android.googlesource.com/platform/packages/apps/Launcher3/+/refs/heads/android16-release/src/com/android/launcher3/allapps/AllAppsTransitionController.java)、[Lawnchair 固定版本容器实现](https://github.com/LawnchairLauncher/lawnchair/blob/505dbc40e6154c05158b5d0271c45f6a885a411b/src/com/android/launcher3/allapps/ActivityAllAppsContainerView.java)。

### 2a. Neo Launcher：路线二存在完整接线的正例

Neo Launcher 固定提交 `77f7e9ed5` 的 `rebindAdapters` 为水平抽屉布局提供完整分支：将原有应用列表、同一 AllAppsStore、DeviceProfile、adapter provider 交给 HorizontalAppsView，再将当前页 RecyclerView 回填 MAIN holder；旧图标容器解除注册，新容器与搜索容器随后重新注册。活动 RecyclerView、搜索结果可见性与 insets 也分别适配。Lawnchair 的 LawnchairAlphabeticalAppsList 则在模型投影中加入文件夹项，并保留资料空间分支。

这说明“共享原生数据和控制器、替换内部内容策略”有实际实现可借鉴。Neo 的水平布局是抽屉内部布局，桌面最右侧入口和系统白条还需另外证明。它们通过源码构建完成接线，Shelf 注入模块要找到等价、稳定的插槽，才能采用同样的设计。

来源：[Neo 容器内容接线](https://github.com/NeoApplications/Neo-Launcher/blob/77f7e9ed56277f30c8a63d9e40ef57ae92faeb5d/src/com/android/launcher3/allapps/ActivityAllAppsContainerView.java#L640-L762)、[Lawnchair 文件夹投影](https://github.com/LawnchairLauncher/lawnchair/blob/505dbc40e6154c05158b5d0271c45f6a885a411b/lawnchair/src/app/lawnchair/allapps/LawnchairAlphabeticalAppsList.kt#L79-L123)。

### 3. Lawnchair：侧页依赖明确的滚动与生命周期协议

LauncherOverlayPlugin 明确用于 -1 内容页。LauncherOverlayManager 定义窗口 attach/detach、Activity start/resume/pause/stop/destroy、打开/隐藏、滚动进度、MotionEvent、fling velocity 及回传进度。

**可迁移**：Shelf 内容与桌面边界之间设计一个小而明确的协议；侧页从宿主得到进度和生命周期，同时报告自己的终态。这是“扩展点”的具体参照。

**限制**：该接口主要面向 -1 页，代码说明的是左端（RTL 时相反）越界；它没有保证 ColorOS 的物理右侧入口或系统返场落点。不能直接占用负一屏／Google feed 或假定 ColorOS 实现了这个插件接口。

来源：[LauncherOverlayPlugin](https://github.com/LawnchairLauncher/lawnchair/blob/012020abf57ab82c415544415f057c201e9f82e5/src_plugins/com/android/systemui/plugins/LauncherOverlayPlugin.java)、[LauncherOverlayManager](https://github.com/LawnchairLauncher/lawnchair/blob/012020abf57ab82c415544415f057c201e9f82e5/src_plugins/com/android/systemui/plugins/shared/LauncherOverlayManager.java)。

### 4. Kvaesitso：自有应用仓库和独立搜索

AppRepository 从 LauncherApps 读取启动项和 profile，接收添加、删除、改变、挂起和快捷方式事件，以 Flow 发布列表，搜索在后台 dispatcher 处理并输出结果；UI 无需依赖另一个抽屉的私有搜索控件才能获得应用匹配。Lawnchair AppSearchProvider 也将应用匹配、隐藏项过滤和结果对象独立于显示容器。

**路线三的合理形态**：AppKey 使用 ComponentName + UserHandle，快捷方式再加 shortcut ID；应用快照派生分类和搜索结果，异步结果带模型／查询代次，过期结果丢弃。UI 只绑定已准备好的数据；布局和排序不进滑动关键帧。ColorOS 私密空间、隐藏／暂停应用、系统图标主题等需要尊重实际权限与策略，不能把 getActivityList 当作所有用户数据的完整列表。

来源：[Kvaesitso AppRepository 固定版本](https://github.com/MM2-0/Kvaesitso/blob/ecded36784172c6e072b015dc045251885849299/data/applications/src/main/java/de/mm20/launcher2/applications/AppRepository.kt)、[Lawnchair AppSearchProvider 固定版本](https://github.com/LawnchairLauncher/lawnchair/blob/012020abf57ab82c415544415f057c201e9f82e5/lawnchair/src/app/lawnchair/search/algorithms/engine/provider/apps/AppSearchProvider.kt)。

### 5. Quickstep：窗口返场有真实的图标协议

LauncherSwipeHandlerV2 在 HOME 的 HomeAnimationFactory 中取得 launch cookie、task/profile 与可用的 workspace View，再选择图标、widget 或通用返回。图标路径使用 FloatingIconView、目标矩形、尺寸就绪、位置变化、结束和取消；PiP／分屏等会采用其他路径。对应的 LauncherActivityInterface 会把 HOME、RECENTS、NEW_TASK/LAST_TASK 分别映射到不同的宿主状态。

QuickstepTransitionManager 的 ActivityLaunchOptions／launch runner 还可能依赖 View 的 ItemInfo tag、同一 ClassLoader 的类型和 launch cookie。Shelf 的 DTO 不能直接冒充宿主接受的 ItemInfo。`startMainActivity` 的 sourceBounds 能描述启动区域，但不能单独建立所有 Home/关闭返场合同。

**路线三的关键**：ColorOS 适配器负责创建有效的启动来源描述，以及响应真实的返场目标请求。应用开关、Back 退出与系统 Home 分别确认实际入口。原生 Launcher／Quickstep 负责系统窗口动画，Shelf 负责自己的图标／卡片／文件夹几何；同一属性需要多个贡献时采用清晰的通道组合，不在不同回调中互相覆盖。

**限制**：AOSP 类名和方法是参考实现；ColorOS 私有动画可能走其它入口。普通 APK 没有因采用这些类就接管系统白条的能力。独立内容嵌在宿主 NORMAL 下也不能自动保留侧页或把 Home 变成收文件夹。第三方默认桌面的 FallbackSwipeHandler / GestureNavContract 是另一条系统协作路径，不能拿来替换注入系统桌面的合同。

来源：[Android 17 LauncherSwipeHandlerV2](https://github.com/aosp-mirror-neo/platform_packages_apps_Launcher3/blob/android-17.0.0_r1/quickstep/src/com/android/quickstep/LauncherSwipeHandlerV2.java)、[Android 17 StableViewInfo](https://github.com/aosp-mirror-neo/platform_packages_apps_Launcher3/blob/android-17.0.0_r1/src/com/android/launcher3/util/StableViewInfo.kt)、[QuickstepTransitionManager](https://android.googlesource.com/platform/packages/apps/Launcher3/+/refs/heads/main/quickstep/src/com/android/launcher3/QuickstepTransitionManager.java)、[ActivityContext](https://android.googlesource.com/platform/packages/apps/Launcher3/+/refs/heads/main/src/com/android/launcher3/views/ActivityContext.java)、[FallbackSwipeHandler](https://android.googlesource.com/platform/packages/apps/Launcher3/+/refs/heads/main/quickstep/src/com/android/quickstep/FallbackSwipeHandler.java)。

## 二、路线推荐

| 维度 | 路线二：单一原生内容扩展 | 路线三：自有内容 + 宿主适配 |
|---|---|---|
| 原生功能复用 | 原生分类／搜索／样式可复用较多，但带完整隐藏契约 | 自己实现分类、搜索、文件夹交互，系统级能力按合同接入 |
| 状态复杂度 | 宿主状态与内部内容仍需分开；入口来自哪种手势必须保存 | Shelf 内部可完全建模；系统 Home／概览边界仍须适配 |
| 版本维护 | 依赖 ColorOS 内容实现、holder、adapter、搜索等私有细节 | 依赖更窄的嵌入、输入、数据策略与系统动画边界 |
| 性能可控性 | 受原生分类和重绑行为影响，需要证明状态切换代价 | 绑定／布局／缓存自己控制，但自建 UI 也必须实测 |
| 当下建议 | 做短而有验收条件的能力原型 | 推荐的长期主线，先证明宿主边界再做完整 UI |

建议把可移植的 Shelf 内容核心与 ColorOS17.3.12 适配器分开。外观继续服务 iOS 风格资源库；数据、页面内动画和搜索可独立测试。物理上仍可嵌在现有 Launcher Activity 内。首版可以采用 Views + RecyclerView，复用现有 View-based 的几何与窗口合同；这是一项控制迁移成本的选择，不代表 Compose 有普遍性能劣势。

## 三、先交付的验证原型

1. **宿主合同实验**：旧的克隆和全局状态补偿代码在实验模式下互斥停用。检查 17.3.12 的真实 ClassLoader、侧页滚动、Home/概览决策、动画目标与取消／完成。记录能力，明确哪些对象可以借用及谁负责归还。原生抽屉继续是它自己的单实例。
2. **同一最小内容，比较两种接入**：两个图标、一张可展开卡片；路线二放到已验证的原生分类内容层，路线三放到自有侧页。分别跑手势取消／快速反向、普通图标启动返场、文件夹白条收起、再次 Home 和概览。不能只测静态截图或一次成功进入。
3. **通过后迁移完整功能**：组件／用户稳定键应用仓库 → 分类快照 → 可取消本地搜索 → 文件夹几何与动画 → 主题／模糊。每项都有故障状态、取消状态和数据更新测试。屏幕旋转、工作资料锁定、卸载、模块停用和进程重建纳入回归。
4. **发布门槛**：无空白抽屉、无遗留不可见内容、无跨事务改写；系统概览和快速切换正常；关键动作的帧追踪与原生／旧版有可重复对照。若图标目标缺能力，应说明并完整采用宿主可用回退，而不是猜一个图标位置。

路线决策的关键证据是“三个核心闭环在 17.3.12 上成立”，不是抽屉功能看起来已经有很多。现有日志、录屏与 FrameTimeline 用作回归基线；本轮未实现新架构、未生成新 APK。

## 四、参考边界

AOSP／Lawnchair／Kvaesitso 都能给出具体职责划分；它们拥有各自完整的 Launcher 源码，Shelf 是注入模块，因此可采用设计和数据模型，但实际扩展点仍需核验 ColorOS APK。源码借用时按对应目录文件许可证核对，保留版权和必要声明；本轮仅调研，没有移植这些项目的代码。
