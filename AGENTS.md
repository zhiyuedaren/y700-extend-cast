# Y700 扩展投送 · 项目操作手册（给编码 Agent）

> 一页速查；细节以 `README-交接.md` 与源码为准。用户当前指令优先。

## 姊妹项目（后续主线，接手必知）
- **Y700 专属桌面 `y700-desk`**：本地同级目录 `../y700-desk`（本机绝对路径 `D:\WORK\Y700\module\y700-desk`），远端 https://github.com/zhiyuedaren/y700-desk （SSH `git@github.com:zhiyuedaren/y700-desk.git`）。
- 定位：用户已拍板另起独立桌面 App 仓库（计划设为默认桌面，包名 `com.y700.desk`），在本仓库投送/抓帧/跨屏注入等已验证成果之上做干净演进。本仓库保留投送历史架构、守护底层实现与调研踩坑结论（尤其 `README-交接.md` 第 9 节 Taskbar 结论与 `docs/扩展直出与插线帧率-调研测试交接.md`），作为两个项目共享的产研底座。

## 项目速览
- 联想拯救者 Y700 四代（Android 15，KernelSU root）USB-C DP Alt Mode「扩展投送」：
  App（`com.y700.probe`）→ root 守护进程 `Injector` 经 `y700vd` Binder 创建**受信任虚拟屏**（`TRUSTED | PUBLIC | OWN_CONTENT_ONLY`）→ App 全屏跑在 VD → `Mirror.java` 同帧画到电视 `Presentation`（满屏 16:9）+ 平板预览（严格 16:9，缓冲 1600×900，不拉伸）→ 预览触控/触控板写 FIFO → 守护进程注入回 VD；文字输入用虚拟屏内的系统输入法（微信/ZUI 自带），App 不改默认输入法。
- **主屏 3040×1904@440 一律不改**（`wm size/density` 的「兼容镜像」方案已整体移除；`service.sh` 开机 reset 只是兜底清理）。
- 源码：`probe/src/com/y700/probe/*.java`（19 个文件，无 Gradle，手写构建）；模块/守护：`module/y700ext/`；设计/原型：`docs/`、`ui/`（12-16 的稿，部分已过时）。
- 常见入口：`MainActivity.java`（主页+投送容器；12-24 起新增 `extMode` 显示器直出控制台：首页外接屏连接时左侧「显示器直出控制台」手动进、右「虚拟屏投送」走旧 VD；**`service.sh` 插线已改为不自动拉起 App，不再 `--ez auto true` 自动投送**）、`HomeView.java`（首页）、`Mirror.java`（渲染+建 VD）、`VdBridge/VdReceiver/VdGuard`（Binder 交接与 VD 守卫）、`Injector.java`（FIFO 协议/注入/旧版 IME 备份清理）、`AppPanel.java`（应用抽屉+最近任务）、`DeskActivity.java`/`DeskPins.java`（VD 桌面+固定列表）、`KbdView.java`（旧自绘键盘，已停用未挂载）、`CastChrome.java`（底部一体控制台：状态指标 + 操作按钮）、`Perf.java`（读取 GPU/CPU 负载）。
- 关键设置：`SharedPreferences("y700")`：`res`（分辨率 0/1/2）、`input`（0 直接触控/1 触控板）、`keep_awake`、`desk_pins`、`recents`。
- UI v0.5「石墨墨绿」：`U.java` 青玉绿 `#4ADEA8` + 玄墨/石墨底；**预览必须严格 16:9、顶部对齐、视频区域零遮挡**：缓冲固定 1600×900，`fitPreview16x9()` 把 `SurfaceView` 设为顶部的 16:9 区域（Y700 实测 view 3040×1710 位于 y=0..1710，横纵缩放同为 1.9×）。多出的 194px（物理 y=1710..1904）全部是 `CastChrome.java` 的底部一体控制台（1600×1002 虚拟画布 y=900..1002）：整块不透明石墨底，**单行大按钮版**：只有一行、全部垂直居中（y≈951），绝不再上下分两行。左：返回/主页/多任务/应用四个大圆角按钮（90×78，图标26+文字14.5）；中：输出分辨率+60Hz与帧率数值30px、渲染负载/GPU/CPU 24px+进度条，全部状态横向排开；右：直接触控/触控板/断开三个独立大按钮（108×78、92×78、92×78，图标26+文字14.5，当前模式青玉渐变高亮）；不要“扩展投送中”标题、“直接触控·已连接…”提示、“主屏未改动”胶囊。只在底部控制台绘制并消费触摸，不得在视频区画 HUD/暗角/悬浮栏。负载数据：`Mirror.renderMs` + `Injector` 写 `files/perf.txt`（GPU/CPU），`Perf.java` 读取。预览稿 `ui/preview-v0.5.html` / `ui/preview-v0.5-cast.png`。
- v0.6 应用与任务中心（预览 `ui/preview-v0.6-apps.html` / `preview-v0.6-*.png`）：`AppPanel.java` 是1600×1002平板覆盖层，含分类应用库（可见图钉即点固定/取消+撤销条）和运行中真实VD任务（切回前台/关闭二次确认/全部关闭/长按任务卡片强制停止二次确认）；`Recents.java` 只是旧历史，不再作为最近任务。`DeskActivity.java` 是1280×720虚拟屏首页，长按磁贴或整理模式−只弹二次确认，确认后移除并显示撤销条，绝不直接移除。`DeskPins.setPinned` 幂等且返回是否变更。守护 `Injector.java` FIFO新增 `vd_tasks <vd>`（结果写App私有 `files/tasks.txt`）、`vd_close <vd> <pkg>`（仅removeTask该VD任务）、`vd_fs <vd> <pkg>`（兜底am force-stop整包）；`vd_clean` 仍用于断开清理整屏。默认关闭不得用force-stop，关闭任务不得移除快捷方式。
- 原理图：`vd_principle_diagram.png` + `draw_vd_diagram.py`（改文字重跑即可）。

