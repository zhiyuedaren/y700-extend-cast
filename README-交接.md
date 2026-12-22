# Y700 四代 16:9「扩展投送」交接说明

> 文档更新：2026-12-21（对应代码状态：2026-12-19 19:45 之后源码未改动）
> 设备：联想拯救者 Y700 四代（TB322FC，12+256，Android 15 / ZUXOS 1.1.11.044，KernelSU 3.2.4，已 root）
> 仓库：https://github.com/zhiyuedaren/y700-extend-cast （Private，`main`；`origin = git@github.com:zhiyuedaren/y700-extend-cast.git`）
> 状态：**可运行原型**；主流程已实现并大部分在真机验证过；未验证项与待办见第 6 节。

---

## 0. 给接手的 AI：先读这一段

1. 用户的目标、已确认的需求与设计取舍在本文第 1～2 节，**不要重新问一遍已经定下来的事**。
2. 当前代码能编译、能跑：2026-12-21 用 `D:\dev\tools` 工具链重新构建通过（`BUILD_OK`，build-tools 35.0.0）。
3. **输入法（2026-12-21 改版）**：投送期间**不再修改系统默认输入法**，不再自动切 LatinIME；虚拟屏里的输入框会直接弹出用户当前的系统输入法（实测微信输入法、ZUI 自带输入法均可输入），预览同步显示并用触摸操作。底部自绘键盘按钮已移除，`KbdView.java` 仅作为未挂载的旧方案保留。详见 2 节与 7 节坑位 12。
4. 构建工具链统一在 `D:\dev\tools`（JDK17 + Android SDK + adb，各项目共用，已配用户环境变量与 PATH，见第 4 节）；签名密钥 `.tools/debug.keystore` 随仓库附带，保持签名一致，可直接 `install -r` 覆盖安装。
5. 与用户的协作约定：**每 ≤10 分钟汇报一次进度**；**保持平板常亮**（息屏会触发退出投送）；用户常不在电脑前，验证画面用 `adb exec-out screencap` 或 `python tools/eyes.py`（见第 5 节）。
6. **文档时点提醒**：`docs/设计文档-v0.3.md` 是 12-16 的设计稿，部分已被实现取代（「兼容镜像 / 改分辨率」整个方案已移除；虚拟屏改为由 root 守护进程创建的受信任虚拟屏；首页只保留「开始扩展投送」）。**以本文件与源码为准**；`ui/mockup-v0.3.html` 也只是早期原型，当前界面视觉以 `ui/preview-v0.5.html` 与源码为准（`preview-v0.4.*` 是上一版设计稿）。

---

## 1. 最终需求（用户已逐条确认）

- 设备：Y700 四代，接**有线** 16:9 外接显示器/电视（USB-C DP Alt Mode；用户电视为小米 TV，HDMI2，4K 16:9）。
- 最初想法是"投屏时把平板分辨率改成 16:9"，随后定稿为更优方案：**「扩展投送」**——平板本机画面**完全不变形、不改 `wm size` / `wm density`**；投送时平板只做**外接画面的预览 + 触控/键盘输入**，不保留"本机一边用、外接一边看"的双用模式。退出投送回到平板自己的桌面。
- 早期的兜底方案「兼容镜像」（`wm size 3040x1710` + `density 395`、15s 回滚、快捷磁贴）**已于 12-19 整体移除**（`MirrorOverlay`、`MirrorTileService`、首页按钮、`Injector` 的 `mirror*` 命令全部删除）。现在**任何情况下都不改主屏参数**；`service.sh` 开机仍执行 `wm size reset` / `wm density reset` 仅作历史残留清理。
- 要求先出 UI 和设计文档、再写代码（均已产出，见 `docs/`、`ui/`）。
- 其它偏好：平时少用 ZUI 电脑模式；App 尽量简单；可给最高权限。

## 2. 技术架构（当前实现，已实测）

- 普通数据 App `com.y700.probe`（"Y700 扩展投送"，debug 签名，`QUERY_ALL_PACKAGES`），开机由 KernelSU 模块 `y700ext` 的 `service.sh` 拉起 root 守护进程 `com.y700.probe.Injector`（`app_process`），并维护常驻循环 + HDMI(DP-1) 插入自动拉起 App（`--ez auto true`）。
- **受信任虚拟屏（由 root 创建）**：虚拟屏改由**守护进程**创建，flags = `PUBLIC | OWN_CONTENT_ONLY | VIRTUAL_DISPLAY_FLAG_TRUSTED(0x400)`。原因：普通 App 只能建不受信任的 VD，实测会把第三方 App 内部 `startActivity`（如 B 站播放页）丢回主屏；受信任 VD 才正常。缺 `OWN_CONTENT_ONLY` 时受信任 VD 会默认镜像主屏，投送瞬间主屏画面（含预览）递归叠进 VD 产生鬼影，所以两者都必需。
  - 守护进程用 `ServiceManager.addService("y700vd", binder)` 注册自定义 Binder：`code 1` = 创建 VD（入参 App 的 `Surface`、w、h、dpi，返回 displayId），`code 2` = 释放 VD。
  - App 侧 `VdBridge` 负责等待/调用该 Binder；守护进程通过广播 `com.y700.probe.HANDOVER`（`VdReceiver`）把 Binder 交到 App 进程（App 直接 `getService` 被 hidden API 拦，`ContentProvider.call` 通道也被系统拒——`VdProvider.java` 是早期尝试，**未在 Manifest 注册、已弃用**）。App 投送前发 `need_binder` 触发交接。
- **分辨率**：可选 2560×1440@320 dpi（默认）、1920×1080@240、3840×2160@480（`resolutionIdx` 0/1/2，存 `SharedPreferences("y700")` 的 `res`）。
- **同帧双路渲染**：`Mirror.java` 用 EGL/GLES 把 VD 的 `SurfaceTexture` 同帧画到（a）电视上的 `TvPresentation`（`Presentation` 内的 `SurfaceView`，全屏 16:9）、（b）平板预览 `SurfaceView`。纯 GPU 合成，不抓屏/转码。预览缓冲固定 **1600×900（严格 16:9）**，`SurfaceView` 也按 16:9 布局并**顶部对齐**（Y700 上实测 view `3040×1710` 位于 y=0..1710，缓冲到屏幕横纵缩放同为 1.9×，不拉伸），交给合成器等比放大（省 GPU）；打开应用面板时 `setPreviewInterval(6)` 把预览降到 1/6 帧率（**不能直接停**，停了会触发静止垃圾帧）。每帧**先提交预览、再渲染电视**，`glmirror` 线程为显示优先级，避免电视端 `eglSwapBuffers` 等 VSYNC 拖住预览；每秒日志输出逐帧统计（`fps= n= ivAvg= p50= p95= max= >20ms= >34ms= qAvg= qMax= tvAvg= tvMax= tvSwapAvg= tvSwapMax= pvAvg= pvMax= pvSwapAvg= pvSwapMax=`），4K 电视实测稳态 60fps、无 >20ms 长帧。
- **v0.5「石墨墨绿」UI（2026-12-21 已落地）**：全局配色从荧光黄绿 `#C9F43F` + 冷蓝黑改为青玉绿 `#4ADEA8` + 玄墨 `#0A0F0E` / 石墨绿 `#141D1A`；绿色只用于主操作、在线、选中和正常负载，普通控件中性灰白，信息/提醒/危险分别用 `#7DB7E8` / `#F2B866` / `#FF7A76`。`U.java` 定义色板，`HomeView` / `AppPanel` / `DeskActivity` / `CursorView` 同步换色。
  - **画面严格 16:9、顶部对齐、视频区域零遮挡**：`MainActivity.fitPreview16x9()` 把 `SurfaceView` 设为屏幕顶部的 16:9 区域（Y700 实测 `3040×1710`，缓冲固定 `1600×900`，横纵同为 1.9×）。主屏 3040×1904（16:10）比 16:9 多的 **194px 全部留给底部一体控制台**；不再有顶部 HUD，也没有任何渐变/按钮/文字压在视频上。电视端不经过 `CastChrome`，仍是纯 16:9 满屏。不要再用 `match_parent(-1,-1)` 铺满 `SurfaceView` 或改动 1600×900 缓冲，否则会重犯纵向拉伸。
  - `CastChrome.java` 重写为 1600×1002 虚拟画布上的**底部一体控制台 · 单行大按钮版**（虚拟 y=900..1002，物理 y=1710..1904，高 194px）：整块不透明石墨底 + 顶部 1px 青玉描边，**只有一行，全部垂直居中于 y=951**，不再上下分两行；不放“扩展投送中”标题、“直接触控 · 已连接…”提示、“主屏…未改动”胶囊。
    - 左侧四个大号圆角按钮（y=912..990，90×78，圆角20，图标26 + 文字14.5）：返回 / 主页 / 多任务 / 应用，x=28..418。
    - 中间全部状态横向排开（x≈436..1244）：输出 `3840×2160` + `60Hz` 与帧率数值用 **30px 大字**（旧版 20px），帧率≥59.5 青玉绿并带小号“稳定”；**渲染负载**（数值 24px，`Mirror.renderMs` 单帧电视+预览耗时/16.7ms）、**GPU/CPU**（24px + 4px 进度条）；负载颜色 <70% 青玉绿、70–90% 琥珀、>90% 珊瑚红。
    - 右侧三个独立大号按钮（同为 y=912..990、高78、圆角20、图标26 + 文字14.5）：直接触控（108 宽，当前模式青玉渐变高亮）、触控板（92 宽，当前模式时高亮）、珊瑚红 断开（92 宽），x=1260..1572；点当前已激活的模式不动作，点另一个才切换。`CastChrome.setState` 不接收主屏文案参数。
  - `CastChrome` 只在底部控制台区域绘制并消费触摸；视频区域触摸直接落到预览 `SurfaceView`。设计稿/预览见 `ui/preview-v0.5.html`、`ui/preview-v0.5-cast.png`（`preview-v0.4.*` 为上一版顶部 HUD + 悬浮底栏，已废弃）。
- **v0.6「应用与任务中心」（2026-12-21 已落地并真机验证）**：预览稿见 `ui/preview-v0.6-apps.html` / `ui/preview-v0.6-*.png`。
  - `AppPanel.java` 重写为 1600×1002 平板覆盖层：**应用库**按用途自动归类（影音/游戏/社交/办公/工具/系统，真实应用44个的计数来自 `PackageManager` 启动器列表 + `ApplicationInfo.category`/关键词归类），每张卡片右上角可见图钉，点按即固定/取消并显示6.5秒“撤销”条（`DeskPins.setPinned` 幂等设置）；不再用长按切换固定。**运行中**每0.9秒向守护请求真实 VD 任务，按包名合并窗口，显示“虚拟屏运行中 / N 个窗口 / 是否固定首页”，支持切回前台、点“关闭”二次确认、全部关闭二次确认；长按任务卡片进入“强制停止”二次确认（仅卡死兜底）。`Recents.java` 仍保留为历史记录，不再作为最近任务界面。
  - `Injector.java` 新增 `vd_tasks <vd>`：反射 `ActivityTaskManager.getAllRootTaskInfosOnDisplay`（回退 `getTasks(200,false,false,vd)`），只列该 VD 任务并排除 `com.y700.probe` 自身，原子写 `files/tasks.txt`（`ok <epochMs> <vd>` + `task <taskId> <pkg> <cls>` + `end <n>`）。`vd_close <vd> <pkg>` 仅对匹配包名的 VD 任务调用 `removeTask(taskId)`，等待700ms后重写快照；`vd_fs <vd> <pkg>` 才调用 `am force-stop <pkg>`（停整个包，会影响主屏同一应用）。
  - `DeskActivity.java` 重做虚拟屏首页（1280×720 设计稿 / 3840×2160 3× 渲染）：石墨墨绿大时钟、固定应用磁贴、右上“整理首页”入口与计数；**长按磁贴只弹二次确认，不直接移除**，默认“取消，保留”，确认后移除并给6.5秒“撤销”条；整理模式下磁贴右上角显示珊瑚红 − 按钮，点击同样二次确认。`DeskPins.setPinned` 返回是否发生变更，供撤销条判断。
  - 实测：图钉固定/取消与撤销恢复 prefs；首页长按弹窗期间固定列表不变、取消保留、确认后移除、撤销恢复；VD 内运行 MPV/哔哩哔哩时任务中心列出真实任务，关闭哔哩哔哩仅移除其 taskId，MPV 任务保留，应用仍安装、首页固定不变；全部关闭移除全部 VD 任务而快捷方式保留。
