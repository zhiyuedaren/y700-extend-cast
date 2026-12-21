# Y700 四代 16:9「扩展投送」交接说明

> 打包时间：2026-12-17 09:45（GMT+8）
> 设备：联想拯救者 Y700 四代（TB322FC，12+256，Android 15 / ZUXOS 1.1.11.044，KernelSU 3.2.4，已 root）
> 状态：**可运行原型（M1 大部分完成）**；还有 1 个已知 bug 待收尾，自动模式待验证。

---

## 0. 给接手的 AI：先读这一段

1. 用户的目标、已确认的需求与设计取舍都在本文第 1～2 节，**不要重新问一遍已经定下来的事**。
2. 当前代码能编译、能跑：虚拟屏 + 电视/平板双路同帧输出 + 预览触控/双指注入 + 虚拟桌面/应用面板/内置键盘/最近任务/兼容镜像按钮均已实现。
3. **唯一阻塞性 bug**：内置键盘向虚拟屏输入文字时，只有第一个字符能到；直接给守护进程发 `txt <base64>` 也只进 1 个字符，而系统 `input -d <vd> text` 正常。最后一次改动（`Injector` 的 `injMode(ev, 1)` 同步注入）已构建并部署，但**未验证成功**，详见第 6 节。
4. 构建工具链统一放在 `D:\dev\tools`（JDK17 + Android SDK + adb，各项目共用，已配用户环境变量与 PATH，详见第 4 节）；`.tools/debug.keystore` 已附带，保留同一签名，可直接 `adb install -r` 覆盖。
5. 与用户的协作约定：**每 ≤10 分钟汇报一次进度**；**保持平板常亮**（息屏可能导致 HDMI 输出退出）；用户常不在电脑前，电视画面此前靠 IP 摄像头看（现在可能没电），也可用 `adb root screencap`（见第 5 节）。

---

## 1. 最终需求（用户已逐条确认）

- 设备：Y700 四代，接**有线** 16:9 外接显示器/电视（USB-C DP Alt Mode；用户电视为小米 TV，HDMI2，4K 16:9）。
- 最初想法是"投屏时把平板分辨率改成 16:9（默认 3040×1710 / 395dpi），可恢复、重启恢复原生、触摸不失灵"。
- 用户随后接受更优方案：**「扩展投送」**——平板本机画面**完全不变形、不改 wm size/density**；投送时平板只做**外接画面的预览 + 触控/键盘输入**，不保留"本机一边用、外接一边看"的双用模式。退出投送回到平板自己的桌面。
- 原"改分辨率"方案降级为兜底：**「兼容镜像」**（`wm size 3040x1710` + `wm density 395`，15 秒确认倒计时自动回滚，重启/兜底还原）。
- 要求先出 UI 和设计文档、再写代码（均已产出，见 `docs/`、`ui/`）。
- 其它偏好：平时少用 ZUI 电脑模式；App 尽量简单；可给最高权限。

## 2. 技术架构（已实测通过）

- 普通数据 App `com.y700.probe`（"Y700 扩展投送"，debug 签名，`QUERY_ALL_PACKAGES`），开机由 KernelSU 模块 `y700ext` 的 `service.sh` 拉起 root 守护进程 `com.y700.probe.Injector`（`app_process`）。
- **虚拟屏**：App 内 `DisplayManager.createVirtualDisplay("y700-vd", W, H, dpi, ...)`，`PUBLIC | OWN_CONTENT_ONLY`，**不受信任**（因此没有 ZUI 任务栏/状态栏遮挡）。可选 2560×1440@320dpi（默认，1280×720dp）或 1920×1080@240dpi（均 16:9）。
- **同帧双路渲染**：`Mirror.java` 用 EGL/GLES 把 VD 的 `SurfaceTexture` 同帧画到（a）电视上的 `Presentation` 的 `SurfaceView`（全屏 16:9），（b）平板的预览 `SurfaceView`。纯 GPU 合成，不抓屏/转码。
- **把 App 全屏启动到 VD**：守护进程执行 `am start --display <vdId> --windowingMode 1 ...`（`--windowMode/--windowingMode 1` 必需，否则 ZUI 会塞成小窗）。
- **输入回传**：App 把预览上的坐标按比例映射到 VD 坐标，写入私有 FIFO `/data/user/0/com.y700.probe/files/inj.fifo`（App 创建；root `ksu` 域可读），守护进程读取后经反射 `InputManagerGlobal.injectInputEvent(ev, mode)` 并 `setDisplayId(vd)` 注入；不走 socket/su（KernelSU 下 su 命名空间隔离、SELinux 拒 socket）。
- **KernelSU 关键事实**：本机 KernelSU 3.2.4 是 metamodule 架构且未装 metamodule → 模块的 `system/` 不挂载（无法 priv-app），但 `service.sh` 等脚本会执行。因此**不要**再做特权 App / `/system` 方案，也不要为此装 metamodule。
- **权限**：`ADD_TRUSTED_DISPLAY`、`INJECT_EVENTS`、`INTERNAL_SYSTEM_WINDOW` 均为 signature 级，普通 App 拿不到，全部交给 root 守护进程。ZUI 的"读取应用列表"用 `appops set com.y700.probe GET_INSTALLED_APP allow` 放行（`service.sh` 每次开机/守护循环里都会补设）。

