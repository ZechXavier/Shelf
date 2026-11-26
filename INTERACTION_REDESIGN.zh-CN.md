# Shelf 交互重构：第一阶段

审计基线：[Shelf `7520245`（v1.5.0）](https://github.com/ZechXavier/Shelf/tree/75202450468c52281dc8478184ba1569a65ebc92)，对照 [ONextBox `0e7eaaa`](https://github.com/MiToverG422/ONextBox/tree/0e7eaaa9f53ad0cf92aaece54f5adf1fb23962a6)。本阶段保留 ColorOS 的分类、搜索和文件夹 UI；改的是它们在桌面进程内的事件归属、生命周期和失败策略，不是重写桌面或替换视觉样式。

## 源码证据与本轮决策

| 现象 | 基线的问题 | 本轮策略 |
|---|---|---|
| 返回露出空白原生抽屉 | Shelf 和原生抽屉共享宿主状态名 `ALL_APPS`，但不是同一个视图；旧逻辑仅凭 Shelf 可见就重写 `NORMAL`，任意暂停也能伪造应用启动。 | 仅接受当前 Activity 所属的点击视图。一次 launch/return 事务决定是否保留 Shelf；实际的 native 转场观察点不再改写它自己的目标参数。Quickstep 先解析所属 Activity，不猜全局活跃实例。 |
| 模糊消失、两层图标叠在一起 | 旧的 `setProgress → enforcePanel → forceFullScreenWallpaperBlur → setProgress` 是重入环；同一恢复方法还会关闭仍显示的文件夹，或把网格与文件夹一起点亮。 | 原生控制器管理壁纸/scrim，原生文件夹 close 动画管理文件夹背景，顶部模糊独立按 attach/尺寸绑定。不用私有深度字段冒充 compositor 已提交一帧。 |
| 图标缩到错误位置 | 旧逻辑可按标题匹配，或猜测卡片第四个子 View；会操作旧 View/祖先的 transform，并在解析落点时强行 measure/layout。 | 快照捕获目标绑定；检验所属视图树、窗口、可见、已 layout 和绑定身份。能识别时使用组件 + 用户 + 快捷方式；不因同名匹配。无法确认真实图标时请求 OEM 无图标目标的过渡，不猜坐标。 |
| 放一会再滑会回弹 | `DOWN` 同步 inflate/绑定；准备失败可能留下半成品；等待翻页到末端只重设位移、不重设速度；合法的 next 已离开末页仍会抢触摸。并非「空闲时间」本身已被证实。 | 异步安排 UI 线程预备，只有完整就绪才发布；已开始向内翻页时原生优先；等到边缘时重设距离和速度采样起点。冷启动而面板未就绪时宁可让原生处理该次手势。 |
| 白条让子文件夹整层下坠 | 旧的四参 `goToState` Home 分支被更早的 `NORMAL → ALL_APPS` 分支挡住，并用虚构 animator 通知回调结束。 | Back、桌面接收的底边上滑、OEM `closeQuitAllApp` 重定向以及明确的前台 `ACTION_MAIN/CATEGORY_HOME` 入口汇合到同一个原生 zoom-close。不把所有 `NORMAL` 当 Home。 |
| 下拉搜索不稳定 | 新旧监听器并存；旧实现 `openSearch()` 在 fallback `performClick()` 失败时也可能报告成功。 | 只在主网格顶部、无文件夹/浮层/搜索、单指竖直下拉到 52dp 时接管，在 MOVE 中调用原生搜索。发出一次 `CANCEL` 后负责消费该流到 UP/CANCEL；横拖、列表中部及未接管多指保持原生。 |

## 模块和不变量

- [返场策略](app/src/main/java/dev/roy/applibrary/lsp/ShelfReturnSession.kt)：`Pending → Launched/Backgrounded → Returning → 清理`。没有启动事件的暂停不产生事务；重复启动通知不覆盖来源；一次返回只取一次阈值，`0ms` 表示不保留子文件夹；旧计时任务不能清理新事务。完成时恢复应用列表同步，从原生 store 读取最新版本；不向原生 model 回灌历史较长的列表。
- [竖向输入策略](app/src/main/java/dev/roy/applibrary/lsp/ShelfVerticalGesture.kt)：未接管前可以交还输入，接管后即使页面已经改变也不能把后半段还给收到过 `CANCEL` 的原生控件。[坐标辅助](app/src/main/java/dev/roy/applibrary/lsp/ShelfViewGeometry.kt) 显式从 View 根坐标转到屏幕坐标再和 raw 触摸比较。
- [宿主适配器](app/src/main/java/dev/roy/applibrary/lsp/LauncherCategoryPageHooker.kt) 和 [面板](app/src/main/java/dev/roy/applibrary/lsp/LauncherCategoryPanel.kt)：尽量让同一时间只有一个过程负责文件夹、网格或原生抽屉的可见性。旋转、退出、销毁以及准备失败都应恢复导航栏属性、原生 controller、监听器和 view 所有权。

## 不能从本轮编译推出的结论

- Android [手势导航规则](https://developer.android.com/develop/ui/views/touch-and-input/gestures/gesturenav#home_gestures) 说明系统的 Home/快速切换不是 `dispatchTouchEvent` 中一段靠近底边的普通流。真白条是否走这个 ColorOS APK 的 Home intent、Quickstep、或 `closeQuitAllApp`，必须看实际宿主；本轮不保证所有 ROM 都能接住。
- 仍依赖 ColorOS 私有签名。首帧壁纸模糊、原生无图标回退和 OEM zoom-close 必须在真机确认。不能把日志、单元测试、SDK 版本或模块显示「已激活」当成兼容证明。
- 展开文件夹超过阈值时，如果应用本来不在折叠卡片预览内，先选无图标目标。若希望所有这种应用都缩进卡片，下一步应解析 RecyclerView 绑定的稳定分类 ID 与 OEM 预览矩形，再加入明确的「卡片落点」策略，不恢复按子 View 索引猜位置。
- 完成检测目前优先看前台、`ALL_APPS` 与 OEM 动画空闲的连续样本，有超时防止冻结永久维持。应用刚返回后立即再做 Home 仍需验证，不能把本次返场的 Home 和下一次手势混为一谈。屏内底边手势也要检查是否与文件夹列表正常滚动重叠。下一阶段应按桌面 APK 指纹分能力、接入确定的 native 动画完成/取消事件，并把控件、壁纸层、几何采样全部从大 Hook 类逐步拆出。

## 本地验证与交付

JDK 21、Android SDK 37、Gradle 9.7.1 下完成 `:app:testDebugUnitTest :app:assembleDebug`（ARM 环境使用 QEMU 执行官方 x86 AAPT2）；16 项 JVM 测试通过，APK v2 签名验证通过。源码补丁从 `7520245` 导出，可在干净的同基线工作树先用 `git apply --check` 验证。调试 APK 与现有 Shelf 使用同包名，若签名不同不可覆盖安装；不建议为了测试直接卸载现有安装。无真机动画或 LSPosed 回归结果。

## 真机发布门槛

记录设备型号、ColorOS 版本、`com.android.launcher` 版本、标准/抽屉模式、导航模式。若 ONExtBox 也启用了右侧资源库，测试时不要同时开两套实现。用正常和慢速录屏逐帧对照：

1. 末页冷启动、停留片刻、返回桌面后再次滑入；倒数第二页到末页、从末页向内、短滑取消、慢滑、快速反向、多指。原生翻页不失去输入，不反复弹回。
2. 从卡片大图标、展开文件夹内的预览/非预览图标、搜索结果打开应用，分别从 Back 和系统 Home 返回；覆盖快速重复开不同应用、失败启动、同名或工作资料、应用安装/移除。逐帧确认不露原生抽屉，文件夹与卡片不会叠层，错误目标降级而非跳位。
3. 文件夹内上滑**实际白条**，再对照屏内底部近似手势和侧边 Back；三种路径分别记录。可接管的第一次只缩回原卡片，不下坠或露空白，完成后网格与背景正常；概览和快速切换仍归系统。
4. 分类首屏从图标和空隙向下拉：只弹一次原生搜索和键盘；滚动到中部、横拖、长按、第二指、文件夹内和搜索已打开时不误触发。
5. 检查旋转、熄屏恢复、系统关闭模糊、切换标准/抽屉模式、退出和停用。确认原生抽屉数据与导航栏都能恢复，且应用变更在返场后可见。

平台参考：[Android ViewGroup 触摸分发与 ACTION_CANCEL](https://developer.android.com/develop/ui/views/touch-and-input/gestures/viewgroup)、[View.getGlobalVisibleRect](https://developer.android.com/reference/android/view/View#getGlobalVisibleRect(android.graphics.Rect))、[AOSP Launcher3 / Quickstep](https://android.googlesource.com/platform/packages/apps/Launcher3/+/refs/heads/main/quickstep/)。