- **把 App 全屏启动到 VD**：守护进程执行 `am start --display <vdId> --windowingMode 1 ...`（投送开始后自动启动 `DeskActivity` 作为 VD 桌面）。
  - **线缆热插拔（热切）**：`MainActivity.onDisplayRemoved()` 不再 `stopCasting`，仅 `detachTvPresentation()`：`tvPres` 置空/dismiss、`Mirror.setTvSurface(null)` 在 GL 线程 `detachTv()` 销毁电视 EGLSurface，虚拟屏、解码任务、平板预览与触控继续；`onDisplayAdded()` 在 `casting=true` 时 `attachTvPresentation()` 重建 Presentation/EGLSurface 自动接回。`TvPresentation` 的 SurfaceHolder 回调校验 `tvPres == this`，忽略旧屏迟到回调。实测插线播放 MPV（约26fps、tvAvg>0）→物理拔线：同 PID/同 task、无 stopCasting/vd_clean、预览帧继续且 `tvAvg=0`→物理回插：自动新挂载、同一 task 继续播放且 `tvAvg>0`。`launchOnVd` 启动后 `ensureLaunchOnVd()` 轮询真实任务落点，若系统误投到外接屏则用 `moveRootTaskToDisplay` 迁回目标 VD（日志 `am post-move`，仅针对本次 `-n` 组件，避免热插后新应用跑到电视端）。
  - **手动翻转平板界面（只切横屏朝向）**：首页顶栏和投送底部控制台各有一个“翻转界面”按钮（`HomeView.rRotate` / `CastChrome.rRotate`，图标 `U.iconRotate`）。`MainActivity.toggleUiOrientation()` 在 `SCREEN_ORIENTATION_LANDSCAPE` 与 `REVERSE_LANDSCAPE` 间切换并持久化 `SharedPreferences("y700").ui_reverse`（默认 false 原方向）；冷启动读取后立即 `applyUiOrientation()`。只旋转 `MainActivity` 宿主 UI 180°，不调用虚拟屏旋转，`TvPresentation`/`Mirror`/`DeskActivity` 均不变。实测 display 0 rotation `1↔3`，VD rotation 保持0；播放中翻转同一 PID、MPV 同进程继续出帧约25–28fps；`ui_reverse=true` 冷启动仍为反向，`false` 恢复原方向。底部控制台右侧为新增按钮调整为 直接触控100dp?（设计px100）/触控板88/翻转88/断开88，指标区让位到430..1170。
  - **主页按钮与画中画**：底部“主页”不是系统 HOME，而是让守护启动 `DeskActivity`。视频应用（如视界 MPV）自动画中画开启时，离开会被系统缩成右下角 PiP。守护在 `am ... DeskActivity` 启动前枚举目标 VD 当前 `visible=true` 的第三方任务，临时把其 `cmd appops set <pkg> PICTURE_IN_PICTURE ignore`，启动桌面约 800ms 后恢复原 appop（日志 `pip home suppress/restore`）。效果：主页只把播放应用留在后台 `mode=fullscreen visible=false`，桌面完整显示无小窗；再次启动该应用恢复全屏继续播放。另：实测 MPV 的 PiP 窗口仍能收到我们注入的触摸（InputDispatcher 转成窗口内局部坐标），其小窗内控件行为属系统/应用侧，本方案直接避免正常主页路径触发 PiP。
- **输入回传**：App 把预览坐标按比例映射为 VD 坐标，写入私有 FIFO `/data/user/0/com.y700.probe/files/inj.fifo`（`Bridge`；App 创建，root `ksu` 域可读），守护进程读取后反射 `InputManagerGlobal.injectInputEvent(ev, mode)` 并 `setDisplayId(vd)` 注入。
  - 直接触控：多指 `mt`；MOVE 事件每 vsync 合并一次再发（`coalesceMove`，可用 DEBUG 广播关）。
  - 触控板模式：`mm` 悬停 / `mc` 点击 / `ms` 滚动，`CursorView` 画指针。
  - 触控时延画像 `tprof`：`0` 同步+原始时间；`1` 异步+原始时间；`2` 异步+事件时间取注入时刻（**默认**）；`3` DOWN/UP 同步、MOVE 异步+注入时刻。默认异步的原因：同步注入在目标窗口无输入焦点时会阻塞 5 秒，把 DOWN→UP 间隔拉长，WebView 会判成长按并发 `ACTION_CANCEL`。
  - 按键：`key <keycode> [meta]`（控制条返回等）与旧内置键盘的 `txt <base64>` 走 `injSmart()`——默认同步注入（保证顺序与送达），单次耗时 >400ms 说明 VD 窗口还没焦点，接下来 2 秒自动降级为异步，避免每键卡 5 秒。`txt` 仅支持 ASCII，正常界面已不再发送。
  - **输入法（当前策略）**：投送启动/退出都不改 `default_input_method`，用户选定的微信输入法或 ZUI 自带输入法保持为默认；VD 上的 EditText 获得焦点后由系统输入法弹出键盘，预览回显、触摸注入即可输入中文/候选。旧版 App 会自动发 `ime_on` 切 LatinIME（微信输入法的 HLD 服务会吞掉守护进程合成的 `txt/key` 按键注入，故当时自绘键盘只能配 LatinIME）；该自动切换已删除，守护里的 `ime_on/ime_off` 仅留作调试命令，FIFO 关闭/守护启动仍会清理旧版本遗留的备份 `/data/local/tmp/y700_ime_backup`。
- **虚拟屏守卫 `VdGuard`**：VD 销毁后系统会把其上的 Task 挪回 display 0（表现为 DeskActivity/PadTestActivity 盖住平板）。运行在 VD 上的 Activity 注册显示监听，一旦发现自己在 display 0 就 `finishAndRemoveTask()`。断开投送时 `MainActivity.stopCasting` 先发 `vd_clean <vd>` 让守护进程移除该 display 上全部 task，350ms 后 `Mirror.stop()` 释放 VD，再 `ime_off`。
- **退出条件**：控制条「断开」、Back 键、外接显示器拔出（`onDisplayRemoved`）、息屏（`ACTION_SCREEN_OFF`）都会 `stopCasting`，回到平板桌面。
- **仅预览模式**：没接外接屏也允许点「开始扩展投送」——只创建 VD + 平板预览 + 触控注入（便于无线缆测试），不建 `TvPresentation`。
- **防垃圾帧心跳**：外接屏接入且停在首页且未投送时，内屏 DPU 会周期性打出一帧垃圾帧（右侧 1/3 闪矩阵）。`MainActivity.beat` 每 16ms 让 `HomeView` 提交 3×3 像素无效区顶住显示管线；`HomeView.update` 内容不变不重绘、渐变缓存。
- **KernelSU 关键事实**：本机 KernelSU 3.2.4 是 metamodule 架构且未装 metamodule → 模块的 `system/` 不挂载（无法 priv-app），但 `service.sh` 等脚本会执行。因此**不要**再做特权 App / `/system` 方案，也不要为此装 metamodule。
- **权限**：`ADD_TRUSTED_DISPLAY`、`INJECT_EVENTS`、`INTERNAL_SYSTEM_WINDOW` 均为 signature 级，普通 App 拿不到，全部交给 root 守护进程。ZUI 的"读取应用列表"用 `appops set com.y700.probe GET_INSTALLED_APP allow` 放行（`service.sh` 每轮循环补设）。

### 2.1 FIFO 协议（App → 守护进程，文本行）

| 行 | 含义 |
|---|---|
| `id <vdId>` | 设置当前虚拟屏 display id（`<=0` 清除） |
| `mt <maskedAction> <actionIdx> <downTime> <eventTime> <n> <x1> <y1> <pid1> ...` | 多指触控（坐标已换算为 VD 像素） |
| `mm x y` / `mc x y` / `ms x y delta [hdelta]` | 鼠标悬停 / 点击 / 滚动（触控板模式） |
| `key <keycode> [meta]` | 单键（返回 4 / Home / 退格 67 / 回车 66 等） |
| `txt <base64>` | 文本（按 `KeyCharacterMap.VIRTUAL_KEYBOARD` 转键事件，仅 ASCII/数字/符号） |
| `am <am start 参数>` | 在 VD 上启动 Activity（自动加 `--display <vd> --windowingMode 1`；无 vd id 时忽略）。v0.6 起先解析 `-n pkg/cls`：若同包名任务已在主屏 display 0，根权限调用 `moveRootTaskToDisplay(taskId, vd)` 将已有任务迁到目标 VD、等待280ms再 `am start`，保留任务状态且避免应用被系统拉回普通界面；已在 VD 的任务不重复搬移 |
| `am0 <am start 参数>` | 在 display 0 上启动 |
| `tprof <n>` / `tstat` | 触控注入画像切换 / 打印统计 |
| `need_binder` | 让守护进程重新 `sendBroadcast` 交接 `y700vd` Binder |
| `ime_on` / `ime_off` | 旧版调试命令：切换 / 恢复系统输入法；当前 App 不再发送 |
| `vd_clean <vdId>` | 异步移除该 display 上全部 root task（反射 `ActivityTaskManager`；断开投送时清理整屏） |
| `vd_tasks <vdId>` | 异步查询该 VD 真实任务并原子写 App 私有 `files/tasks.txt`（排除自身桌面） |
| `vd_close <vdId> <pkg>` | 只移除该 VD 上属于 `<pkg>` 的任务（`removeTask`），不 force-stop、不影响其他应用/主屏 |
| `vd_fs <vdId> <pkg>` | 高级兜底：`am force-stop <pkg>` 停整个应用包，再刷新任务快照 |
| `tlist` / `tmove <taskId> <displayId>` | 诊断：列出全部 root task / 把 task 搬到指定 display |
| `vdtest W H dpi` / `vdtest_off` / `svc_test` | 诊断：root 进程自建受信任 VD 测试 / 释放 / 重新注册 Binder 服务 |
| `q` | 忽略（守护进程常驻，不退出） |

日志：`Y700Injector`（logcat）、`/data/local/tmp/y700inj.log`；App 侧 tag `Y700Probe`、`Y700Pad`、`Y700Desk`、`Y700Bridge`、`Y700Panel` 等。

**整机负载采样（root → App）**：App 自身无权读 `/proc/stat` 和 kgsl sysfs，由 `Injector` 的 `y700-perf` 线程每秒采样，原子写入应用私有目录 `/data/user/0/com.y700.probe/files/perf.txt`（`gpu=<整数或-1> cpu=<整数或-1> bypass=<1开启/0未开启/-1未知> t=<毫秒时间戳>`，mode 644）。`Perf.java` 在 `updateChrome()` 每秒读取并校验时间戳（超过 5 秒视为无效显示 `--`）。当前设备 GPU 取自 `/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage`（指数平滑），CPU 取自 `/proc/stat` 相邻两次空闲/总时间差；实测 4K 视频预览时 GPU≈53%、CPU≈24%。`bypass` 由守护每秒执行 `dumpsys zuibattery` 解析 `Battery bypass status:`（App UID 直接读 `/sys/class/power_supply/*` 被 SELinux 拒绝，故走 root），只读不修改旁路开关。该文件只读展示，不参与控制。

**CastChrome 两行遥测面板（v0.6 2026-12-21）**：底部控制台中间 x424..1176、y910..994 改为圆角半透明面板：上排左起 `输出 3840×2160 + 60Hz`、`帧率 xx.x fps`（≥59.5 青玉绿+圆点）、右侧 `旁路充电` 徽标（`已开启` 青玉高亮 / `未开启` 中性灰 / `检测中`）；下排四等分 `渲染 ms`、`GPU %`、`CPU %`、`内存 已用/总量GB`，各带 4px 细条。内存由 `MainActivity.updateChrome()` 的 `ActivityManager.MemoryInfo` 计算 `totalMem - availMem`（GiB，总量为系统可用总内存，约10.9GB而非标称12GB）；所有观测只读。`MainActivity.onLog()` 中 `VD ready` 触发的 `updateChrome()` 已改为 `h.post` 主线程执行，避免 GL 线程跨线程 `invalidate` 被 ViewRootImpl 拒绝导致底栏不绘制。

**触控板模式已移除（v0.6 2026-12-21）**：`CastChrome` 删除“触控板”按钮、`onToggleInput` 监听与 `trackpad` 状态，右侧仅剩 `翻转界面(104×78) / 直接触控(124×78，恒高亮且点击不再切换) / 断开(104×78)`，间距12，位于 x1216..1572；`HomeView` 删除“输入方式”设置行及 `onInputMode/rInput`，设置卡高度292→244，“投送时会发生什么”第3条改为拔线仅暂停电视输出、播放继续。`MainActivity` 启动时强制 `inputMode=0` 并把旧 `y700.input=1` 归零；遗留触控板注入分支不可达。实测首页 OCR 只有逻辑密度与屏幕常亮两行，底栏 OCR 仅翻转界面/直接触控/断开，新翻转按钮中心点击可正常 1↔3 旋转且无 ViewRootImpl/CastChrome 跨线程异常。

**投送亮屏策略与立即息屏（v0.6 2026-12-21）**：`y700.keep_awake` 默认改为 `false`（未写入偏好即关闭；旧显式 true 保留）；首页副标题关闭时显示“约2分钟无操作自动息屏，触屏恢复，投送不断”，打开则投送期间不自动息屏。投送期间 App 始终持 `FLAG_KEEP_SCREEN_ON` 由自己的 `CAST_IDLE_SLEEP_MS=120000` 接管空闲计时：任何主屏 `ACTION_DOWN`（预览、控制栏、应用面板）都重置；关闭时常亮空闲到点、或点击新增底栏“立即息屏”，调用 `sleepHostNow()`。**不再发 `KEYCODE_SLEEP`**：实测真正系统休眠会 Dozing 并让虚拟屏 `visibleRequested=false`、GL 无帧（即便持 Partial WakeLock 也没新帧）。最终方案由守护 `bl_off`/`bl_on` 只读写 `/sys/class/backlight/panel0-backlight/brightness`（保存原值4095并写0），系统保持 Awake；`Mirror.setHostScreenOn(false)` 在背光黑时跳过不可见平板预览提交，仍 `updateTexImage` 消费虚拟屏帧并绘电视，`pvAvg=0` 但 `tvAvg>0`、约27–29fps 连续。首次黑屏触摸由 `MainActivity.dispatchTouchEvent` 消费，不穿透成点击，只恢复背光并重置120秒；停止投送/onDestroy/守护 watchdog（App进程消失2秒内）恢复原亮度。实测开启按钮后8秒及自动120秒：亮度节点0、Wakefulness=Awake、投送/MPV PID不变、电视输出持续；触屏后亮度4095、日志 `touch on dark panel -> restore backlight; casting unchanged`，后续正常触控/预览恢复。底栏右侧最终为 翻转界面90 / 直接触控104 / 立即息屏82 / 断开88（gap8，x1184..1572），面板x424..1176不重叠。

