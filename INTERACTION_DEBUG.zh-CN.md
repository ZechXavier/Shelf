# Shelf 交互调试日志

APK：`1.5.0-interaction-debug.1`（版本号 13），用于查动画／功能路径，不是宣布修复的性能版。

1. 让桌面作用域加载此版本。Shelf 设置 → 资源库开关下面的 **交互调试日志 · 开始 / 导出** → **开始新录制**。看到「录制已开始」再回桌面。如果仍在旧桌面进程或模块没启用，开始会提示未连接，不会假装录到。
2. 做最明显的几步，例如「滑入 → 打开文件夹 → 划白条」或「打开应用 → 返回 → 再划白条」。不需要长时间压力测试。
3. 回 Shelf 设置 → **停止并导出**，在系统文件选择器中保存 `Shelf-interaction-debug.txt` 到本机。请核对后再分享；选云盘提供方可能触发该提供方同步。重启桌面会丢弃缓冲，重新开始会覆盖上次缓冲；已导出的副本不会被清除。

默认关闭；最多采 5 分钟，滚动保留最近 512 条。只在状态交接时记录，不逐帧打印，不包含屏幕、输入、应用名、应用包名、完整异常或系统日志。相对时间从开始录制算起，不包含墙钟时间。正常事件不逐条写盘或走 IPC。导出由用户发起，桌面端 Binder 校验调用者，日志不通过公开的状态查询返回。

## 字段表

- `seq`：录制内序号；`elapsed_ms`：距开始的毫秒数；`session`：桌面 Activity 进程内编号；`transaction`：可对应到某次边缘拖动或应用启动的编号。`0` 表示该事件没有绑定到相应编号。`overwritten` 是容量已覆盖的条目数；缺失事件不等于动作没发生。
- `INPUT_CLAIMED` / `EDGE_BEGIN` / `EDGE_FINISHED`：`value=1` 滑入、`2` 滑出。结束时 `aux=1` 桌面、`2` 资源库；`flags=1` 达到提交条件，`0` 表示回退。`INPUT_CANCELLED` 表示 Shelf 已向原生触摸流送出取消，不是说手势收尾失败。
- `NATIVE_STATE_*` / `NATIVE_COMMIT_*` / `NATIVE_EXIT` / `SNAPSHOT`：状态 `value=1` 桌面、`2` all-apps、`3` 概览、`0` 未知。`NATIVE_COMMIT_END` 的 `aux` 是微秒数，`flags=1` 表示已确认目的状态。`SNAPSHOT` 的 flags 按位表示 Shelf active / 从边缘打开 / 持有手势 / 有返场事务。
- `SURFACE_SNAPSHOT`：`value/aux` 是 Shelf 根视图 X/Y 位移（px）；flags 的位 `1/2/4/8/16/32` 分别表示 Shelf 根可见、原生抽屉根可见、分类网格可见、发现展开或正在关闭的文件夹、搜索打开、关闭动画进行中。这里是 View 属性观测，不是最终画面。
- `HOME_OBSERVED`：只表示收到了可识别的前台 HOME Intent，不能保证所有 ColorOS 白条路径都有此事件。`FOLDER_CLOSE_REQUEST` 的 `value=1` Back、`2` HOME Intent、`3` 屏内底边、`4` OEM 关闭入口；`FOLDER_CLOSE_RESULT` 的 `value=1` 表示已接受调用，不等于看到关闭动画。完成／超时另记。
- `LAUNCH_BEGIN` 的 `value=1` 表示子文件夹来源；`RETURN_PREPARED` 的 `value=1` 计划保留文件夹、`0` 计划回网格，`aux` 是离开时长（ms）。`RETURN_TARGET` 的 `value=1` 找到已有校验通过的图标、`0` 没有，`flags=1` 采用原生匹配。同样，找到目标不证明动画最终像素落在该目标。
- `SEARCH_RESULT` 的 `value=1` 表示原生搜索入口调用成功，不代表 IME 确已显示。`MODEL_BOUND` / `LAYOUT_APPLIED` 是 Shelf 自己的刷新和布局，不覆盖 OEM 全部列表工作。

可用日志复核**同一手势的状态顺序、选择和终态**。如果日志显示路径正确但画面看着仍不对，应配一段短录屏；测性能时则单独用 Perfetto，避免录屏和诊断增加干扰。