### 2.1 FIFO 协议（App → 守护进程，文本行）

| 行 | 含义 |
|---|---|
| `id <vdId>` | 当前虚拟屏 display id |
| `d/m/u x y` | 单指按下/移动/抬起（坐标已换算为 VD 像素）|
| `mt <pid> <action> <t> <t2> <count> <x1> <y1> <p1> ...` | 多指批量事件（`Injector.handleTouch`）|
| `mm x y` / `mc x y` / `ms x y delta [dir]` | 鼠标悬停/点击/滚动 |
| `key <keycode> [meta]` | 单键（返回/Home/音量等）|
| `txt <base64>` | 文本（按 `KeyCharacterMap.VIRTUAL_KEYBOARD` 转键事件）|
| `am <am start 参数>` | 在 VD 上启动 Activity（自动加 `--display <vd> --windowingMode 1`）|
| `am0 <am start 参数>` | 在 display 0 上启动 |
| `mirror 3040x1710 395 15` / `mirror_ok` / `mirror_reset` | 兼容镜像：执行 wm size/density + 15s 自动回滚；确认保留；还原 |
| `q` | 退出 |

日志：`Y700Injector`（logcat）、`/data/local/tmp/y700inj.log`；App 侧 tag `Y700Probe`、`Y700Pad`、`Y700Desk`、`Y700Bridge` 等。

## 3. 压缩包内容与文件职责

```
Y700/
├─ README-交接.md              ← 本文件
├─ docs/
│  ├─ 设计文档-v0.3.md          ← 主方案（扩展投送）设计，最新
│  ├─ 设计文档-v0.2.md          ← 旧方案（改分辨率）存档
│  ├─ S0-验证结果.md            ← 链路可行性实测记录（12-16）
│  └─ screenshots/             ← 调试过程截图（d0 平板 / tv 电视，非最终 UI）
├─ ui/
│  ├─ mockup-v0.3.html         ← 三屏 UI 原型（主界面 / 投送中 / 兼容镜像）
│  └─ mockup.html              ← 旧原型
├─ probe/                      ← 唯一源码工程（无 Gradle，手写构建）
│  ├─ AndroidManifest.xml
│  ├─ build.bat                ← aapt2 + javac + d8 + zipalign + apksigner，输出 probe/out/probe.apk
│  └─ src/com/y700/probe/
│     ├─ MainActivity.java     ← 主页 + 投送界面（预览/控制条/键盘/面板/光标/兼容镜像弹层），~893 行
│     ├─ HomeView.java         ← 自绘主界面（开始投送、分辨率选择、兼容镜像）
│     ├─ Mirror.java           ← EGL/GLES 把 VD 同帧渲染到 TV + 预览
│     ├─ Injector.java         ← root 守护进程：FIFO、注入、am、兼容镜像 wm size
│     ├─ Bridge.java           ← App 侧 FIFO 写入/连接
│     ├─ CastChrome.java       ← 投送中控制条（返回/主页/多任务/键盘/应用/直接触控/断开）
│     ├─ KbdView.java          ← 内置屏幕键盘（发送 key/txt）
│     ├─ AppPanel.java         ← 应用面板（分页、启动到 VD）
│     ├─ Recents.java          ← 最近任务数据/面板
│     ├─ DeskActivity.java     ← VD 上的虚拟桌面（可启动应用磁贴）
│     ├─ MirrorOverlay.java    ← 兼容镜像确认弹层（保留 / 还原倒计时）
│     ├─ MirrorTileService.java← 快捷设置磁贴：还原主屏
│     ├─ CursorView.java       ← 预览上的触摸光标
│     ├─ PadTestActivity.java  ← 在 VD 上验证触控/按键/文字的测试页
│     └─ U.java                ← 自绘 UI 工具（颜色/图标/圆角等）
├─ module/y700ext/             ← 推送到设备 /data/adb/modules/y700ext/
│  ├─ module.prop
│  ├─ service.sh               ← 开机：常亮、清理残留 wm size/density、放行权限、启动守护；HDMI 插入自动拉起 App(auto)
│  └─ app/Y700Probe.apk        ← 预编译 APK（与当前源码一致，sha256 1d63ae99…）
├─ tools/
│  ├─ deploy.sh                ← 安装 APK + 推送模块 + 重启守护（依赖 D:\dev\tools 的 adb 与设备在线）
│  ├─ deploy_daemon.sh         ← 设备端守护重启脚本（deploy.sh 会推到 /data/local/tmp）
│  └─ eyes.py                  ← 用平板 root screencap 截内屏/电视/虚拟屏（需 Python + Pillow）
├─ .tools/
│  ├─ debug.keystore           ← 打包签名密钥（保留它以保持签名一致，可覆盖安装）
│  └─ apkpath.txt              ← 设备上已安装 APK 路径记录（仅参考）
└─ .workbuddy/memory/          ← 工作记录（2026-12-16.md、2026-12-17.md，含踩坑与状态）
```