**息屏实现最终修正（覆盖上一段旧的 sysfs/bl_off 方案）**：真机实测直接写 `/sys/class/backlight/.../brightness=0` 不能真正关掉平板灯（用户看到亮屏但预览被跳过而冻结）；真正 `KEYCODE_SLEEP` 会让系统 Dozing 停 VD 出帧。也反编译并实测了联想游戏助手 `com.zui.game.service` 的“息屏挂机/HangUp”：`IWindowManager.enableShortPressOnPowerBehaviorToToggleScreenOnOff(true,true)` 最终调用厂商 `SurfaceControl.setDisplayPowerMode(internalDisplayToken, OFF/NORMAL)`；黑屏期间帧确实继续，但它临时改写硬件电源键策略、接管内部屏电源，需两次物理电源键恢复，还会让外接电视输出随电源键切换甚至任务跑到主屏，与扩展投送不兼容，已弃用并清理测试命令。**最终只用纯应用层黑屏挂机**：`MainActivity.sleepHostNow()` 设置本窗口 `screenBrightness=0`、显示全屏纯黑 `blackoutView` 并把 `previewSv` 设为 INVISIBLE（SurfaceView 独立合成层会穿透普通 View 遮罩）；不改系统休眠、不调用厂商电源接口、不写 sysfs。系统保持 Awake，MVPV 解码与电视输出继续，背光/系统通透性仍由厂商屏幕硬件管理。第一下触摸在 `dispatchTouchEvent` 被消费，不穿透成点击；`wakeFromSoftScreenOff()` 隐藏黑层、恢复预览 VISIBLE、恢复原窗口亮度和120秒计时。实测按钮后日志 `app blackout ON (button)`，触屏后 `touch on blackout -> hide overlay + restore preview/window brightness; casting unchanged`，预览 OCR 恢复桌面。注意：这是**软件黑屏挂机**，省去平板预览可见内容与合成，但不是硬件断电/真正关闭背光，不能达到游戏助手挂机那样的低功耗；持续投送仍耗电。早期 sysfs/host_sleep 相关守护代码不再被 App 调用。

**首屏遥控焦点图（仅 HOST_HOME，已真机验证）**：`HomeView` 构造时 `setFocusable(false)`、`setFocusableInTouchMode(false)`、`setDefaultFocusHighlightEnabled(false)`——遥控由 Activity 分发，整块全屏 View 不能获得系统焦点，否则硬件方向键离开触摸模式后框架会给整页画半透明白色默认焦点高亮（实测全屏灰白罩）；`HomeView` 建立六个逻辑焦点节点：`start / res_2560x1440 / res_1920x1080 / res_3840x2160 / keep_awake / rotate_ui`，统一由 `handleRemoteKey(KeyEvent)` 处理四向与确认，`MainActivity.dispatchKeyEvent()` 仅在 `!casting && home可见` 时接管。冷启动默认焦点 `start`；白色外环+青玉光晕=遥控焦点，青玉底/边仍只表示当前生效值，OK 按下短暂加亮、抬手执行一次（方向键长按可重复移动，OK 长按不重复触发）。邻居表：start↑keep_awake、start→上次停留分辨率（默认当前生效档）；分辨率组←/→三档移动、V0←start、V2→不动、↑rotate_ui、↓keep_awake；keep_awake↑上次停留分辨率、↓start、←/→不动；rotate_ui↓上次停留分辨率、其余方向不动。OK：start→开始投送；分辨率档→只保存该档并留在本档；keep_awake→切换开关并留在本项；rotate_ui→宿主横屏翻转180°且焦点仍在 rotate_ui。支持 DPAD_CENTER/ENTER/NUMPAD_ENTER/BUTTON_A；触屏执行同一 listener 并同步焦点；回到首屏 `onHomeShown()` 清掉 OK 按下态。**输入模态白环**：`remoteFocusVisible` 冷启动默认 true；首屏处理到遥控 Back/方向/OK 时置 true 并显示白色焦点外环；任何手指 `ACTION_DOWN`（含点静态背景或控件）立即置 false、隐藏白环变为普通触摸，触摸仍可操作并同步内部焦点落点（隐藏状态下不再画环）；下一次有效遥控按键重新置 true，从触摸落点继续导航。实测修复后：冷启动 Start 外环亮像素 10128；手指触摸后降为 0；遥控右键后 Start 环为0、焦点移到 res_3840×2160 且其右缘亮像素 197→693，日志 `input mode=touch focus ring OFF` / `input mode=remote focus ring ON`。首屏阶段当时仅做 Home；投送后第二屏见下一段。真机用 `input -d0 keyevent` 验证全部方向边、分辨率选择、常亮开关、翻转界面、开始投送及触摸同步；原偏好已恢复。

**第二屏底座遥控（2026-12-22 已落地并真机验证）**：投送后不再是笼统 CAST，而是先归底座：`MainActivity.remoteOwner` 为 `starting/tile/chrome/app/returning/none`。`CAST_STARTING` 等 `DeskActivity.DeskView.loadApps()` 完成并回调 `onDeskReady()`；有固定图标→`owner=tile`，默认/恢复焦点 `remoteTile`（首次0，返回保留上次）并画白色外环；无图标→`owner=chrome`，默认焦点底栏 `CastChrome.remoteFocus=3` 即“应用”按钮。`DeskActivity.dispatchKeyEvent()` 与 `MainActivity.dispatchKeyEvent()` 都交给同一 `handleSecondScreenKey()`：当系统焦点在 VD 的 DeskActivity 时也能直接路由到底栏，不依赖 MainActivity 有窗口焦点；`owner=app` 时桌面拒绝再转发，防止宿主注入 VD 的按键回到桌面形成循环。图标区：单行最多12个（176×176/gap26，视口1224），左右环形 `remoteMove(±1)`，末个右移回首个、首个左移回末个；`scrollToRemoteTile()` 令焦点居中并夹到 `[0,maxScroll]`，12个实测 `tile1..2 scroll=0, tile3..8=82/284/486/688/890/1092, tile9..11=1174, 右移回tile0 scroll=0，左移回tile11 scroll=1174`。`↑`仅揭示不移动，`↓`隐藏图标环并切 `owner=chrome` 焦点“应用”。底栏顺序 `返回↔主页↔多任务↔应用↔翻转界面↔立即息屏↔断开`（跳过noop直接触控/遥测），左右移动两端停住，OK按下加亮/抬手 `fire()`；`↑`在有图标时回上次图标、无图标停在底栏（实体 Back 新语义见下段）；按钮“返回”OK仍向VD注入Back。触摸：手指点VD桌面/图标隐藏遥控环、同步 `remoteTile` 并归 `tile`；手指点底栏隐藏底栏环归 `chrome`；点图标/抽屉启动第三方置 `owner=app`、`vdThirdPartyForeground=true`，方向/OK/Back/Menu转发VD App（`Bridge key`）；第三方回桌面时 `onDeskReady` 恢复上次图标/空则应用。宿主底栏 Home 在 App 前台时经 `owner=returning` 启动 Desk 并等 `onDeskReady` 回底座。抽屉内部/最近任务内部/整理首页/Home全局拦截/模拟摇杆仍后续；本轮只允许 Back 关闭抽屉浮层，其他导航键暂吞掉。真机日志验证：5图标 `tile0↔…↔tile4` 循环、Down→chrome apps→Left recents→Right apps→Right rotate OK翻转并恢复、Back回tile、Up回tile；OK启动tile1 `com.visionmpv.vision_mpv_mobile` 后 `owner app`、前向按键注入 `key 22 disp=VD r=true/true`，触摸宿主底栏Home后 `owner returning`→`owner tile` 恢复上次tile1；断开按钮现在只打开二次确认（见下段），确认后才清理VD及任务回 `owner none`；临时空pins实测 `tiles=0 → remote focus ON -> apps → owner chrome (desk ready empty->apps)`；临时12 pins实测循环滚动。测试后原5个pins/偏好已恢复；当前最终运行在第二屏 `owner=tile focus0/5`（预览模式，外接线未插）。

**第二屏返回键与断开二次确认（2026-12-22 已真机验证）**：`HOST` 第二屏 `owner=tile` 时实体 Back 不再reveal图标，而是隐藏图标白环、焦点交给宿主底栏“应用”并 `owner=chrome`（日志 `back from tile -> apps`），这一步不提示退出。焦点已在底栏时，第一次实体 Back 仅设置 `castExitBackArmedUntil=uptime+2000ms` 并 `Toast("再次按返回键可退出投屏")`，不退出；仅2秒窗口内第二次 Back 才 `chrome.openExitConfirm()` 打开全屏模态确认框。其他导航键/触摸会清除计时；超时后再次 Back 只会重新提示（实测间隔2.4s两次均只 `back armed`，350ms第三次才 `OPEN`）。`CastChrome` 模态框：标题“退出扩展投送？”，说明断开电视并结束VD所有应用、平板主屏其他应用不受影响；按钮“继续投屏”（默认安全焦点，青玉）和“退出投屏”（珊瑚红危险）。遥控 ←/→ 切焦点，↑/↓ 保持，OK按下加亮抬手触发，Back等同取消；手指触摸按钮有效，点框外不穿透，触摸取消保持普通触摸无白环，遥控取消恢复原按钮白环。`EXIT_CANCEL` 默认 OK/Back 只关闭确认继续投屏并 `owner=chrome`；只有焦点在“退出投屏”时 OK 或触摸“退出投屏”才回调 `onCastExitConfirmed → stopCasting`。触摸底栏“断开”或遥控焦点在断开按 OK 都只调用 `onDisconnect → openCastExitConfirm("disconnect button")`，默认仍为继续投屏；`openExitConfirm`保存 `exitConfirmReturnFocus`，取消后回到打开前的按钮（触摸/遥控断开→disconnect，Back两次从应用锚点进入→apps）。修正了触摸同步：`MainActivity.onChromeFingerDown(h)` 必须调用 `chrome.onChromeFingerDown(h)` 更新 `remoteFocus` 并隐藏白环。真机实测：tile Back→`remote focus OFF / remote focus ON -> apps / owner chrome`；第一次底栏Back截图OCR识别到Toast“再次按返回键可退出投屏”；2.4s超时不算连击；窗口内第二次以及触摸/遥控断开均出现OCR确认框“退出扩展投送？/继续投屏/退出投屏”；默认OK→`CANCEL by remote` PID不变；触摸Continue→`CANCEL by touch`、白环亮像素0、PID不变；触摸“退出投屏”→`YES/stopCasting/vd_clean removed task/vd_devices=0`；触摸断开取消后遥控OK日志 `OK down -> disconnect → OPEN previous_focus=disconnect`，Right→`focus=exit_casting`，OK→`YES/stopCasting/owner none/vd_clean/pid ends`。测试后已重新进入第二屏，最终 `owner=tile tiles=5 focus=0/5`；原偏好 `res=1 keep_awake=true ui_reverse=false` 保持。

**整理首页遥控（2026-12-22 已真机验证）**：正常桌面图标焦点按 `↑` → `DeskView.remoteFocusManage(true)` 顶部“整理首页”白环（日志 `focus manage button`）；空桌面在底栏“应用”按 `↑` 也切到该按钮并 `owner=tile (chrome up -> manage empty)`。管理按钮按 OK：有图标则 `remoteActivateFocused()` 进入 `editMode=true`、`remoteVisible=true`，当前图标显示白色焦点环 + 珊瑚红整理光晕；无图标只 `notifyNoTiles()` Toast“没有图标，无法整理”并保持正常模式，不进入整理。触摸“整理首页”同样检查 `tiles.isEmpty()`，空桌面也 Toast 拒绝；触屏/遥控统一。整理模式中左右环形遍历并自动滚动，上下不动；OK 按下反馈、抬手对当前图标 `openConfirmRemote(tile)` 打开同一个移除确认框（默认焦点“取消，保留”）；手指在整理模式点图标任意位置（包括右上角 X）都改为 `openConfirm(t)`，不再启动 App。移除确认框 `handleRemoveDialogKey`：←/→ 在“取消，保留”/“移除快捷方式”间移动，OK按下加亮抬手执行，Back取消；触摸确认/取消仍走原 `dialogBtnDown`；遥控接管触摸打开的确认框时显示遥控焦点环。整理模式实体 Back → `remoteExitEditMode()` 只退出整理回正常桌面图标焦点，不退出投屏、不进入2秒返回计时。正常桌面“整理首页”焦点按 Down：有图标回上次图标，空桌面回底栏“应用”。移除后保留 `editMode`、刷新 pins 并钳制焦点；若最后一个图标被移除则 `last tile removed -> leave edit mode`、转正常空桌面 `owner=chrome` 焦点回“应用”。真机用当前用户10个pins验证：Up→manage、OK→edit tile0、Right→edit tile1、OK打开“从首页移除「Shizuku」？”默认取消、Back取消、再OK+Right+OK显示 `unpin confirm moe.shizuku.privileged.api → tiles=9 → focus tile=1/9` 且仍整理；Back日志 `exit edit mode by remote Back -> normal desktop tile=1/9`；触摸图标中心/右上角X均 `edit mode touch ask remove label=LocalSend`，触摸取消后遥控可接管取消。临时空pins验证遥控Up→`focus manage button (tiles=0)`、OK `manage OK refused: no tiles` + OCR“没有图标，无法整理”，触摸管理按钮同样拒绝；Down/空桌面返回底栏。临时1个图标验证遥控移除最后一个后 `last tile removed -> leave edit mode → tiles=0 → remote focus ON -> apps → owner chrome`。测试后已恢复测试前用户10个pins及 `res=1 keep_awake=true ui_reverse=false`，最终重新进入第二屏 PID20020 VD254 `owner=tile tiles=10 focus=0/10`。抽屉内部仍后续；本轮未新增远端撤销操作（触摸撤销保留）。