## 构建 / 部署 / 验证（Git Bash 先 `export MSYS_NO_PATHCONV=1`；PowerShell 可用）
- 工具链统一在 `D:\dev\tools`：JDK17 = `D:\dev\tools\jdk17`，Android SDK = `D:\dev\tools\android-sdk`（adb 在 `platform-tools\`，build-tools 为 `35.0.0`）。已配用户级 `JAVA_HOME` / `ANDROID_HOME` / `ANDROID_SDK_ROOT` 与 PATH，**新开终端**后 `java` / `javac` / `adb` / `aapt2` 可直接调用；别再往项目里拷贝工具。
- 构建：`cmd /c "probe\build.bat"` 或 PowerShell `.\probe\build.bat` → 以输出 `BUILD_OK` 为准（stderr 可能有 javac 警告）。
- 装 App：`D:\dev\tools\android-sdk\platform-tools\adb.exe -s 192.168.124.9:5555 install -r --no-incremental probe\out\probe.apk`（成功后可 `Copy-Item probe\out\probe.apk module\y700ext\app\Y700Probe.apk -Force` 同步副本）。
- 启动：`adb -s 192.168.124.9:5555 shell "am start --display 0 -n com.y700.probe/.MainActivity"`（加 `--ez auto true` 自动开始投送；**必须带 `--display 0`**）。
- 日志：`adb -s 192.168.124.9:5555 logcat -d -s Y700Probe:* Y700Injector:* Y700Pad:* Y700Panel:* Y700Desk:* Y700Bridge:* | tail -40`
- 截图（PowerShell 重定向会损坏 PNG）：`cmd /c "adb.exe -s 192.168.124.9:5555 exec-out screencap -p > tmp_home.png"`；电视/多屏用 `python tools/eyes.py d0 tv`。
- 调试广播：`adb shell "am broadcast -a com.y700.probe.DEBUG --ei mode 0"`（0 基线/1 0.9s 心跳/2 60fps 心跳/3 显系统栏/4 窗口不透明）；`--ei tprof 0..3` 触控画像；`--ei coalesce 0|1`。
- 真机 IP：平板 `192.168.124.9:5555`（可能变，先 `adb connect` 确认）；小米电视 `192.168.124.7:5555`。
- 改了 `service.sh` / 守护（`Injector.java`）才用 `bash tools/deploy.sh`（会重启 root 守护、同步 module APK）；只改 App 用 `install -r` 即可。

## 进度汇报制度（硬性）
- **单个任务连续工作超过 10 分钟（含思考/工具/等待）必须立刻发一条简短进度**，≤3 行：① 正在做什么 ② 已完成到哪 ③ 下一步 / 是否卡住。之后每 ≤10 分钟再报一次直到结束。
- 阶段节点（定位/读代码完 → 改完 → 构建完 → 验证完）顺手报一条。
- 同一错误连续失败 2 次、或卡在权限/设备掉线等环境问题：停下来说明现象、已试过什么、需要用户做什么，不要闷头重试。
- 汇报完继续干活，不要停下来等回复（除非在等授权/决策）。

## 改代码偏好（避免浪费步数）
1. 先看函数附近（带行号）→ 精确替换；**不要用补丁式整块替换**，多处改动分多次 edit。
2. 源码含中文全角标点（：，。），old_string 必须逐字保持全角；不确定就再读那一行。
3. 最小改动：只改用户点名的行为；不顺手重构/不扩大范围；**不动 `wm size/density`**、不卸载/不重启守护，除非任务要求。
4. 不猜：display id、分辨率、flag、FIFO 协议先查 `probe/` 与 `README-交接.md`；display id 永远动态获取，不写死。
5. 改完自验链（**默认自动推包，不必等确认**）：构建 `BUILD_OK` → 自动 `install -r --no-incremental` 推到真机 `192.168.124.9:5555` → 冷启动 → logcat 无崩溃/无异常 → 关键场景截图 → 回复里给改动点+证据。只有用户明确说“不要安装/只要方案”才停。
6. 画图/示意图：写可重跑脚本（Python+Pillow 或 HTML）生成 PNG 到项目根 → 看图自检 2–3 轮修溢出/断行 → 交付。

## 真机操作硬约束（历史踩坑，必须遵守）
- **设备锁定**：只用平板 `192.168.124.9:5555`；不要用 `emulator-5554` 等错误设备/地址。操作前先 `devices` 确认，不在线先 `connect`。
- **截图**：必须 `cmd /c "D:\dev\tools\android-sdk\platform-tools\adb.exe -s 192.168.124.9:5555 exec-out screencap -p > tmp_xxx.png"`；截完先检查文件大小（≥10KB）再看图；损坏/找不到就重截。
- **不猜坐标**：点按/滑动前先读对应 View 的 `onDraw`/`onTouchEvent`（设计坐标 1080×675 等）或日志确认几何；一次不中就查 `Y700Panel` / `Y700Desk` 的日志校正，不要连续盲试。
- **保留用户状态**：验证需要临时固定/移除图标、改设置等，先记录原状态（`run-as com.y700.probe cat /data/data/com.y700.probe/shared_prefs/y700.xml`）；验证完**必须恢复原状**，并写明已恢复。禁止卸载/改动用户真实 App 数据来测试，除非任务要求。
- **改完自动推包（强制）**：只要改了 `probe/` 或模块源码，同一任务内完成：`build.bat` → `BUILD_OK` → `install -r --no-incremental` → 冷启动 + logcat 无崩溃 → 关键场景截图 → 同步 `module\y700ext\app\Y700Probe.apk`。不要只改代码停在构建完，也不要为了安装/推包再问用户。能批量做的写成一条脚本/多命令执行。
- **复合问题先列验收项**：一次报告多个现象时，先列 1–3 条编号验收项，逐条改、逐条验证、按条给证据；不顺手改无关 UI。

## Git 仓库（已初始化并有远端）
- 仓库：`D:\WORK\Y700\module\y700-extend-cast`，远端 `git@github.com:zhiyuedaren/y700-extend-cast.git`（Private），分支 `main`；SSH 走 443 已配好，`git` 在 `C:\Program Files\Git\cmd\git.exe`（新终端 PATH 可用）。
- 每个阶段（改完并 `BUILD_OK`/验证通过）就 `git add <改动文件>` → `git commit -m "fix: 说明"` → `git push`，别攒到最后。
- 只 add 本任务改动的源码/文档；`tmp_*.png`、`probe/out/`、`.acl-reports/`、`tmp/`、`%SystemDrive%/` 等已在 `.gitignore`，不要 `git add -f`。
- 推送前先 `git pull --rebase`；失败最多试 2 次，仍失败就汇报；不强推、不改写历史。
- 文档：若改了行为/协议/路径，同步更新 `README-交接.md`（它是当前状态的唯一依据）；`docs/` 是历史设计稿。

## 已知坑（速查，详见 README 第 7 节）
- 启动 VD 上 Activity 必须 `--display <vd> --windowingMode 1`；`--es` 传字符串，`--ez` 只传布尔。
- VD 只能由 root 守护进程创建并带 `TRUSTED | PUBLIC | OWN_CONTENT_ONLY`；不受信任的 VD 会把第三方 App 内 `startActivity` 丢回主屏，缺 `OWN_CONTENT_ONLY` 会鬼影。
- 投送期间**不要**切系统默认输入法/不要自动发 `ime_on`：保留用户的微信或 ZUI 自带输入法，VD 输入框弹出的系统键盘由预览触摸操作；旧版备份 `/data/local/tmp/y700_ime_backup` 由守护在 FIFO 关闭/重启时恢复清理。
- 同步注入在无焦点窗口阻塞 5 秒：触控默认 `tprof 2`；键盘 `injSmart` 慢则 2 秒异步。
- 预览在浮层打开时只能降帧不能停；首页插外接屏静止必须有心跳无效区（`MainActivity.beat`），否则闪垃圾帧。
- 设备：`adb shell "su 0 -c '...'"`；Bash 调 adb 先 `export MSYS_NO_PATHCONV=1`。