**未包含**：JDK17、Android SDK、platform-tools（已统一到 `D:\dev\tools`，不随仓库分发）；`.tools/` 下的浏览器缓存、`jdk17.zip`、`pt.zip` 等临时文件（共 1.2GB）；`tmp/` 下大体积原始 PNG；构建中间产物 `probe/out/`（干净重编即可）。

## 4. 开发环境（工具链统一在 `D:\dev\tools`）

JDK、Android SDK、adb 已集中放在 `D:\dev\tools`，各项目 / 各 AI 共用；`probe/build.bat`、`tools/deploy.sh`、`tools/eyes.py` 等脚本直接引用该路径，**不要**再往项目里放 `.tools/jdk17`、`.tools/sdk`。

| 组件 | 位置 | 说明 |
|---|---|---|
| JDK 17 | `D:\dev\tools\jdk17` | OpenJDK 17.0.21.1+2 |
| Android SDK | `D:\dev\tools\android-sdk` | `platforms\android-35`、`build-tools\35.0.0`（aapt2 / d8 / zipalign / apksigner）、`cmdline-tools\latest`、`licenses` |
| adb | `D:\dev\tools\android-sdk\platform-tools\adb.exe` | 已在 PATH 内，可直接 `adb` |

- 用户级环境变量已配置：`JAVA_HOME=D:\dev\tools\jdk17`、`ANDROID_HOME=D:\dev\tools\android-sdk`、`ANDROID_SDK_ROOT=D:\dev\tools\android-sdk`；PATH 追加了 `jdk17\bin`、`platform-tools`、`build-tools\35.0.0`、`cmdline-tools\latest\bin`，**新开终端**即生效。
- 新电脑 / 重装系统：按上表装一份 JDK17 + Android SDK 到 `D:\dev\tools`，补同样的用户环境变量即可（`sdkmanager` 在 `cmdline-tools\latest\bin`，licenses 已接受）。
- **确认密钥**：项目内 `.tools\debug.keystore` 已随仓库附带；`build.bat` 在该文件不存在时会**重新生成**新密钥，那样旧 App 必须卸载重装才能覆盖安装。
- **Python 3 + Pillow**（可选，仅 `tools/eyes.py` 截屏用）。
- **Git Bash**（所有 adb 命令前加 `export MSYS_NO_PATHCONV=1` 防路径被改写）。
- **连设备**（同一 Wi-Fi；IP 可能变，先 `ping` 或看路由器）：
   ```
   adb connect 192.168.124.9:5555
   adb devices
   ```
   原环境：平板 `192.168.124.9:5555`；小米电视 `192.168.124.7:5555`（用户授权可切 HDMI2/PC 模式）；IP 摄像头 `http://192.168.124.12:8080/shot.jpg`（供看真实电视画面，电量可能已耗尽，非必需）。

### 构建与部署