**应用抽屉遥控与长按图钉（2026-12-22 已真机验证）**：`AppPanel.open(0)` 每次重置 `category=-1`（全部）、`scrollLib=0`、`remoteZone=REMOTE_ZONE_APP`、`remoteAppKey=null`、`remoteVisible=true`，进入后默认焦点为“全部”从上到下第一张 App 卡片；日志 `drawer open -> zone=app category=all default=first_app`。右栏遥控：左右按显示顺序逐张移动（行末/分类末接下一项，整体首尾停留），上下按六列网格空间移动，跨分类到下一/上一分类同列并自动纠正短行；`remoteEnsureAppVisible` 保持焦点卡片在设计 y=222..900 可见区并自动滚动到 `scrollLib`，日志 `remote app move dir=... index=.../总数 app=... scroll=...`。顶部副标题随焦点实时提示：未钉显示 `遥控：长按 OK 钉到首页 · 点按 OK 打开应用`（青玉），已钉显示 `遥控：长按 OK 解除钉到首页 · 点按 OK 打开应用`（琥珀）；短按 OK 复用 `perform(HIT_APP)` 启动焦点 App。遥控 OK 按住满 `REMOTE_LONG_MS=560ms` 由 `remoteLongPressTask` 调 `togglePinItem(item,"remote_long")`，长按已固定→解钉，长按未固定→加钉，抬手不再启动 App；`refreshPinned()` 即时刷新图钉/计数/提示，底部 snackbar 仍显示“已固定/已取消固定…撤销”。触摸链路：App 卡片任意非图钉区域用手指按住560ms由原 `longPressTask` 调同一个 `togglePinItem(item,"touch_long")`，抬手不启动；命中右上角小图钉 `HIT_PIN` 不调度长按，仍走 `perform(HIT_PIN)` 点一下切换固定，原有“小图钉点按+6.5秒撤销条”保留；任务卡片长按强制停止逻辑不变。手指一接触抽屉即隐藏遥控环并取消遥控长按计时，同时把遥控锚点同步到触摸的 App/分类，下一次遥控键从该位置继续。Back/栏目：焦点在 App 时 Back→`remoteZone=REMOTE_ZONE_SIDEBAR`、`remoteSidebar=category`，焦点环移到左侧当前栏目（默认全部），右侧内容暂不变；左栏上下移动 `remoteSidebar` 并显示提示 `遥控：↑↓ 选择左侧栏目 · OK 进入右侧应用 · Back 回到桌面`；OK（或→）`remoteActivateSidebar` 选择该栏目，若空显示“该栏目暂无应用”，否则 `category=所选`、右侧滚回顶部、焦点进入该栏目第一张 App；若再从 App 按 Back，左栏锚点对应当前栏目；焦点在左栏时再次 Back→`hideOverlay→MainActivity.panelListener.onClose→enterBaseRemote` 回收正常桌面模式（有图标回上次图标、空桌面回底栏应用；若 VD 第三方 App 仍前台则恢复 owner=app 转发）。`MainActivity.handleSecondScreenKey` 在 panel 可见时全部交 `AppPanel.handleRemoteKey`。真机最终 PID5171/VD257：进入默认首项（Right 1→index1 月光·阿西西），Right→idx2 DroidDeck、Left→idx1、Down→idx3微信输入法；未钉时 OCR“长按 OK 钉到首页”，`input keyevent --duration 1200` 遥控长按日志 `remote OK down → pin toggle source=remote_long app=微信输入法 nowPinned=true`，提示变“解除钉到首页”、概览10，未启动 App；再次长按→`nowPinned=false`、提示恢复“钉到首页”、概览9。连续Down从0→1→3→4→6→12→18→24→30→36→39并 `scrollLib 0→14→195→339→483→627→771→915→1096`，Up返回逐级减少至0附近且焦点回首项。Back日志 `sidebar focus=全部`；Down/Up 日志影音/游戏/影音/游戏切换；OK `sidebar enter cat=游戏 -> first app=月光·阿西西`，截图提示“长按 OK 钉到首页”；类内Right→`index=1/2 DroidDeck`、Left→`index=0/2`；Back→`sidebar focus=游戏`，Up→影音（右侧未确认不变），再Back→`close drawer, return desktop / owner tile (drawer closed)`，PID不变VD仍1。触摸长按微信输入法卡片950ms：`input mode=touch remote ring OFF → pin toggle source=touch_long app=微信输入法 nowPinned=true`（OCR snack已固定到首页、概览10，未启动）；再长按→`nowPinned=false`、概览9、触摸静态副标题恢复。小图钉点按两次：`source=touch_pin_icon nowPinned=true/false`，均未启动 App。触摸后下一次遥控Right：`remote focus ON zone=app → index=4/46 便签`，证明锚点同步。测试前用户偏好（含9个固定App）已原样恢复，测试新增的微信输入法固定已撤销；最终重新自动投送 PID9501 VD258 `owner=tile tiles=9 focus=0/9`，`res=1 keep_awake=true ui_reverse=false`。运行中任务页的遥控导航/长按强停、遥控激活snackbar撤销仍后续；抽屉遥控只作用于应用库 tab0，触摸任务页原逻辑不变。

**应用抽屉两处修正（2026-12-22，取代上段旧描述）**：① 固定概览条不再把图标起点写死为 x=480；现在用 `titlePin.measureText("已固定到首页")` 得到计数起点 `countX=338+标题宽+9`，再用 `np.measureText(pinnedKeys.size()+" / 12")` 得到图标起点 `sx=countX+计数宽+26`，文字和首枚图标之间始终有固定间距。真机当前12个固定App截图 OCR 清晰分行读到“已固定到首页 12 / 12”和首枚 LocalSend；对 raw3040截图在概览条 y=134..178 做亮像素列投影，标题结束设计x≈445.3、计数文字占据456.3..502.1、首枚应用图标从538.4开始，计数末尾到图标有约36设计px空隙，无重叠。② 左栏焦点时 `OK` 只调用 `remoteActivateSidebar()`：`category=所选栏目`、右侧列表滚顶并显示该栏目内容，但 `remoteZone` 保持 `REMOTE_ZONE_SIDEBAR`，焦点白环仍停在左侧当前栏目；只有 `→` 调用 `remoteEnterSidebarApps()` 才把 `remoteZone=APP` 并把焦点移到该栏目第一张App。左栏提示更新为“遥控：↑↓ 切换栏目 · OK 选定并停留 · → 进入右侧应用 · Back 回桌面”。触屏点左栏 `HIT_CAT` 也把遥控锚点同步为 `remoteZone=SIDEBAR`（触摸模式仍无环），下一次遥控键先显示左栏焦点，再按→才进入右侧。真机最终 PID13933/VD259：Back→左栏全部，Down×2→影音→游戏，连续两次 OK 日志均为 `remote sidebar OK select cat=游戏 stay=sidebar rightFirst=月光·阿西西`，截图仍显示左栏提示且右侧只列游戏；Right→`remote sidebar RIGHT enter cat=游戏 -> first app=月光·阿西西`、截图顶部变 App 长按提示；Back→`sidebar focus=游戏`；Down→社交，OK→`select cat=社交 stay=sidebar rightFirst=微信输入法`（截图仍左栏提示、右侧微信输入法）；Right→`RIGHT enter cat=社交 -> first app=微信输入法`。手指点左侧“游戏”后截图静态触摸提示且右侧游戏列表，下一次遥控Right日志 `remote focus ON zone=sidebar → remote sidebar RIGHT enter cat=游戏 -> first app=月光·阿西西`。测试未改动固定列表，已恢复并确认 `desk_pins` 与测试前精确相等（12个）；最终自动投送 PID15305 VD260 `owner=tile tiles=12 focus=0/12`，`res=1 keep_awake=true ui_reverse=false`。

**取消固定数量上限（2026-12-22 已真机验证）**：`DeskPins.setPinned` 的加钉分支与 `DeskPins.toggle` 的加钉分支都删除 `if (cur.size() > 12) cur.remove(cur.size() - 1)`；加钉只把新项插到列表头并保存，不再淘汰尾部旧固定项，解钉/撤销/幂等去重逻辑不变。抽屉概览 `AppPanel` 的计数文案由 `N / 12` 改为 `N 个`（仍按实际测量在计数后动态排图标）；桌面 `DeskActivity` 管理栏由 `已固定 N / 12` 改为 `已固定 N 个`；运行时代码已无固定12上限或“/12”文案。真机用用户当时12个固定项（PID18320/VD261）验证：抽屉 Back 后默认首项，Right×3 到未固定“微信输入法”，`input keyevent --duration 1200` 长按 → `pin toggle source=remote_long app=微信输入法 nowPinned=true`、`Y700Desk tiles=13`，抽屉截图 OCR `已固定到首页 13 个`，SharedPreferences `desk_pins` 实际13项；再 Right 到“便签”长按 → `pin toggle ... app=便签 nowPinned=true`、`tiles=14`，OCR `已固定到首页 14 个`，实际14项为新增的便签、微信输入法加上测试前全部12项，脚本核对 `allOldStillPresent=True`，没有任何旧固定项被挤掉，也没有启动 App。测试为临时加钉，已恢复测试前备份（用户当时最新12项，含其刚固定的月光阿西西）；最终自动投送 PID19387 VD262 `owner=tile tiles=12 focus=0/12`，`desk_pins` 与备份精确相等，偏好 `res=1 keep_awake=true ui_reverse=false`。

**多任务遥控与长按 MENU（2026-12-22 已真机验证）**：`AppPanel` 遥控状态扩展为 `REMOTE_ZONE_APP/SIDEBAR/TASK/ALLCLOSE`。左侧列统一序 `SIDE_LIB应用库=0、SIDE_RUN运行中=1、SIDE_ALL全部=2、SIDE_CAT_BASE+0..5=影音/游戏/社交/办公/工具/系统`，`remoteMoveSidebar` 上下自由移动（0..8边界停），提示随焦点：运行中为“OK/→进入任务块”，其余栏目仍保持上次修正的“OK选定并停留、→进右侧”。底栏“多任务”仍 `onRecents→panel.open(1)`，现在初始化为 `zone=SIDEBAR, remoteSidebar=SIDE_RUN, remoteVisible=true`，先停左栏运行中；应用库/分类 OK只选定停留左栏，运行中 OK（或→）由 `remoteEnterTasks` 切到 tab1、请求真实任务并 `zone=TASK, remoteTaskPkg=null` 聚焦首任务；触屏点栏目/导航同步左栏锚点并保持触摸无环。`MainActivity.handleMenuKey` 在 `dispatchKeyEvent` 中先于所有 owner/浮层接管 MENU：DOWN缓冲不发、`MENU_LONG_MS=560` 定时；UP在阈值前为短按，仅当 `vdThirdPartyForeground||remoteOwner==APP` 时 `Bridge.send("key 82 0")` 透传前台App自己的菜单；按住满560ms `menuLongTask` 只执行一次 `openTasksFromMenu()`：清菜单/退出确认/桌面移除确认等遮挡，调 `panel.openTasksDirect()→openInternal(1,true)`，无论原 owner 是 tile/chrome/app 或抽屉已打开都直接 `zone=TASK default=first_task`，UP长按抬手被消费、不向App发送MENU；start/stopCasting清除计时。`DeskActivity.dispatchKeyEvent` 在 owner=app 守卫之前也先调 `m.handleMenuKey`，避免VD聚焦时漏掉。任务页遥控：`remoteTaskIndex`按最近任务顺序，默认首项；左右在两列内移动，上下按行移动，`remoteEnsureTaskVisible`自动滚入 y=126..790；最上行再Up→`zone=ALLCLOSE`聚焦右上“全部关闭”（记录返回任务）；在全部关闭按Down回原顶部任务或首任务。任务块短按OK `remoteActivateTask→perform(HIT_TASK_OPEN)`切回前台并关闭浮层；长按OK560ms `remoteLongPressTask`复用触屏任务卡长按既有高级确认 `dialogType=2`（“强制停止「App」？”，默认取消，说明会停止整个应用含平板同一应用；触屏原逻辑不变），不触发切前台。任务确认框遥控 `handleTaskDialogKey`：←/→取消/确认，OK按下加亮抬手执行，Back取消；默认安全焦点取消；确认type2发`vd_fs`，type3发`vd_close`全部；type3由焦点在全部关闭时短OK `remoteActivateAllClose`打开，默认取消。任务块或全部关闭焦点按Back→左栏运行中，不关浮层；左栏再Back才关闭回桌面。任务确认关闭后若列表仍非空焦点回首任务；若已空 `tasksEmptiedByPanel=true`、焦点回左栏运行中；`MainActivity.panelListener.onClose` 仅当VD App仍真实前台且本次未清空任务才回owner=app，否则清旧标记并`enterBaseRemote`回桌面。真机PID29491/VD263用真实任务验证：短MENU在哔哩哔哩HD前台日志 `MENU down buffered owner=app → MENU short press → app own menu`，`Y700Bridge >> key 82 0`，VD进程收到MENU down/up且`Y700Injector key 82 disp=263`，面板未打开；长按1200ms `MENU long press>=560ms → owner chrome(long MENU→tasks) → tasks open direct by long MENU zone=task default=first_task → MENU up consumed after long press`，无第二次key82注入。最终包PID3458/VD264在桌面短MENU `owner=tile vdApp=false` 不注入，长MENU `MENU long → tasks open direct → tasks refresh empty → focus back sidebar运行中`。底栏实测 `move dir=-1 -> recents → OK activate recents → tasks open zone=sidebar focus=运行中`，随后 `remote sidebar focus=应用库→运行中→全部`。左栏从运行中Up→应用库，OK日志 `select=应用库 stay=sidebar rightFirst=哔哩哔哩HD`，Right→`enter cat=应用库 -> first app=哔哩哔哩HD`；三任务时日志 `remote task move dir=3 index=1/3 task=微信输入法 → dir=1 index=2/3 task=哔哩哔哩HD → dir=0 index=0/3 task=便签 → remote task UP at top -> focus 全部关闭 → remote 全部关闭 DOWN -> task=便签`；短OK `remote task OK switch foreground=便签 → launch on vd com.zui.notes`；长OK `remote task long press -> force-stop confirm OPEN task=便签 default=cancel`，截图OCR“高级操作·强制停止/强制停止「便签」？/取消/强制停止”；Back `task dialog CANCEL by back`任务保留；Right+OK `focus=confirm type=2 → OK activate=confirm type=2 → Y700Injector vd_fs force-stop com.zui.notes → exec am force-stop`。全部关闭截图OCR“关闭全部2个任务？”；Back取消；重开Right+OK `type=3 confirm → tasks now empty after confirm -> focus sidebar运行中 → vd_close removed task pkg=tv.danmaku.bilibilihd / com.tencent.wetype`，截图OCR“0个任务”、左侧运行中提示和空列表；最终包单任务全部关闭后Back日志 `owner tile (drawer closed)`并回`focus tile=0/4`。测试前用户当前4个固定项与偏好已恢复（`desk_pins`值逐字符核对无差异），最终自动投送 PID7616 VD265 `owner=tile tiles=4 focus=0/4`，`res=1 keep_awake=true ui_reverse=false`；升级安装时旧测试会话的4个VD任务随干净断开清理，最终无第三方任务残留。

