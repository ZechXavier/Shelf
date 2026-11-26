# 首次 Home 基线与标准模式分类可行性

## 本轮结论

`flags=54` 只能说明原生分类 RecyclerView 当时有 adapter，不说明其中有应用。17.3.12 的 `OplusAlphabeticalAppsList.refillAdapterItemsEmptyHeader/refillAdapterItemsSelectedEmptyPosFooterInject` 可以生成 viewType 2048、512 的空行。即使 `getCategoryAdapterItems()` 非空，也可能一个应用都没有。

区分三个层次：系统加载应用清单 → 发布到当前窗口的 AllAppsStore → 分类行里有可识别的应用。`OplusBaseLoaderTask.run` 包含 `loadAllApps`、绑定 Workspace、`waitForIdle` 与后续分批/全量绑定；`OplusStandardLoaderResults` 对自身的 preBind 和全量绑定有 taskbar 条件。另一方面，OEM Launcher 的 `bindAppsAddedOrUpdated` 在收到自然增量时会将数据写入现有 store。因此既不能承诺标准模式自然有完整抽屉，也不能据无全量回调认定它永远没有数据。增量可能只代表局部内容。

冻结的功能适配器已经取消任务栏 gate 接线及 `onResume` 预热，不再把隐藏的 GONE 改成 INVISIBLE 来请求布局。原生列表必须已经由宿主布局；分类项必须匹配原 store 的同组件、同用户、非非安装项、非限制启动项和明确的组件 intent。核对采用有限预算，不重建索引，不伪造应用，不记录身份；找到一个只叫「已有候选」，不能当成整页完整或点击已验证。读不到、超预算、只有空行、宿主没有布局，均不得接管。当前无版本安装这些功能 Hook。

## 首次 Home 验证工具（只给独立测试环境）

工具 `tools/check_lab_home.py` 独立于 Shelf 进程。不使用 root、不中止进程、不清数据、不安装包、不重启，也不改变桌面模式。只在有授权的同版本可恢复测试机上运行。需显式提供 adb 序列号；先让 Shelf 设置 Activity 位于前台，确认未触发末页。本轮**未运行任何实机动作**。

```sh
# 人工白条：工具仅读取状态，由实验操作员在提示后完成一次动作
python3 tools/check_lab_home.py --serial TEST_SERIAL --observe-manual-home-on-test-device
# 单独的一轮对照：工具发送一次普通 shell HOME intent，不要把它当成真实白条
python3 tools/check_lab_home.py --serial TEST_SERIAL --send-one-home-on-test-device
```

工具核实默认 HOME、用户、起始焦点与 resumed 组件，以及 Launcher 进程的 PID+starttime；在动作后核对两次同一窗口的焦点/resumed、同一主窗口 BLAST layer 上的新呈现帧。只输出证据类型与结论，不打印原始窗口/应用列表。记录的是前后观察：人工模式不能从输出证明系统收到哪种手势；shell 模式不能证明 Quickstep 白条正常。它也不检验分类点击或长时间可交互性。稳定静止的窗口没有新帧、SurfaceFlinger 不开放 latency、OEM 命名/输出格式不同、窗口/进程换代或连续性无法确认，一律 `not_proven`，不是已证明故障；此时可在独立设备采集关联 WM 与 SF 的同一段 trace，不能降低条件让测试“通过”。

顺序：独立机先验证无模块基线，再验证加载无 Hook 隔离版的首次 Home。没有同配置实验环境或正面证据就停在这个门槛，不要求日用手机试包。默认构建保持版本 18 隔离，版本 17 的具体现场原因仍未知。
