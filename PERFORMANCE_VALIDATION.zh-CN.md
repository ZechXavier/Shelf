# Shelf 1.5.0-perf.2：性能回归与真机放行

这是测试候选，不是正式更新。若正在发热，先退出资源库并停用 Shelf 的入口或 LSPosed 中的 Shelf 模块；不要为取样持续复现。停用后重新进入桌面，再确认原生抽屉可用。调试签名不同不能覆盖当前安装，不要为此直接卸载旧版。

## 证据与改动

- 本次反馈的四张图分别显示：工具卡图标偏移叠放、首排横向裁切、模糊背景上只剩几个小图标、原生抽屉标题和字母索引出现但列表空白。截图没有帧时间，也不能判定停在该帧多久。
- OPPO PME110、Android 17。反馈后 DSH 的普通诊断采到系统 thermal status `2`（Android `MODERATE`），没有 ColorOS Launcher 的 CPU/GPU 分项、刷新率、温升曲线或 Shelf 活动包指纹。不把它当成 Shelf 导致升温的证明。上游 v1.5.0 与此前第一阶段调试包曾显示相同版本号；测试时应记录 APK 来源或 SHA-256。
- 此前分支在原生 RecyclerView 的每次 `draw` 中通过反射校正 fade 字段，并叠自定义 Canvas 裁切；现在删除该 draw Hook，交由原生视口绘制。
- 此前 `setProgress`/`setAlphas`/布局回调可反复改 Workspace、分类卡、文件夹、模糊和 padding；现在只在明确交接点校正拥有者，布局合并到并受同一几何的重试预算限制。旧文件夹的完成回调不再清掉新文件夹的背景。
- 左右切换期间不再驱动一套原生抽屉动画然后逐帧把它的值改回；Shelf 自己只移动两侧界面并更新 Workspace 淡出，松手后走一次原生状态提交。刻意不在拖动中合成额外壁纸模糊过渡。该改动保留稳定画面下的原生壁纸/文件夹效果预期，但实际外观必须真机测。
- 当前候选不挂 Shelf 顶部实时模糊 View；这是有意取舍，不是让整页禁用原生模糊。用来减少额外渲染开销，并隔离原生全屏壁纸模糊的成本。
- 原生抽屉的模型不由 Shelf 覆写。明确的原生桌面或概览切换先释放 Shelf 的 controller、监听器和桌面位移；晚到的恢复只收回仍是 Shelf 写入的属性。文件夹退出还原的是隐藏时记录的具体 View 和透明度。停用开关从偏好监听发起释放，不等下一次手势；宿主配置变化后仍消费已经取消过的触摸流直到终止。截图中的空白抽屉与裁切仍是阻断项，不能因删掉某段源码就宣布它们已消失。

## 最小 A/B 测法

先冷却。用相同壁纸、亮度/刷新率设置、导航模式，不充电、不录屏、不在同一台手机编译，且不要同时开 ONExtBox 的同类功能。只用 12–15 秒的短场景，严重卡热就停止。分开记三组：原生末页/原生抽屉（Shelf 停用）、出现症状的版本、候选 `1.5.0-perf.2`（11）。若只有一台设备，记录每组测试是否在相同热等级起跑，避免把热降频误当应用回归。

1. **滑入与稳态分开**：初次滑入、返回桌面、再次滑入；另取一次只上下滚动；再取一次不摸屏幕的静置窗。不要把三段合成一个「平均 FPS」。
2. **状态正确性**：在列表已滚到顶时观察首排（滚动中正常裁切另计）；打开文件夹再关、从文件夹打开应用立即返回、快速再次划真实白条；观察空抽屉、半格图标、残留小图标是否出现。视觉录屏单独做，不与帧数据取样重叠。
3. **放行指标**：分别记录 FrameTimeline 的有 deadline 的帧与错过 deadline 的比例，并区分 Launcher / SurfaceFlinger；相同操作取至少三次，以中位数比较。候选需要改善症状版本，且热态互动错帧不超过原生同类型基线 2 个百分点（建议值，不是实测）；静置不应持续产生 Shelf 布局/动画切片；不能再出现上述视觉阻断。温度/热等级另外比，短时间温度正常也不代表功耗通过。

## 有电脑和 ADB 时：采集一次短帧追踪

这是可选手工操作。无需 root；只在设备自愿开启调试且确认电脑授权之后使用。FrameTimeline 是系统级来源，可能包含其他进程的窗口/图层名称，**不应直接公开原始 trace**；用相同场景筛选 `com.android.launcher` 与 SurfaceFlinger，分享时优先给聚合结果。如果采集不到数据，不要当成零卡顿。

```sh
umask 077
adb shell -T perfetto --txt -c - -o /data/misc/perfetto-traces/shelf-frames.perfetto-trace <<'EOF'
buffers { size_kb: 8192 fill_policy: RING_BUFFER }
duration_ms: 12000
data_sources { config { name: "android.surfaceflinger.frametimeline" } }
EOF
adb pull /data/misc/perfetto-traces/shelf-frames.perfetto-trace
```

命令运行的 12 秒内手动做一次要测的滑动；不要用 ADB 注入事件去冒充系统白条。如果 FrameTimeline 指向 Launcher、需要看是哪个阶段，另开短追踪加入 tracing 类别 `view` / `gfx` 及 Launcher，可查看 `Shelf.prepare`、`Shelf.layout`、`Shelf.beginEdge`、`Shelf.edgeFrame` 和 `Shelf.commitEdge`；本版不在后台录制或持续写日志。静置窗中没有切片只能说明没有取到这些 Shelf 工作，不能排除系统其他渲染负载。帧指标用实际截止时间判断，不拿固定 16.7ms 评判高刷设备。

只读热状态可在窗口前后各看一次 `adb shell dumpsys thermalservice`，或记录系统自带热提示。不要改温控阈值或强制刷新率。温度信息按机型可能模糊或缺失；电池温度不是 CPU/GPU 温度。

参考：[Android 慢渲染](https://developer.android.com/topic/performance/vitals/render)、[Perfetto FrameTimeline](https://perfetto.dev/docs/data-sources/frametimeline)、[Perfetto CLI](https://perfetto.dev/docs/reference/perfetto-cli)、[Android Thermal Status](https://developer.android.com/reference/android/os/PowerManager#THERMAL_STATUS_MODERATE)。