**第二屏全局房子键 HOME（2026-12-22 已真机验证）**：Android 框架会在 App 的 `dispatchKeyEvent` 之前截走系统 HOME（实测 `input -d0 KEYCODE_HOME` 直接使 zui launcher 成为 topResumedActivity，宿主日志收不到 HOME），因此做双层接管：① `MainActivity.handleHomeKey` 与 `DeskActivity.dispatchKeyEvent`（owner守卫之前）仍对真正送达的 `KEYCODE_HOME` 最高优先级消费，仅 DOWN 首按触发一次 `performHomeKey`，重复/UP只吞；② 投送期间宿主被系统 HOME 带走时 `MainActivity.onUserLeaveHint` 立即 `performHomeKey("system HOME")` 并用 `startActivity(self)` + 120ms 后 root `Bridge.send("am0 -n com.y700.probe/.MainActivity")` 把宿主明确拉回 display0（`am0`=守护 `am start --display 0`，不能用 `am -n`，后者会把宿主投到当前VD）。首屏 `casting=false` 时两层都完全不接管，系统 HOME 保持原语义。`performHomeKey` 与底栏主页按钮（`onHome`已改为调用它）共用同一路径：先记 `fromApp=vdThirdPartyForeground||owner==APP`，`softScreenOff`先唤醒，`chrome.closeExitConfirm()`关退出投屏模态，`DeskView.remoteHomeNormalize()`清整理`editMode`/管理按钮焦点/桌面移除确认/遥控按压态并回普通桌面（保留remoteTile），`panel.hideOverlay()`关应用抽屉/运行中及任务确认框，清 castExit 计时/底栏环/桌面环；`Bridge.send("am -n com.y700.probe/.DeskActivity")` 把VD桌面带回前台；若来自第三方App则 `owner=RETURNING`，onDeskReady或450ms fallback后`enterBaseRemote`回tile，否则立即`enterBaseRemote`（有固定图标回tile正常焦点，空桌面回底栏应用），不停止投送。真机最终包PID18367/VD268：普通桌面HOME日志 `system HOME/leave hint -> HOME reset wasEdit=false... -> am -n DeskActivity -> focus tile0/4 -> owner tile -> am0 MainActivity`，PID不变VD仍1，dumpsys focus display0 MainActivity；整理模式HOME `wasEdit=true wasManage=false... -> focus tile0/4 owner tile`退出整理；应用抽屉打开HOME `owner tile (drawer closed)`且截图OCR不再有应用库/遥控提示；运行中任务栏打开HOME同样`drawer closed/owner tile`；退出投屏确认框打开HOME后截图OCR仅剩桌面按钮，无“退出扩展投送/继续投屏”，PID不变VD仍1；哔哩哔哩HD在VD前台时HOME `fromApp=true -> owner returning -> am -n DeskActivity -> owner tile (desk ready) -> am0 MainActivity`，宿主和VD都回桌面。首屏未投送实测HOME后topResumedActivity为`com.zui.launcher/.drawer.NormalLauncher`、无任何Y700 HOME接管日志。测试前用户当前4个固定项/偏好已恢复（desk_pins逐字符diff=0），最终重新自动投送 PID21734 VD269 `owner=tile tiles=4 focus=0/4`，`res=1 keep_awake=true ui_reverse=false`。

**真实遥控器房子键测定与修正（2026-12-22）**：用户反馈实体遥控器按房子键无效；查现有系统日志中真实输入：`ViewRootImpl title=com.y700.probe/.DeskActivity enqueue key {KeyEvent action=ACTION_DOWN, keyCode=KEYCODE_MOVE_HOME, scanCode=102}`，长按还会 repeatCount0..9；`getevent -pl`确认设备 `/dev/input/event10 name="小米蓝牙语音遥控器 Keyboard"`，原始能力含 `KEY_HOME(102)`/`KEY_HOMEPAGE(172)`。结论：真实遥控器房子键不是 `KEYCODE_HOME(3)`，而是被 Generic.kl 映射为 `KEYCODE_MOVE_HOME(122)`；上一版只匹配3，所以无效。修复：① `MainActivity.handleHomeKey` 同时接受 `KEYCODE_HOME` 与 `KEYCODE_MOVE_HOME`，DeskActivity已在其dispatch最前调用；`performHomeKey`加350ms同源去重，防止实体键同时触发直通与守护广播时执行两次。② 第三方App前台时实体键只送焦点第三方，宿主/Desk收不到，故 `Injector` 新增只读原始输入旁路线程：root扫描`/dev/input/event*`，按sysfs name含“遥控”或“remote”attach，24字节`struct input_event`解析EV_KEY value=1且code=102或172，250ms去重，发`Intent("com.y700.probe.REMOTE_HOME").setPackage("com.y700.probe")`；不grab、不拦截、不改正常按键分发。`MainActivity`动态注册导出的`remoteHomeReceiver`，仅casting=true时`performHomeKey("remote HID house key")`；首屏广播只记日志不动作。部署 `tools/deploy.sh` 重启root守护为PID27703，日志确认 `remote HID home monitor scanning → attach /dev/input/event10 name=小米蓝牙语音遥控器 Keyboard`。真机验证（新APP PID27974/VD271）：直接注入`KEYCODE_MOVE_HOME`日志 `HOME key click -> home mode owner=tile → HOME reset ... → am -n DeskActivity → focus tile=0/4 owner=tile`；用root `sendevent /dev/input/event10 1 172 1 ... 1 172 0`模拟真实硬件原始KEY_HOMEPAGE down/up，守护日志 `remote HID house raw code=172 node=/dev/input/event10 ... -> broadcast REMOTE_HOME`，App日志 `raw remote HID house key broadcast while casting=true → HOME reset ... → home mode executed source=remote HID house key fromApp=false owner=tile`，PID不变VD仍1；再通过抽屉启动哔哩哔哩HD（`owner app`）后发同一原始172事件：守护广播 → App `HOME reset → am -n DeskActivity → owner returning (remote HID house key from app -> desk) → pip home suppress/restore → focus tile=0/4 → owner tile (desk ready)`，第三方前台也被收回桌面，PID不变。测试后已恢复用户4个固定项/偏好（desk_pins逐字符diff=0），最终自动投送 APP PID30484 VD272 `owner=tile tiles=4 focus=0/4`，root守护PID27703；`res=1 keep_awake=true ui_reverse=false`。

**桌面提示精简、Dock返回桌面双击确认、移除直接触控（2026-12-22 已真机验证）**：① `DeskActivity.drawHome`普通桌面不再绘制“长按图标只打开确认，不会直接把应用移出首页”提示胶囊（整句及底胶囊移除）；仅`editMode`整理模式保留“点图标右上角 − 可移除快捷方式 · 移除前仍会确认”。最终普通桌面截图OCR无“长按图标/只打开确认/不会直接”等字样，只有图标/已固定数量/管理栏/底栏。② `CastChrome`彻底移除恒亮无操作的“直接触控”：删除`rBtnDirect/directLabel/drawModeButton`及hit/fire的4号分支；右侧仅剩翻转界面90+立即息屏82+断开88，gap8靠右位于x1296..1572；`drawMetrics`面板从424..1176向右扩到424..1276、内边距x1=1260，距翻转按钮20px，利用腾出的空间。最终截图OCR底栏无“直接触控/触控板”，仍识别输出、帧率、旁路充电、翻转界面、立即息屏等，无重叠。③ `MainActivity.handleDesktopBackExit(source,revealRing)`统一桌面返回二次退出：第一次置`castExitBackArmedUntil=now+2000ms`并Toast“再次按返回键可退出投屏”，窗口内第二次才`openCastExitConfirm`；原物理Back在`handleChromeRemoteKey`改调此helper。Dock左下返回按钮`CastChrome.fire(0)→MainActivity.onBack`现在按实际前台判断：`!vdThirdPartyForeground && remoteOwner!=OWNER_APP`为桌面模式，不再向VD空发key4，而是同一helper；第三方App仍前台则清arm并`Bridge.send("key 4")`保持返回给App。为保证连点：`onChromeFingerDown(h)`仅`h!=0`清arm，触摸Dock返回h=0保留第一次窗口；`handleChromeRemoteKey`非Back DOWN仅在`!(OK && remoteFocusHandler()==0)`时清arm，让遥控焦点在返回按钮连续OK也能命中。真机PID8005/VD273：触摸返回首次日志`finger down handler=0 → owner chrome → dock Back button in desktop mode -> arm/confirm exit → back armed source=dock back button ...within 2000ms`，无key4注入，截图OCR Toast“再次按返回键可退出投屏”；等2.5秒再点仍只`back armed`；随后320ms内再点`desktop back second press within 2s → cast exit confirm OPEN default=continue previous_focus=back`，截图OCR识别“退出扩展投送？/继续投屏/退出投屏”；触摸“继续投屏”→`CANCEL by touch → continue casting owner=chrome` PID不变；取消后遥控焦点回back，按OK两次日志`OK down/activate -> back`两次，第一次`back armed`第二次`desktop back second press → OPEN`；Back取消`CANCEL by remote`继续投屏。通过新Dock“应用”启动哔哩哔哩HD后，触摸返回日志`dock Back forwarded to foreground VD app → Y700Bridge >> key 4 → Y700Injector key 4 disp=273`，没有arm/确认框。测试前用户当前4个固定项/偏好恢复（desk_pins逐字符diff=0），最终自动投送 APP PID10658 VD274 `owner=tile tiles=4 focus=0/4`，`res=1 keep_awake=true ui_reverse=false`。

**被投送App统一输入路由第一阶段（2026-12-22 已真机验证）**：新增 `AppInputRouter.java`，只做模式判定、优先级、active route 与按键路由出口，不含指针/语义引擎，也尚无配置UI。优先级：① 用户显式配置 `SharedPreferences("y700").getString("input_mode_"+pkg)`，支持 `tv_native/native/tv/passthrough`→`MODE_TV_NATIVE`、`pointer/mouse/cursor`→`MODE_POINTER`、`semantic/accessibility/a11y`→`MODE_SEMANTIC`；`auto/default`/空白视为未配置，非法值记日志后忽略。② 未配置时只查一次 `PackageManager.queryIntentActivities(ACTION_MAIN + CATEGORY_LEANBACK_LAUNCHER, MATCH_ALL)`，包内任意Leanback入口→`TV_NATIVE`，否则→`UNCONFIGURED`（不自动猜指针/语义）。`Route`保存pkg/cls/label/source/mode/reason/configuredValue并输出 `handler`：TV_NATIVE=`native_passthrough`，UNCONFIGURED=`legacy_native_fallback`（仅旧透传兼容兜底，不算已适配），POINTER/SEMANTIC=`*_engine_pending`。所有第三方启动/切回入口收口：`MainActivity.onDeskTileLaunched`（桌面遥控/触摸）与`panelListener.onLaunch`（抽屉/任务切换）都调`AppInputRouter.enterApp`；返回桌面`onDeskReady`、start/stopCasting调`clear`，日志标签`Y700Route`含ENTER/LEAVE/routeKey。`forwardKeyToVd`先取active route：TV_NATIVE/UNCONFIGURED按原逻辑`Bridge.send("key ...")`；用户若显式配置POINTER/SEMANTIC，目前只记录`pending engine ... consumed without native fallback`并消费，不假称已支持。真机新包PID32507/VD277：桌面启动网易爆米花 `ENTER app=网易爆米花 pkg=com.netease.filmlytv mode=UNCONFIGURED reason=no_leanback_entry_wait_user_config handler=legacy_native_fallback`，按键日志`routeKey ... mode=UNCONFIGURED handler=legacy_native_fallback keycode=22 → Y700Bridge >> key22 → forward ... route=UNCONFIGURED`；HOME返回日志`LEAVE ... reason=desk_ready`。启动视界MPV TV `ENTER app=视界 MPV TV pkg=com.visionmpv.tv mode=TV_NATIVE reason=default_leanback_entry handler=native_passthrough`，Right日志`routeKey ... mode=TV_NATIVE handler=native_passthrough keycode=22 → Bridge >> key22 → Injector key22 disp277`。临时在备份偏好加`input_mode_com.netease.filmlytv=pointer`重启验证用户优先：`ENTER app=网易爆米花 mode=POINTER reason=user_config configured=pointer handler=pointer_engine_pending`，Right仅`routeKey pending engine mode=POINTER ... consumed without native fallback`，无Bridge/Injector key注入；HOME回桌面正常。测试后恢复原偏好（2个固定项，移除临时override；最终用户`res=2`），最终自动投送 APP PID5570 VD279 `owner=tile tiles=2 focus=0/2`，`keep_awake=true ui_reverse=false`。未做：配置入口UI、指针/语义引擎、实体遥控独占接管；物理键在第三方App前台仍直接送焦点App，原生透传无需抓取，将来非原生翻译必须先补root独占采集。