- 构建（在项目 `probe\` 目录）：`build.bat`（PowerShell 或 cmd 均可；PowerShell 直接 `.\build.bat`）。成功输出 `BUILD_OK ...\probe\out\probe.apk`。
- 一键部署（Git Bash，在项目根目录）：`bash tools/deploy.sh`
  做的事：`adb install -r probe/out/probe.apk`；把 `service.sh`、`module.prop`、`app/Y700Probe.apk` 推到 `/data/local/tmp`；调用 `tools/deploy_daemon.sh` 覆盖到 `/data/adb/modules/y700ext/` 并杀掉重启 `app_process` 守护进程。
- 手动启动 App（注意 `--display 0`，否则可能落到电视上变 ZUI 小窗）：
  ```
  adb -s 192.168.124.9:5555 shell "am start --display 0 -n com.y700.probe/.MainActivity"
  adb -s 192.168.124.9:5555 shell "am start --display 0 -n com.y700.probe/.MainActivity --ez auto true"   # 自动开始投送
  ```
- 设备 root 语法：`adb shell "su 0 -c '...'"`（`su 0` 后命令需正确引用；`su 0 -c 'screencap ...'`）。
- 看日志：`adb logcat -d -s Y700Probe:* Y700Injector:* Y700Pad:* Y700Desk:* Y700Bridge:* | tail -30`
- 删除模块（彻底停用，重启生效）：`adb shell "su 0 -c 'rm -rf /data/adb/modules/y700ext'"` 后重启；临时停守护：`su 0 -c 'for p in $(ps -A -o PID,NAME | awk "\$2==\"app_process\"{print \$1}"); do kill $p; done'`（`service.sh` 的守护循环可能再拉起，需先删模块或停循环）。

## 5. 看画面 / 验证方法

- `python tools/eyes.py d0 tv` → 截平板（display 0）和电视（非 0 外接屏），缩放到 `tmp/shots/{d0,tv}.jpg`；`python tools/eyes.py vd` 尝试截虚拟屏。它用 `dumpsys SurfaceFlinger --display-id` 动态找 SurfaceFlinger display id，**没有写死 display id**。
- 也可用 IP 摄像头看真实电视。
- `inputs` 测试：`adb shell "input -d <vdId> tap x y"`（需要聚焦窗口可触摸；仅作对照，正式链路走 FIFO）。

## 6. 当前缺陷与未验证项（接手重点）

### A. 内置键盘文字输入只进第一个字符（阻塞）
- 现象：内置键盘 `KbdView` 逐键发 `txt <base64>` / `key`；在 `PadTestActivity` 输入 `hi` 只有 `h` 到达；直接向 FIFO 写 `txt YWJj`（"abc"）也只有 `a`；系统 `input -d <vd> text abc` 正常。`Log.i` 显示守护进程对每个键都执行了注入且返回 true，但 App 只收到第一个字符。
- 已做但未验证的修复：`Injector.txt` 与 `key` 从异步注入（`inj(ev)` → `injectInputEvent(ev, 0)`）改为同步注入 `injMode(ev, 1)`（`INJECT_INPUT_EVENT_MODE_WAIT_FOR_FINISH`），并每次新建时间戳；最新 APK 已构建、已 `install -r`、模块 APK 与守护进程已更新，但最终验证被中断，**结果未知**。
- 接手后第一步：`bash tools/deploy.sh` 确保设备在跑最新版；启动 App → 开始投送 → 打开测试页/任意可输入 App → 用内置键盘打 `abc`，看 `logcat -s Y700Pad:* Y700Injector:*` 与界面实际文本。
- 若仍失败，备选方向：
  1. 注入 `ACTION_DOWN` 与 `ACTION_UP` 用不同时间戳/稍加间隔，或分次冷却（InputDispatcher 对相同时间戳/连击可能去重）；
  2. 不走键事件，改由 App 内 `InputConnection.commitText`（但需要目标 App 与输入法绑定，较复杂）；
  3. 内置键盘直接调用系统输入法（让系统 IME 在虚拟屏显示/输入），或把焦点保持在 `PadTestActivity` 输入框时测试；
  4. 用 `KeyEvent` 加 `FLAG_SOFT_KEYBOARD` / `SOURCE_KEYBOARD` 不同组合排查；
  5. 临时用 root `input -d <vd> text` 兜底（体验差，但可验证目标 App 是否正常接收）。
- 注：多指触摸（`mt`）、单指 `d/m/u`、`key` 在早期异步模式下已验证能送达（返回键/触摸曾成功）；文字问题特殊，先确认同步模式改动是否影响其它注入并回归。

### B. HDMI 自动进入扩展模式（代码已有，未验证）
- `service.sh` 守护循环每秒读 `/sys/class/drm/card0-DP-1/status`，由非 connected→connected 时唤醒屏幕并 `am start --display 0 -n com.y700.probe/.MainActivity --ez auto true`；`MainActivity` 收到 `auto` 后延迟 500ms 调 `startCasting()`。
- 未验证：开机时已插线是否能触发（起始 `last=""` 会触发）；拔线/重插；电视切换到别的 HDMI 源；`card0-DP-1` 路径在别的核/口是否一致；自动退出/拔出后清理；重复启动幂等。需要实测并补日志。service.sh 由用户/维护者手动同步到设备（`deploy.sh` 已做）。

### C. 其它待完善
- 投送分辨率切换、输入模式（"直接触控" vs 鼠标模式）、设置持久化（SharedPreferences）等需回归。
- `HomeView`/`CastChrome` 视觉与 `ui/mockup-v0.3.html` 对齐的细节打磨；`main` 右上角文字裁剪问题已修过一版（`tr2` 改为右对齐），需再确认。
- 兼容镜像（兜底 `wm size 3040x1710`、`density 395`，15s 自动回滚、快捷磁贴还原、开机清理）仅做了基本可用性，需实测回滚与重启恢复。
- 性能：2560×1440 vs 1920×1080 的清晰度/延迟/发热评估未做。
- 调试日志较多（`logcat` 明文打印按键、注入结果），正式收尾时可降级/关闭。
- ZUI 权限 `GET_INSTALLED_APP` 已放行；如换设备/重置需重新 `appops set`。

## 7. 关键坑位清单（别重踩）

1. **不要改 `wm size/density` 做正片方案**——那是兜底"兼容镜像"，主方案靠虚拟屏；主屏 3040×1904/440 不能动。
2. `am start` 到虚拟屏必须带 `--display <vdId> --windowingMode 1`；不带 `--display` 在插电视后可能落到电视屏幕。
3. display id **动态变化**（重启/重插后可能是 2、3、4…）；只能通过 `DisplayManager.getDisplays()` 按 `Display.FLAG_PRESENTATION` / 名称（如 "Mi TV"）/ 非默认屏动态枚举，不能写死。分辨率/密度同理可动态读。
4. 虚拟屏要 `PUBLIC | OWN_CONTENT_ONLY` 且不 trusted，否则 ZUI 任务栏会盖上来。
5. GL 纹理坐标：`SurfaceTexture` 自带方向，顶点和纹理坐标要同向（`{-1,-1,0,0; 1,-1,1,0; -1,1,0,1; 1,1,1,1}` 顺序对应），不要预翻转，否则画面上下镜像。
6. `bundle` 字符串参数用 `--es key value`（`--ez` 只接受布尔）。
7. App 调 `su` 在 KernelSU 下看不见（命名空间隔离），本地 socket 被 SELinux 拒绝 → 保持 FIFO + 常驻 root 守护模式；FIFO 放 App 私有目录 `/data/user/0/com.y700.probe/files/inj.fifo`。
8. 模块的 `system/` 不挂载（无 metamodule）——别把 APK 放 `/system/priv-app` 指望生效；需要特权就装 metamodule，但没必要且有副作用（会挂载其他模块如 hosts）。
9. Bash 调 adb 前 `export MSYS_NO_PATHCONV=1`，否则 `/data/...` 被 Git Bash 转成 Windows 路径。
10. `su 0 -c '...'` 引号/转义：单引号包整条命令，内层双引号；脚本推送后再执行更稳（`tools/deploy_daemon.sh`）。
11. 用户要求平板常亮：`stay_on_while_plugged_in=15`（`service.sh` 开机设），App 自身 `FLAG_KEEP_SCREEN_ON`；别让息屏把 HDMI 弄退出。
12. 用户每 ≤10 分钟要一次进度汇报；改动前说明、改后给可验证结果。

## 8. 建议的下一步顺序

1. 复测键盘文字注入（见 6A），修好后跑通：内置键盘在 `PadTestActivity` 输入英文/数字/退格/回车/中文（中文需输入法方案，若内置键盘不做中文则明确告知用户）。
2. 验证并加固 HDMI 自动进入/拔出清理/重插（6B），补日志与幂等保护（例如 `auto` 只在未投送时触发，避免重复）。
3. 按 `docs/设计文档-v0.3.md` 走查主界面、投送中界面、兼容镜像弹层与 `ui/mockup-v0.3.html` 的差异并打磨。
4. 回归：双指、滚动、长按、应用面板分页/启动、最近任务、关闭投送后 TV 回 PC 桌面/平板回桌面、重启恢复、异常断电后无残留。
5. 性能与画质（1440p vs 1080p；必要时评估 4K 输出），收尾清理调试日志与临时脚本。
