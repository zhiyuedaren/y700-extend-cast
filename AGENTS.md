# Y700 扩展投送 · 项目操作手册（给编码 Agent）

> 一页速查；细节以 `README-交接.md`、`docs/设计文档-v0.3.md`、源码为准。用户当前指令优先。

## 项目速览
- 联想拯救者 Y700 四代（Android 15，KernelSU root）USB-C DP Alt Mode「扩展投送」：
  自建虚拟屏 `y700-vd`（默认 2560×1440@320，可选 1920×1080@240）→ App 以全屏模式跑在 VD → `Mirror.java` 同帧画到电视 Presentation（满屏 16:9）+ 平板预览 → 预览触控/键盘写 FIFO → root 守护进程 `Injector` 注入回 VD。
- 主屏 3040×1904@440 **不改**（`wm size/density` 只属于兜底“兼容镜像”）。
- 源码：`probe/src/com/y700/probe/*.java`（无 Gradle，手写构建）；模块/守护：`module/y700ext/`；设计/原型：`docs/`、`ui/mockup-v0.3.html`。
- 常见 UI 入口：`AppPanel.java`（应用抽屉/网格滑动）、`DeskActivity.java`（主页图标行/DeskView）、`DeskPins.java`（首页固定列表）、`Mirror.java`（电视镜像）。
- 已有图/脚本：`vd_principle_diagram.png` + `draw_vd_diagram.py`（虚拟屏原理图），改文字重跑即可。