**万能指针 v0 试用版（2026-12-22 已真机验证注入链）**：仅显式 `input_mode_<pkg>=pointer` 的路由启用，当前真机特意保留 `input_mode_com.netease.filmlytv=pointer` 供用户试用网易爆米花；其他应用/Leanback原生/未配置仍走原路由。① root输入接管：本机 ART 的 `android.system.Os` 运行时只有2参 `ioctlInt(fd,req)` 且不公开三参 `EVIOCGRAB` 反射，改走 `InputManagerGlobal.disableInputDevice(int)`/`enableInputDevice(int)`（`Injector.resolveInputDeviceMethods`）。`AppInputRouter.enterApp/clear` 发 FIFO `input_mode pointer|native`；守护`setRemoteGrab`在pointer时按名称“遥控/remote”禁用所有遥控InputDevice并记录id，已有原始evdev监视fd仍持续读取（`sendevent`与后续真机实测均证实），`REMOTE_KEY`广播Linux code/value；HOME/HOMEPAGE仍同时发`REMOTE_HOME`。原生模式/FIFO关闭时先停回传再enable恢复系统直接分发。② `PointerController.java`：方向键 raw103/108/105/106，基准步长`max(24,W/72)`（4K为53.33px），按下立即走一步、按住300ms后每55ms重复并按`1+0.15*n`最高2.5倍加速；OK raw28短按(<450ms)`mc x y`系统鼠标左键点击；按住450ms进入“拖动锁”发合成触摸`mt 0` DOWN，方向键同时更新指针并持续发`mt 2` MOVE拖动内容，再按一次OK发`mt 1` UP放下（按下抬手结束长按判定但拖动继续；拖动中再按OK仅放下不误点击）。Back raw158拖动中先取消拖动否则`key 4`；短MENU raw139发`key 82`给App，长按560ms走原全局运行中并通过`suspendForOverlay`释放遥控独占、关闭任务回到指针App时`resumeAfterOverlay`重新接管；音量raw115/114/113重注入Android24/25/164；HOME退出时`leaveAppRoute`停拖动清光标释放遥控。③ `Mirror.java`可见光标：实测系统`mm`注入成功但`MousePointerControllers`为空、原生光标不在截图，故Mirror在预览与电视两路EGL `render()`中同帧绘制自定义GL箭头（黑描边+白内芯，按输出分辨率缩放，`setPointer/clearPointer` + `gh.post(drawFrameInternal(false))`）；`PointerController.sendHover`同时更新Mirror光标并继续发`mm`保留hover语义，退出/浮层时隐藏。④ 真机部署：`tools/deploy.sh`重启root守护PID15414；最终APP PID17985 VD284。用`sendevent /dev/input/event10`向守护原始监视fd注入等价标准按键实测：禁用deviceId=9后Right→`pointer move code=106 factor=1.00 -> 1973,1080`且只走REMOTE_KEY，无原生方向键转发；Hold Right720ms产生`hold-repeat-1..8`，步长因子1.15→2.20、坐标2027→2741；短OK→`POINTER CLICK at 1973,1080`，守护`mouse click 1973.3,1080.0 disp=284 r=true/true`；长OK650ms→`POINTER DRAG START at 1973,1080 (long OK)`，Hold Down520ms产生6次MOVE到`1973,1520 dragging=true`，再按OK→`POINTER DRAG END ... reason=OK drop`，守护`mt act=0 ... r=true`、`mt act=1 ... x0=1973.3 y0=1520.0 disp=284 r=true`、`tstat moves=6`，无GL/AndroidRuntime异常。预览截图中心VD(1920,1080)→host(1520,855)实测像素：黑描边RGB(5,5,6)、白内芯RGB(247,250,250)，确认光标在预览可见；电视走同一`render()`路径绘制，本轮未单独抓电视截图。HOME raw102→`POINTER OFF reason=desk_ready`、`input_mode native`、守护`suppress released deviceId=9 reason=mode_native`，随后向event10注入Right使桌面`move dir=1 focus tile=1/2`，证实释放后实体键恢复原生直送；再Left回`focus tile=0/2`留在桌面。测试后`desk_pins`逐字符diff0（2项）、`res=2 keep_awake=true ui_reverse=false`均保持，唯一有意保留的状态是网易爆米花pointer配置；原始无override备份在`tmp/prefs_pointer_utf8.xml`（不入库）。限制：当前是试用版，自绘箭头为导航空心三角而非系统级鼠标；只处理方向/OK/Back/MENU/音量，电源键未重注入；指针不记忆每App坐标，每次激活居中；拖动为精确位移无甩动惯性；系统鼠标点击对只认触摸的App仍可能无效，必要时后续将点击也改为触摸合成；配置UI与语义引擎仍未做。

**万能指针：语音键滚动模式（2026-12-22 已真机实测）**：真实遥控器语音键实测原始事件为`KEY_F5`（scan `0x7003e`、Linux code63），仅pointer路由且`PointerController.handleRawKey`接管的实体按键中生效。`PointerController`新增`scrollMode`状态：语音键F5按下沿（带`voiceDown`去抖，抬手复位）切换进入/退出；`enterScrollMode`取消OK长按/方向重复、保存当前指针坐标，`Mirror.setPointerStyle(1)`把可见箭头内芯由白色改成青玉色并Toast“滚动模式：按住上下键平滑滚动 · 返回/语音键退出”；`exitScrollMode`停止滚动并将箭头恢复白色、Toast“已退出滚动模式”。滚动模式下：raw Up103/Down108按住驱动连续滚轮流，raw Left105/Right106与OK28在本模式消费但不动作（避免误点击/不进入旧拖动锁）；raw Back158只退出滚动模式，不向App发送key4，再按一次才正常Back；再次语音F5也退出；HOME仍走全局回桌面并`POINTER OFF`、释放遥控。滑动不再是离散拖MOVE，而是向现有`Injector.mouseScroll`的`ms x y v h`注入约60Hz小数`AXIS_VSCROLL`事件：tick16ms、起始0.022、每tick加速度0.0032、上限0.095；按住逐渐加速，松开后按0.88/tick衰减的短暂惯性，低于0.004停止；Up送正v、Down送负v。`Bridge.sendQuiet`用于高频滚轮不发逐条Log；守护`mouseScroll`成功日志改每秒汇总（首条`events=1/s`、稳态59/s），失败仍逐条记录。旧长OK拖动锁仍保留为普通指针模式下的备用触摸拖动，语音滚动模式中禁用。真机最终部署守护PID25252、App PID25479 VD285：用event10 `sendevent` raw F5进入→`SCROLL MODE ON source=voice_key_F5 at=1920,1080`；截图取样普通白芯`jade_pixels=0 dark_outline=92`，进入滚动后`jade_pixels=139 (74,222,168) dark_outline=92`，F5退出后`jade_pixels=0`恢复白芯。按住Down1.2s→`scroll hold start dir=DOWN`、`scroll tick first v=-0.0252 ... interval=16ms`、`scroll release -> inertia dir=DOWN v=0.0950`、`scroll stop reason=inertia_end events=97 sum=6.803`；守护`mouse scroll v=-0.0252 ... r=true events=1/s`、`v=-0.095 ... events=59/s`；预览OCR电影列表由顶部“复联3/复联2/DRISHYAM/复联4…”实际滚到“焦土之城/谍影重重2/误杀瞒天记3/谍影重重/禁闭岛…”。按住Up0.6s→`dir=UP first v=+0.0252 release v=0.0950 stop events=62 sum=3.478`，反向滚动正常。再次F5→`SCROLL MODE OFF source=voice_key_F5`；重新进入后Back→`SCROLL MODE OFF source=Back`，随后Right仍能`pointer move ->1973,1080 dragging=false`证明只在滚动模式内拦截Back且退出后指针仍正常；全程无`key 4`注入。进入滚动后HOME→`scroll stop reason=pointer_off events=0`、`POINTER OFF reason=desk_ready`、`input_mode native`、守护`remote suppress released deviceId=9`；最终留在桌面`owner=tile focus=0/2`，用户网易爆米花pointer配置保留，`desk_pins diff=0`（2项）、`res=2 keep_awake=true ui_reverse=false`。说明：滚动流基于原生鼠标滚轮，像网页/列表等响应AXIS_VSCROLL的控件效果平滑；对不响应滚轮的纯触摸界面滚动不会生效（可退回旧长OK触摸拖动或后续加触摸惯性兜底）；滚轮速度/惯性系数需按实际手感再调。

**指针外观/平滑跟随/四向滚动补全（2026-12-22 已真机验证）**：① `Mirror.java`光标重画为YoloMouse风格大号经典鼠标箭头（7顶点轮廓三角剖分）：普通模式亮粉红填充RGB(255,25,143)+粗黑描边+浅粉高光；滚动模式高亮青绿填充RGB(102,246,189)+同轮廓，既好看又保留模式提示。轮廓顶点`POINTER_OUTLINE/POINTER_FILL/POINTER_GLOSS`，`curBuf`扩到64 floats，`scale=max(0.95,w/1600)`；预览截图VD中心(1920,1080)实测粉填充505px、外轮廓约41×66主机像素；移动后VD(1973,1621)对应host(1562,1284)，暗描边bbox(1562,1285)-(1606,1349)、粉填充553px、采样(255,25,143)，比旧白色小三角明显更大更鲜艳。②普通模式四向移动不再直接跳坐标：`PointerController`维护目标`targetX/Y`与显示`x/y`，方向键/长按repeat只改目标；`pointerAnimTick`每16ms按`POINTER_FOLLOW=0.48`插值，`emitPointer`用`Bridge.sendQuiet("mm ...")`+Mirror.setPointer逐帧刷新；点击、开始拖动、进入滚动前`settlePointer`立即落到目标避免位置偏差；拖动期间插值帧同时发`mt MOVE`；长按MENU挂起时复位目标。真机PID15354/VD287实测单次Right：`pointer target ->1973,1080`、`anim frame=1 ->1945.6`、`frame=2 ->1958.9`、`settle 1973,1080 reason=follow_done frames=8 ms=136`；按住Down600ms目标依次1133/1195/1264/1341/1427/1520/1621，最后`settle 1973,1621 frames=26 ms=438`，逐帧平滑无瞬移。③滚动模式补全左右：`isScrollDirection`允许103/108/105/106；`scrollTick`同时计算v/h并发送`ms x y v h`。真机校准轴方向：网易爆米花“最近观看”横向卡列在VD(1480,592)实测，Right(raw106)发h正值`first h=+0.0252 → max h=+0.095`，`events=70 sum=4.238`，预览与before差异均值约61确认卡列实际横向滚动到后续条目；随后Left(raw105)发h负值`first h=-0.0252`，`events=70 sum=4.238`，截图与before差异只剩指针区域（白粉/青绿样式不同），内容完全回原位。最终映射：Up v+、Down v-、Right h+、Left h-；四向共用同一加速/惯性参数，滚动模式中OK仍不动作、Back/语音退出、HOME释放遥控。最终仅App更新（守护仍PID25252），APP PID17731 VD288，`owner=tile focus=0/2`，`desk_pins diff=0`2项，`res=2 keep_awake=true ui_reverse=false`，网易爆米花pointer配置保留；APK哈希3C8BBDC8E1B607CB。限制：横向滚动同样依赖App处理AXIS_HSCROLL，不处理滚轮的纯触摸横向控件不会移动；光标形状为GL几何箭头无阴影动画。

**横向滚动改为电影行触摸拖动，避免Tab/ViewPager一起动（2026-12-22 已真机验证）**：根因：h轴滚轮`AXIS_HSCROLL`发到窗口后，网易爆米花外层`ViewPager`（命中后页面/Tab切换或横移）与内部横向电影`RecyclerView(id/rv_list)`同时消费；`uiautomator dump --display 288`可见外层ViewPager+内部rv_list（最近观看行和下方电影行）。纯触摸拖拽按坐标命中内部RecyclerView后会由它消费，不再切外层Tab。对照实测：`input -d 289 swipe 2200 850 800 850 650`拖最近观看行，仅host y350..798卡片行变化，标题/Tab及下方行像素不变（首轮band差异仅右侧滚动条x3030..3040）；`input swipe 2200 1700 800 1700 650`拖下方电影行，header(0..3000,0..350) meanDiff=0、recent_row meanDiff=0、movie_row meanDiff≈45.67且仅该行bbox变化。实现：`PointerController`左右键不再发h轴`ms`，新增独立`hzTick`合成触摸：raw Right106时手指在指针y、x=W*0.72（4K=2764.8）按下向左滑至W*0.12（460.8），raw Left105时x=W*0.28（1075.2）向右滑至W*0.88（3379.2），即手指向哪滑内容向哪走；16ms一帧，速度650px/s起、加速度2800px/s²、上限3650px/s，MOVE用`Bridge.sendQuiet("mt ...")`。按住到边界时UP后隔16ms在同一指针y的新锚点重新DOWN，携带当前速度继续下一段；松键立即UP把最后速度交给RecyclerView原生fling惯性；极短按键至少补足32px移动避免误点击卡片。切换方向/退出滚动/挂起/失活均abort并UP，竖向仍用原AXIS_VSCROLL滚轮。真机APP PID543 VD289（守护25252）：指针移到VD(1920,896)位于最近观看行，按住Right1.0s→`hscroll touch DOWN dir=RIGHT anchor=2765,896 speed=650`、`hscroll release -> native fling dir=RIGHT speed=3428 moves=62 dist=2045 cycles=0`；守护`mt act=0 ... x0=2764.8 y0=896 disp=289 r=true`、`mt act=1 ... x0=720.1 y0=896 ... r=true`。截图对比：header(0..3000,0..350) meanDiff=0 bbox=None，recent_row meanDiff≈80且bbox覆盖卡片行，下方movie_row meanDiff=0，确认只动电影栏不动Tab/标题。按住Left1.0s→`DOWN dir=LEFT anchor=1075,896 speed=650`、`release speed=3428 moves=62 dist=2045`，守护UP x0=3119.9 r=true；Left后header仍meanDiff=0，recent_row与Right后差异≈79.94、与初始截图只剩指针区域（mean≈0.084，bbox仅指针），OCR恢复“凡人修仙传/疾风劲草”等原始条目，反向有效且无Tab变化。长按Right1.6s→`swipe segment dir=RIGHT cycle=1 speed=3650 moves=67 dist=2304`、`DOWN ... speed=3650 restart=1`、`release native fling speed=3650 moves=96 dist=3998 cycles=1`，header仍全0、recent_row变化≈72.7，确认跨边界连续分段无崩溃（pid543仍活）。竖向回归Down0.55s→`scroll hold start dir=DOWN`、`scroll tick first v=-0.0252`、`release inertia v=0.0950`、`stop events=59 sum=3.193`，守护当前`mouse scroll v=-0.0252 h=0.0 r=true`，上下滚轮未受影响。下方电影行由纯触摸对照验证只动本行；实际新触摸引擎在最近观看行实测通过，使用相同mt通道和指针所在y。最终HOME→`POINTER OFF reason=desk_ready`、`input_mode native`、守护`remote suppress released deviceId=9`；APP PID543 VD289，桌面`owner=tile focus=0/2`，固定项2项diff0，`res=2 keep_awake=true ui_reverse=false`，网易爆米花pointer配置保留；APK哈希8F7DCCB965F40382。限制：横向只对指针所在、响应横向触摸的滚动容器有效；如果指针停在Tab栏，触摸拖动仍当然会切换Tab；不同App横向惯性由各自RecyclerView决定。

