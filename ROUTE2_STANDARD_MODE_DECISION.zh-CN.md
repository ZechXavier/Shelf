# 标准桌面的原生入口边界：现阶段不满足路线二

目标固件为本地 17.3.12 APK，SHA-256 `af89139f18857f5c9e130cd492f08dc1a3e26b131aec74490432b2c590ac972e`。未读取本机运行时 Feature/DeviceConfig，不把 OEM 编译默认值当作用户设备实际配置。结论只覆盖已核实的入口，不声称所有未来固件都不支持。

| 路径 | 为什么不是当前路线二的标准模式入口 |
|---|---|
| 主桌面 `showAllAppsFromIntent`／`goToState`／纵向控制器 | 前者真的切成 Drawer；后两者在普通 Standard 桌面不给 ALL_APPS。不能用 Overview、返场特例、伪造 mode 或改 startup loader。细节见 [原生入口决策](ROUTE2_NATIVE_ENTRY_DECISION.zh-CN.md)。 |
| Taskbar All Apps | `TaskbarUtils.showAllApps` 1035–1069 和 `AllAppsActivityContextManager` 20–25、47–72 依赖已启用的任务栏能力，有独立 LauncherActivityContext / controller。`OplusTaskbarAllAppsController` 478–525 和 `TaskbarAllAppsContext` 106–117 创建独立的窗口、drag layer、All Apps 容器与原生 store；容器不覆盖分类能力。不是主抽屉单实例。 |
| Secondary HOME | Manifest 声明的是独立的次屏 HOME Activity。`SecondaryDisplayLauncher` 94–102、124–135、245–312 有独立窗口和 All Apps 视图与 store。共用 LauncherModel 不代表共用原生 surface。不能把它拉到手机主屏。 |
| 桌面的聚类视图 | `OplusLauncherAllAppsContainerView` 2357–2363 构建 `ClusterAppsContainer(this)`。`ClusterAppsContainer` 98–162 用同原容器的数据并切换原生子布局；它依赖先进入 ALL_APPS，不能作为模式外入口。 |
| DeviceSearch / 全局搜索 | `ENABLE_DEVICE_SEARCH` 默认值不是运行时判定；原生 `setSearchResults` 对非空查询要求 ALL_APPS。全局搜索是不同的入口与体验。不能补调搜索初始化或把搜索结果当分类。 |
| 助手或浏览器 overlay | 已有的外部客户端与手势策略，不是空余分类插槽。替换用户的助手或浏览器会改变原来的桌面行为。 |

几个看似只读的方法也不安全：`TaskbarSettingsConfig.isTaskbarSettingEnable()` 在首次读可能写 enable/height，`TaskbarUtils.showAllApps` 会创建 context。后续只观察原生已经存在的对象，不主动调用这些函数来识别能力。不把任务栏支持简化成 `isTablet()`；未证实 PME110 具体能力。

**兼容边界（不是替用户改产品范围）：** 保留标准模式原生通行，不提供静默切换；抽屉模式只继续做独立的原生体验验证。如果产品必须覆盖标准模式，则需要找到不改 mode、保持同一宿主容器/数据源的真实合同，或者明确重新讨论 surface 方案。抽屉模式的离线成果不能计作标准模式目标达成，也不用不断放宽守卫来假装满足完整目标。