## 构建 / 部署 / 验证（Git Bash 先 `export MSYS_NO_PATHCONV=1`；PowerShell 可用）
- 工具链统一在 `D:\dev\tools`：JDK17 = `D:\dev\tools\jdk17`，Android SDK = `D:\dev\tools\android-sdk`（adb 在 `platform-tools\`，build-tools 为 `35.0.0`）。已配置用户级 `JAVA_HOME` / `ANDROID_HOME` / `ANDROID_SDK_ROOT` 与 PATH，**新开终端**后 `java`、`javac`、`adb`、`aapt2` 可直接调用；所有项目共用这一份，不要再往项目里拷贝工具。
- 构建：`cmd /c "probe\build.bat"` 或 PowerShell `.\probe\build.bat` → 以输出 `BUILD_OK` 为准（stderr 可能有 javac 警告）。
- 装 App：`D:\dev\tools\android-sdk\platform-tools\adb.exe -s 192.168.124.9:5555 install -r --no-incremental probe\out\probe.apk`（装成功后可 `Copy-Item probe\out\probe.apk module\y700ext\app\Y700Probe.apk -Force` 同步副本）。
- 启动：`adb -s 192.168.124.9:5555 shell "am start --display 0 -n com.y700.probe/.MainActivity"`（加 `--ez auto true` 自动开始投送；**必须带 `--display 0`**）。
- 日志：`adb -s 192.168.124.9:5555 logcat -d -s Y700Probe:* Y700Injector:* Y700Pad:* Y700Panel:* Y700Desk:* Y700Bridge:* | tail -40`
- 截图（PowerShell 重定向会损坏 PNG！）：`cmd /c "adb.exe -s 192.168.124.9:5555 exec-out screencap -p > tmp_home.png"` 再用 `read_image` 看；电视/多屏用 `python tools/eyes.py d0 tv`。
- 真机 IP：平板 `192.168.124.9:5555`（IP 可能变，先 `adb connect` 确认）；小米电视 `192.168.124.7:5555`。
- 改了 `service.sh` / 守护代码才用 `bash tools/deploy.sh`（会重启 root 守护）；只改 App 用 install -r 即可。

## 进度汇报制度（硬性）
- **单个任务连续工作超过 10 分钟（含思考/工具/等待）必须立刻发一条简短进度**，≤3 行：① 正在做什么 ② 已完成到哪 ③ 下一步 / 是否卡住。之后每 ≤10 分钟再报一次直到结束；用户看不到进度会以为卡死了。
- 阶段节点（定位/读代码完 → 改完 → 构建完 → 验证完）顺手报一条，不必等满 10 分钟。
- 同一错误连续失败 2 次、或卡在 ACL/权限/设备掉线等环境问题：停下来说明现象、已试过什么、需要用户做什么授权/操作，不要闷头重试。
- 汇报完继续干活，不要停下来等回复（除非在等授权/决策）。

## 改代码偏好（避免浪费步数）
1. 先 `read` 函数附近（带行号）→ `edit` 精确替换；**不要用 `apply_patch`**（本仓库已多次因锚点/全角冒号被拒）。多处改动分多次 `edit`。
2. 源码含中文全角标点（：，。），old_string 必须逐字保持全角；不确定就再 `read` 那一行复制。
3. 最小改动：只改用户点名的行为；不顺手重构/不扩大范围；不动 `wm size/density`（兼容镜像除外）、不卸载/不重启守护，除非任务要求。
4. 不猜：display id、分辨率、flag、FIFO 协议先查 `probe/` 和 `docs/`；display id 永远动态获取，不写死。
5. 改完自验链（**默认自动推包，不必等确认**）：构建 `BUILD_OK` → 自动 `install -r --no-incremental` 推到真机 `192.168.124.9:5555` → 冷启动 → logcat 无崩溃/无异常 → 关键场景截图 → 回复里给改动点+证据。只有用户明确说“不要安装/只要方案”才停。
6. 画图/示意图任务：写可重跑脚本（Python+Pillow 或 HTML）生成 PNG 到项目根 → `read_image` 自检 2–3 轮修溢出/断行 → `present` → 用 `![说明](D:/code/Y700/y700-extend-cast/xxx.png)` 内联交付。

## 真机验证与操作硬约束（历史踩坑，必须遵守）
- **设备锁定**：只用平板 `192.168.124.9:5555`；不要用 `emulator-5554`、`:5554`、`192.128.168.*` 等错误设备/地址。每条命令用完整路径 `D:\dev\tools\android-sdk\platform-tools\adb.exe`（adb 已在 PATH，但脚本里仍建议写完整路径）。操作前先 `devices` 确认，不在线先 `connect 192.168.124.9:5555`。
- **不要调用 `cua_run_code`**：曾因 `pwsh`/`print` 未定义白费一步；命令走终端工具，脚本写成 `.py` 用 Python 跑。
- **截图**：必须 `cmd /c "D:\dev\tools\android-sdk\platform-tools\adb.exe -s 192.168.124.9:5555 exec-out screencap -p > tmp_xxx.png"`；截完先检查文件大小（≥10KB）再 `read_image`；文件损坏/找不到就重截，不要盲读。
- **不猜坐标**：点按/滑动前先读对应 View 的 `onDraw`/`onTouchEvent` 或日志确认几何（设计坐标、缩放、偏移、触摸阈值）。一次不中就查 `Y700Panel` / `Y700Desk` 的 hit/idx 日志校正，不要连续盲试；读图按原图坐标换算，不要拿预览缩略图坐标直接点。
- **保留用户状态**：验证需要临时固定/移除图标、改设置等，先记录原状态（可用 `run-as com.y700.probe cat /data/data/com.y700.probe/shared_prefs/y700.xml` 核对）；验证完**必须恢复原状**（如 pin 列表恢复成用户原来的），最终回复写明已恢复并附最终截图。禁止卸载/改动用户真实 App 数据来测试，除非任务要求。
- **改完自动推包（强制，不等待用户确认）**：只要改了 `probe/` 或模块源码，必须在同一任务内自动完成：`cmd /c "probe\build.bat"` 确认 `BUILD_OK`（通过后不要反复重建）→ `D:\dev\tools\android-sdk\platform-tools\adb.exe -s 192.168.124.9:5555 install -r --no-incremental probe\out\probe.apk` 直接推包到设备 → 冷启动 + logcat 无崩溃 → 关键场景截图；随后同步 `module\y700ext\app\Y700Probe.apk` 副本。**不要只改代码停在构建完，也不要为了安装/推包再问用户**（`install -r` 不属于改用户数据）。只有用户明确说“不要安装/只要方案”才不推。能批量做的操作写成一条脚本/一次多命令执行（多次点击、滑动、截图、检查），不要每个小动作单独占一步；互不依赖的只读查询可并行发起。
- **复合问题先列验收项**：一次报告多个现象时，先列 1–3 条编号验收项（如“>6 个图标可左右滑动 / 卸载后图标消失 / 无重复图标”），逐条改、逐条验证、最终按条给证据；不顺手改无关 UI。
- **无 git 仓库**：本项目已确认没有 `.git`；不要执行 `git status/log/commit/push`，也不要 `git init`；最终只写改动清单与如何手工回退。

## 汇报与收尾
- 进度汇报按上方《进度汇报制度（硬性）》执行（超过 10 分钟必报，阶段节点也报）。
- 最终回复固定含：改了哪几处（文件+函数/行）、怎么验证（BUILD_OK/安装/截图/日志）、未做与风险、回滚办法。
- 只有用户只要方案或问原因时才先只定位+给改法；用户说“修/改/修 bug”即视为授权直接修改、构建、自动推包并验证，不再二次确认。涉及改 root 守护、系统设置或大范围重构才先给方案等确认。

## 阶段成果提交与推送（有仓库时）
- 先查 `git rev-parse --show-toplevel` / `git remote -v`；**没有仓库或远端就不要自行 `git init`**，跳过并说明。
- 有仓库：每个阶段（改完并 BUILD_OK/验证通过）就 `git add <改动文件>` → `git commit -m "fix: 说明"` → `git push`，别攒到最后。
- 只 add 本任务改动的源码/文档，别把 `tmp_*.png`、`probe/build`、`probe/out`、`*.apk` 等临时产物带进去（看 `.gitignore` 或逐文件 add）。
- 推送前先 `git pull --rebase`；失败最多试 2 次，仍失败就汇报；不强推、不改写历史、不丢弃别人改动。

## 已知坑
- `sandbox-local: windows-acl workspace grant failed (Win32 5)`：工作区 ACL 问题，直接升级/让用户授权 danger-full-access，别在沙箱里反复试。
- 启动 VD 上 Activity 必须 `--windowMode/--windowingMode 1`；`--es` 传字符串，`--ez` 只传布尔。
- 兼容镜像是兜底（`wm size 3040x1710` + `density 395`，15s 自动回滚）；主方案靠虚拟屏，不要改主屏。