**指针再放大25% + 5秒空闲自动隐藏（2026-12-22 已真机实测）**：①`Mirror.drawPointer`缩放由`max(0.95,w/1600)`改为`max(1.2,w/1280)`，预览1600宽时1.0→1.25（线性+25%，面积+56.25%），同样粉红/高亮青绿配色与轮廓比例。截图VD中心实测放大前粉红填充505px、bbox29×48；放大后916px、bbox39×62、采样仍RGB(255,25,143)。隐藏后截取同区域粉红像素=0。滚动模式放大后青绿填充858px、bbox与粉红同为约37×62、采样RGB(64,242,173)、粉红=0。②`Mirror.setPointerVisible(boolean)`只切换GL光标绘制（保留位置/样式，post重绘不注入App）。`PointerController`新增`POINTER_HIDE_MS=5000`、`pointerShown/lastPointerActivity/pointerHiddenAt`与`pointerHideTask`；`pointerActivity(reason)`在激活/恢复、实体键DOWN(非HOME)、方向目标移动、每个16ms跟随动画帧、点击、进入/结束拖动、进入/退出滚动、竖向滚轮每tick(含惯性)、横向触摸DOWN/MOVE/release时刷新最后活动并重排5秒Handler；隐藏后首次操作立即在原位按当前模式样式重新显示并重置计时。启动后450/1100ms的补发hover改为不延长计时；退出/挂起取消hide任务并清指针。隐藏仅不画光标，指针模式/遥控接管仍有效；隐藏状态下新操作先恢复光标再执行动作。真机APP PID20882 VD290：`pointer SHOW reason=activate at=1920,1080`，静置后`pointer HIDE idle_ms=5001 timeout_ms=5000 at=1920,1080`，截图可见粉红916→隐藏0；隐藏15秒后raw Right→`pointer SHOW reason=raw_key_106 after_hidden_ms=15232 at=1920,1080`、`pointer target ->1973,1080`、`anim frames=8 ms=133`，截图新位置粉红864、采样(255,25,143)，证明立即恢复并继续平滑移动/重置计时；再静置后`pointer HIDE idle_ms=5001 timeout_ms=5000 at=1973,1080`。隐藏18.7秒后语音键→`pointer SHOW reason=raw_key_63 after_hidden_ms=18712 at=1973,1080`、`SCROLL MODE ON source=voice_key_F5`，截图恢复为放大青绿滚动样式858px。最终HOME→`POINTER OFF reason=desk_ready`、`input_mode native`、守护`remote suppress released deviceId=9`；APP PID20882 VD290，桌面`owner=tile focus=0/2`，固定项2项diff0，`res=2 keep_awake=true ui_reverse=false`，网易爆米花pointer配置保留；APK哈希A95290913A0AA019。说明：隐藏按最后一次指针/滚轮/拖动操作计，横向离开手指后的原生fling不再发合成事件，因此空闲5秒从release算起；本机实测空闲日志5001ms。

**首页彻底退出二次确认（已真机验证）**：仅首屏 `HOST_HOME` 的 Back 打开居中模态确认框，默认焦点为“是，彻底关闭”；← 选“否，继续留存”、→ 回“是”，OK/Enter/手柄A触发，方向其他键/其他按键不穿透。选“否”、再按 Back、或触摸“否”均只关闭确认框，宿主 PID 保留；触摸“是”或默认焦点按 OK 则调用 `MainActivity.exitAppCompletely()`：`Bridge.send("exit_cleanup")` → root 守护 `exitCleanup()` 先同步 `vdCleanNow(activeVdId)` 移除当前虚拟屏全部任务，再 `releaseVd()` 释放虚拟屏；宿主 `finishAndRemoveTask()` 并在450ms后 `Process.killProcess(myPid)`。模态框消费全部触摸、点击框外不穿透；`onBackPressed()` 在非投送首页也兜底调用 `handleHomeBack()`。实测残留 VD232 上任务682（com.visionmpv.tv/.MainActivity）与681（DeskActivity）在确认“是”后被守护依次 removed=2、vd released，宿主 PID 消失且无残留任务；触摸“否”日志 `CANCEL reason=touch_no` 后 PID 不变。仅移除 VD 任务，不 force-stop 平板主屏上的同包应用。确认框两个按钮文案各自使用 `Paint.Align.CENTER` 的 TextPaint 在按钮中心绘制（“是”曾误用默认左对齐新画笔导致偏右，已修复；截图实测文字中心相对按钮中心水平 -0.9px、垂直 -0.2px）。

**调试广播**（`MainActivity.dbgReceiver`，adb 可远程切换）：
```
adb shell "am broadcast -a com.y700.probe.DEBUG --ei mode 0"      # 0 基线 / 1 0.9s 心跳 / 2 60fps 心跳 / 3 显示系统栏 / 4 窗口不透明
adb shell "am broadcast -a com.y700.probe.DEBUG --ei tprof 2"    # 触控注入画像 0~3
adb shell "am broadcast -a com.y700.probe.DEBUG --ei coalesce 0" # 1 开/0 关 MOVE 合并
```

## 3. 仓库文件职责

> 项目根（下称「项目根」）：`D:\WORK\Y700\module\y700-extend-cast\`，与 GitHub 仓库一一对应。

```
y700-extend-cast/
├─ README-交接.md              ← 本文件（当前状态以此为准）
├─ AGENTS.md                   ← 给编码 Agent 的速查手册
├─ docs/
│  ├─ 设计文档-v0.3.md          ← 12-16 主方案设计稿（部分已被实现取代，见文首注）
│  ├─ 设计文档-v0.2.md          ← 更早的「改分辨率」方案存档
│  ├─ S0-验证结果.md            ← 12-16 链路可行性实测记录
│  └─ screenshots/             ← 早期调试截图（非最终 UI）
├─ ui/
│  ├─ mockup-v0.3.html         ← 早期三屏 UI 原型
│  └─ mockup.html              ← 更早原型
├─ probe/                      ← 唯一源码工程（无 Gradle，手写构建）
│  ├─ AndroidManifest.xml      ← 主 Activity + DeskActivity + PadTestActivity + VdReceiver
│  ├─ build.bat                ← aapt2 + javac + d8 + zipalign + apksigner → probe/out/probe.apk
│  └─ src/com/y700/probe/      ← 18 个 Java（~5200 行）
│     ├─ MainActivity.java     ← 主页 + 投送界面容器：预览 SurfaceView、TvPresentation、触摸/触控板、心跳、DEBUG 广播、auto 自动投送
│     ├─ HomeView.java         ← 自绘主界面（1080×675 设计坐标）：主屏卡片、外接卡片、分辨率 3 选、输入方式、屏幕常亮、开始按钮
│     ├─ Mirror.java           ← EGL/GLES 渲染：同帧输出电视 + 预览；经 VdBridge 请求创建受信任 VD
│     ├─ VdBridge.java         ← App 侧 `y700vd` Binder 客户端（await / createVd / release）
│     ├─ VdProvider.java       ← 早期 ContentProvider 交接通道，已弃用（Manifest 未注册）
│     ├─ VdReceiver.java       ← 接收 `com.y700.probe.HANDOVER` 广播里的 Binder
│     ├─ VdGuard.java          ← VD 上 Activity 落到 display 0 时自动结束
│     ├─ Injector.java         ← root 守护进程：FIFO、注入、input 画像、旧 IME 备份清理、整机负载采样 perf.txt、y700vd Binder 服务、am、vd_clean、诊断命令
│     ├─ Perf.java             ← 读取守护写入的 files/perf.txt（GPU/CPU 负载）
│     ├─ Bridge.java           ← App 侧 FIFO 客户端（单例、自动重连、发送队列）
│     ├─ CastChrome.java       ← v0.5 底部一体控制台 · 单行大按钮版（左：返回/主页/多任务/应用四个大按钮；中：输出/帧率/渲染/GPU/CPU 全部状态横向排开；右：直接触控/触控板/断开三个大按钮；无标题/提示/主屏文案），只在视频下方绘制与接收触摸
│     ├─ KbdView.java          ← 旧自绘键盘（ASCII，发 txt/key），已不挂载，仅留作回退参考
│     ├─ AppPanel.java         ← v0.6 应用与任务中心（分类应用库 + 可见图钉固定/撤销；真实 VD 运行中任务、切回前台、关闭/全部关闭/强制停止二次确认）
│     ├─ Recents.java          ← 历史启动记录，最多 8 个（`SharedPreferences("y700")` key `recents`，v0.6 界面不再展示为“最近任务”）
│     ├─ DeskActivity.java     ← v0.6 VD 16:9 桌面（新时钟/磁贴、整理首页、长按二次确认移除+撤销、VdGuard）
│     ├─ DeskPins.java         ← 首页固定应用列表（`SharedPreferences("y700")` key `desk_pins`）
│     ├─ CursorView.java       ← 触控板模式的指针浮层
│     ├─ PadTestActivity.java  ← VD 上验证触控/按键/文字的测试页
│     └─ U.java                ← 自绘 UI 工具与 v0.4 起沿用的石墨墨绿调色板（颜色/图标/负载颜色语义/圆角/文字）
├─ module/y700ext/             ← 推送到设备 /data/adb/modules/y700ext/
│  ├─ module.prop
│  ├─ service.sh               ← 开机：等待启动完成、常亮、清理残留 wm size/density、放行 appops、起守护；守护循环保活 + DP-1 插入时拉起 App(auto)
│  └─ app/Y700Probe.apk        ← 预编译 APK（12-19 构建，sha256 1d63ae99…，与当前源码一致）
├─ tools/
│  ├─ deploy.sh                ← 构建后部署：安装 APK + 同步模块 3 文件 + 重启守护（依赖 D:\dev\tools 的 adb 与设备在线）
│  ├─ deploy_daemon.sh         ← 设备端脚本：覆盖模块文件、杀旧守护、启动新守护
│  ├─ eyes.py                  ← 平板/电视/VD 截图（Python + Pillow）
│  └─ watch_*/tap_test/ghost_check/pull.cmd  ← 调试用的小脚本
├─ .tools/debug.keystore       ← 打包签名密钥（保留同一签名才能覆盖安装）
├─ memory/                     ← 工作记录（12-16、12-17；12-18 之后未单独记，细节见本文件与源码注释）
├─ vd_principle_diagram.png / draw_*.py / 投屏原理图.html  ← 原理图与绘制脚本
└─ .gitignore / .gitattributes
```

**未纳入 Git（本地忽略）**：根目录 `tmp_*.png`、`tmp_r_*.raw`、`c0.png`、`cur.png`、`g1–g5.png`、`home.png`、误建的 `%SystemDrive%/`、`.acl-reports/`、`tmp/`、`probe/out/`、`.tools/apkpath.txt`。JDK/SDK 在 `D:\dev\tools`，不进仓库。

**关于两份 APK**：`module/y700ext/app/Y700Probe.apk` 是随模块安装的 APK 副本（12-19 用 build-tools 36 构建，sha256 `1d63ae99…`）；2026-12-21 用现有 build-tools 35.0.0 重编得到 `probe/out/probe.apk`（sha256 `61dc96a2…`，仅 d8 版本差异导致 dex 哈希不同，源码未变）。仓库保留 12-19 那份；`tools/deploy.sh` 部署时会把新构建的覆盖同步过去。

## 4. 开发环境（工具链统一在 `D:\dev\tools`）

JDK、Android SDK、adb 已集中放在 `D:\dev\tools`，各项目 / 各 AI 共用；`probe/build.bat`、`tools/deploy.sh`、`tools/eyes.py` 等脚本直接引用该路径，**不要**再往项目里放 `.tools/jdk17`、`.tools/sdk`。

| 组件 | 位置 | 说明 |
|---|---|---|
| JDK 17 | `D:\dev\tools\jdk17` | OpenJDK 17.0.21.1+2 |
| Android SDK | `D:\dev\tools\android-sdk` | `platforms\android-35`、`build-tools\35.0.0`（aapt2 / d8 / zipalign / apksigner）、`cmdline-tools\latest`、`licenses` |
| adb | `D:\dev\tools\android-sdk\platform-tools\adb.exe` | 已在 PATH 内，可直接 `adb` |

- 用户级环境变量已配置：`JAVA_HOME=D:\dev\tools\jdk17`、`ANDROID_HOME=D:\dev\tools\android-sdk`、`ANDROID_SDK_ROOT=D:\dev\tools\android-sdk`；PATH 追加了 `jdk17\bin`、`platform-tools`、`build-tools\35.0.0`、`cmdline-tools\latest\bin`，**新开终端**即生效。
- 新电脑 / 重装系统：按上表装一份 JDK17 + Android SDK 到 `D:\dev\tools`，补同样的用户环境变量即可。
- **确认密钥**：项目内 `.tools\debug.keystore` 已随仓库附带；`build.bat` 在该文件不存在时会**重新生成**新密钥，那样旧 App 必须卸载重装才能覆盖安装。
- **Python 3 + Pillow**（可选，仅 `tools/eyes.py` 截屏用）。
- **Git Bash**（所有 adb 命令前加 `export MSYS_NO_PATHCONV=1` 防路径被改写）。
- **Git**：仓库已初始化，`user.name=zhiyuedaren`、`user.email=354963935+zhiyuedaren@users.noreply.github.com`、`init.defaultBranch=main`，SSH 走 `ssh.github.com:443`。
- **连设备**（同一 Wi-Fi；IP 可能变，先 `ping` 或看路由器）：
  ```
  adb connect 192.168.124.9:5555
  adb devices
  ```
  原环境：平板 `192.168.124.9:5555`；小米电视 `192.168.124.7:5555`（用户授权可切 HDMI2/PC 模式）；IP 摄像头 `http://192.168.124.12:8080/shot.jpg`（供看真实电视画面，电量可能已耗尽，非必需）。

### 构建与部署

- 构建（在项目 `probe\` 目录）：`build.bat`（PowerShell 或 cmd 均可；PowerShell 直接 `.\probe\build.bat`）。成功输出 `BUILD_OK ...\probe\out\probe.apk`。
- 一键部署（Git Bash，在项目根目录）：`bash tools/deploy.sh`
  做的事：`cp probe/out/probe.apk module/y700ext/app/Y700Probe.apk`；`adb install -r --no-incremental probe/out/probe.apk`；把 `service.sh`、`module.prop`、`app/Y700Probe.apk` 推到 `/data/local/tmp`；调用 `tools/deploy_daemon.sh` 覆盖到 `/data/adb/modules/y700ext/` 并把旧的 `app_process` 守护进程杀掉重启。
- 手动启动 App（注意 `--display 0`，否则可能落到电视上变 ZUI 小窗）：
  ```
  adb -s 192.168.124.9:5555 shell "am start --display 0 -n com.y700.probe/.MainActivity"
  adb -s 192.168.124.9:5555 shell "am start --display 0 -n com.y700.probe/.MainActivity --ez auto true"   # 自动开始投送
  ```
- 设备 root 语法：`adb shell "su 0 -c '...'"`（`su 0` 后命令需正确引用；`su 0 -c 'screencap ...'`）。
- 看日志：`adb logcat -d -s Y700Probe:* Y700Injector:* Y700Pad:* Y700Panel:* Y700Desk:* Y700Bridge:* | tail -40`
- 删除模块（彻底停用，重启生效）：`adb shell "su 0 -c 'rm -rf /data/adb/modules/y700ext'"` 后重启；临时停守护：`su 0 -c 'for p in $(ps -A -o PID,NAME | awk "\$2==\"app_process\"{print \$1}"); do kill $p; done'`（`service.sh` 的守护循环可能再拉起，需先删模块或停循环）。
- 常见失败排查：`com.y700.probe` 装不上的旧包冲突 → 卸载重装；`Bridge.isConnected()==false`（首页右上「守护未连接」）→ 守护没起，`su 0 -c 'cat /data/local/tmp/y700inj.log'` 看；VD 创建失败 `VdBridge createVd ... fail` → 看守护是否注册了 `y700vd`（日志 `svc registered y700vd`）以及 App 是否收到 HANDOVER 广播；投送后 App 内跳转被丢回主屏 → 确认 VD 带 `TRUSTED` 标志。

## 5. 看画面 / 验证方法

- `python tools/eyes.py d0 tv` → 截平板（display 0）和电视（非 0 外接屏），缩放到 `tmp/shots/{d0,tv}.jpg`；`python tools/eyes.py vd` 尝试截虚拟屏。它用 `dumpsys SurfaceFlinger --display-id` 动态找 SurfaceFlinger display id，**没有写死 display id**。
- 也可用 IP 摄像头看真实电视。
- `inputs` 测试：`adb shell "input -d <vdId> tap x y"`（仅作对照，正式链路走 FIFO）。
- 调试广播（见 2.1 末尾）可远程切心跳对照模式 / 触控画像 / MOVE 合并。
- 诊断 FIFO 命令：`tlist`（列 root task，查 displayId/顶层 Activity）、`tstat`（触控统计）、`vdtest` / `svc_test`（验证 root 侧 VD 与 Binder 注册）。

## 6. 当前状态、未验证项与待办（接手重点）

### A. 已实现并验证过的主要功能（12-16 ～ 12-19）

- 受信任虚拟屏（root 创建）+ 电视 `Presentation` + 平板预览同帧输出；分辨率 1440p / 1080p / 4K 选项（1440p 实测；1080p/4K 未做性能评估）。
- 预览直接触控（多指）、触控板模式（`mm/mc/ms` + 指针）、虚拟屏上的系统输入法（微信/ZUI 自带可输入，App 不改默认输入法）、控制条（返回/主页/多任务/应用/输入切换/断开）。v0.6 已将旧应用抽屉/最近任务/桌面长按直接移出替换为：分类应用库 + 可见图钉固定/撤销、真实 VD 运行任务中心（单应用/全部关闭二次确认、强制停止兜底）、VD 桌面长按二次确认移除 + 撤销（详见上方 v0.6 条）。
- 兼容镜像整体移除；投送不再切换系统输入法；`VdGuard` 防止 VD Activity 落到主屏；息屏/拔线自动退出；仅预览模式；首页防垃圾帧心跳；预览低分辨率缓冲与浮层降帧；4K 下预览优先渲染（4K60 视频实测稳态 60fps、零 >20ms 长帧）。
- 「12-17 下午闪屏修复」「12-19 交互改造」细节见 `memory/2026-12-17.md` 与源码注释。

### B. 仍需真机验证 / 回归的项

1. **系统输入法保持**：投送开始/切换应用/断开后 `default_input_method` 应保持用户当前选择，不再被重置为 LatinIME。已实测：旧版升级安装后守护自动恢复微信输入法并删除备份；新版开始投送、打开视界 MPV 后仍为 `com.tencent.wetype/.plugin.hld.WxHldService`。旧版遗留备份仍由 `imeRecoverLeftover()` 兜底清理。
2. **HDMI 自动进入扩展模式**（代码已有，未验证）：`service.sh` 守护循环每秒读 `/sys/class/drm/card0-DP-1/status`，非 connected→connected 时唤醒屏幕并 `am start --display 0 -n com.y700.probe/.MainActivity --ez auto true`；`MainActivity` 收到 `auto` 延迟 500ms `startCasting()`。待测：开机已插线、拔线/重插、电视切到别的 HDMI 源、自动触发幂等（已在投送时又被拉起）、路径在不同口是否一致。
3. **系统输入法兼容**：用户已确认微信输入法、ZUI 自带输入法在虚拟屏 MPV 搜索框可正常输入；不同 App 的输入框（WebView/Flutter/原生 EditText）与中文候选、退格、回车仍需按需回归。自绘 `KbdView` 已停用。
4. **旧键盘注入 `injSmart` 降级（仅旧协议）**：`txt` 已无界面入口；`key` 仍用于控制条返回等，目标窗口未聚焦时看 `Y700Injector` 日志 `inj slow ... -> async for 2s`。
5. **触控板模式 / 4K 分辨率 / 仅预览模式 / 应用抽屉与桌面长按固定** 的回归与性能（发热、帧率）。
6. **兼容镜像移除后的清理**：`service.sh` 里的 `wm size/density reset` 只是开机兜底，保留无害；确认无残留入口引用 `MirrorOverlay` / `MirrorTileService` / `mirror*` 命令（源码已清）。
7. **文档与原型滞后**：`docs/设计文档-v0.3.md` 未按当前实现重写（文首已加注说明）；`ui/mockup-v0.3.html` 仍含兼容镜像屏。
8. **小问题**：`module.prop` versionCode=3 而 APK `AndroidManifest.xml` versionCode=2；调试日志较多（`logcat` 明文打印按键/注入结果），收尾时可降级；`VdProvider.java` 已弃用，可删或留作参考；`HomeView` 顶部说明仍写着“3 步”等文案，与当前交互基本一致。

### C. 其它待完善

- 投送中/浮层打开时预览不能停（停了会触发静止垃圾帧），只能降帧；若改渲染策略注意保留这一点。
- ZUI 权限 `GET_INSTALLED_APP` 由 `service.sh` 每轮补设；换设备/重置需重新放行。
- 应用面板/最近任务首次打开已有预热（`panel.prepare()`），若改图标加载注意保持。

## 7. 关键坑位清单（别重踩）

1. **不要改 `wm size/density`**：兼容镜像已整体移除，主屏 3040×1904/440 不能动；`service.sh` 的 reset 只是开机清理。
2. `am start` 到虚拟屏必须带 `--display <vdId> --windowingMode 1`；不带 `--display` 在插电视后可能落到电视屏幕。
3. display id **动态变化**（重启/重插后可能是 2、3、4…）；只能通过 `DisplayManager.getDisplays()` 按 `Display.FLAG_PRESENTATION` / 名称（如包含 HDMI/DP/外接）/ 非默认屏动态枚举，不能写死。分辨率/密度同理动态读。
4. 虚拟屏必须由 **root 守护进程**创建并带 `PUBLIC | OWN_CONTENT_ONLY | TRUSTED(0x400)`：不受信任的 VD 会把第三方 App 内部 `startActivity` 丢回 display 0；缺 `OWN_CONTENT_ONLY` 会产生主屏镜像鬼影。
5. GL 纹理坐标：`SurfaceTexture` 自带方向，顶点和纹理坐标要同向（`{-1,-1,0,0; 1,-1,1,0; -1,1,0,1; 1,1,1,1}` 顺序对应），不要预翻转，否则画面上下镜像。
6. `bundle` 字符串参数用 `--es key value`（`--ez` 只接受布尔）。
7. App 调 `su` 在 KernelSU 下看不见（命名空间隔离），本地 socket 被 SELinux 拒绝 → 保持 FIFO + 常驻 root 守护模式；FIFO 放 App 私有目录 `/data/user/0/com.y700.probe/files/inj.fifo`。App 拿守护 Binder 走广播 `HANDOVER` + `VdReceiver`（`getService` hidden API 拦、`ContentProvider.call` 被拒）。
8. 模块的 `system/` 不挂载（无 metamodule）——别把 APK 放 `/system/priv-app` 指望生效。
9. Bash 调 adb 前 `export MSYS_NO_PATHCONV=1`，否则 `/data/...` 被 Git Bash 转成 Windows 路径；截图必须 `cmd /c "adb ... exec-out screencap -p > tmp_xxx.png"`（PowerShell 重定向会损坏 PNG）。
10. `su 0 -c '...'` 引号/转义：单引号包整条命令，内层双引号；脚本推送后再执行更稳（`tools/deploy_daemon.sh`）。
11. 用户要求平板常亮：`stay_on_while_plugged_in=15`（`service.sh` 开机设），App 自身 `FLAG_KEEP_SCREEN_ON`（可在首页设置关）；别让息屏把 HDMI 弄退出。
12. **不要再自动切 LatinIME**：微信/ZUI 输入法会吞守护合成的 `txt/key` 按键注入，但虚拟屏上由系统输入法自己弹出的键盘可以正常触摸输入；因此投送不改 `default_input_method`，自绘键盘也不再挂载。旧版遗留备份 `/data/local/tmp/y700_ime_backup` 仍由守护恢复清理。
13. **同步注入在无焦点窗口会阻塞 5 秒**：触控默认走异步 + 事件时间取注入时刻（`tprof 2`）；键盘走 `injSmart`（默认同步、慢则 2 秒异步窗口）。
14. 投送中/浮层打开时预览**只能降帧不能停**；首页插外接屏静止时必须有心跳无效区，否则内屏闪垃圾帧；`HomeView`/`CastChrome` 状态没变不要 `invalidate`。
15. 用户每 ≤10 分钟要一次进度汇报；改动前说明、改后给可验证结果。
16. 仓库 `main` 分支、Private；提交前确认 `git status`，不要带入 `tmp_*.png`、`probe/out/`、`.acl-reports/`、`tmp/` 等本地垃圾（已在 `.gitignore`）。

## 8. 建议的下一步顺序

1. 真机跑一遍 6B 的 HDMI 自动进入/拔出清理/重插，修掉发现的问题并补日志/幂等保护；输入法已改为保留系统默认并由 VD 内系统 IME 直接输入。
2. 回归微信/ZUI 输入法在不同 App 输入框中的中文候选与退格/回车；旧 `injSmart` 键盘注入仅保留给 `key` 控制键与调试。
3. 按 `docs/设计文档-v0.3.md` 与 `ui/mockup-v0.3.html` 走查首页、投送中界面、控制条、应用抽屉/桌面与当前实现的差异并打磨（注意兼容镜像已删）。
4. 回归：双指、滚动、长按、应用抽屉固定/取消、最近任务、关闭投送后 TV 回 PC 桌面/平板回桌面、重启恢复、异常断电后无残留。
5. 性能与画质（1080p / 1440p / 4K），收尾清理调试日志与临时脚本，必要时把 VdProvider 等弃用代码删掉，统一 versionCode。
