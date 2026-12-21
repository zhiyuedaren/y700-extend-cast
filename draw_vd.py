from PIL import Image, ImageDraw, ImageFont
import math

W, H = 1560, 1290
img = Image.new("RGB", (W, H), (248, 250, 252))
d = ImageDraw.Draw(img)
FB = "C:/Windows/Fonts/msyhbd.ttc"
FR = "C:/Windows/Fonts/msyh.ttc"
title_f = ImageFont.truetype(FB, 32)
h_f = ImageFont.truetype(FB, 21)
b_f = ImageFont.truetype(FR, 17)
s_f = ImageFont.truetype(FR, 15)
sm_f = ImageFont.truetype(FR, 14)
dark=(30,41,59); blue=(37,99,235); blue_bg=(219,234,254)
green=(5,150,105); green_bg=(209,250,229); orange=(234,88,12); orange_bg=(255,237,213)
purple=(124,58,237); purple_bg=(237,233,254); gray=(100,116,139); gray_bg=(241,245,249)

d.text((W//2, 40), "App 虚拟屏原理：一块没有物理屏幕的『显示器』", font=title_f, fill=dark, anchor="mm")

def rrect(xy, fill, outline, width=3, r=14):
    d.rounded_rectangle(xy, radius=r, fill=fill, outline=outline, width=width)
def block(xy, title, lines, fill, tcolor, tfont=h_f, bfont=b_f):
    x0,y0,x1,y1 = xy
    rrect(xy, fill, tcolor)
    d.text((x0+18, y0+12), title, font=tfont, fill=tcolor)
    yy = y0 + 14 + tfont.size + 6
    for ln in lines:
        d.text((x0+18, yy), ln, font=bfont, fill=dark)
        yy += bfont.size + 8
def arrow(p1, p2, color, width=4, head=14):
    x1,y1 = p1; x2,y2 = p2
    ang = math.atan2(y2-y1, x2-x1)
    bx,by = x2-head*math.cos(ang), y2-head*math.sin(ang)
    d.line([x1,y1,bx,by], fill=color, width=width)
    for s in (-1,1):
        a2 = ang + s*2.6
        d.line([bx,by, x2+head*0.4*math.cos(a2), y2+head*0.4*math.sin(a2)], fill=color, width=width)

# ===== 第一层：物理屏幕 =====
block((60, 90, 620, 250), "平板本机屏 · display 0 · 3040×1912",
      ["原生桌面照常运行，wm size/density 完全不动",
       "投送时 App 在其上显示预览画面与控制条",
       "方案零侵入：销毁虚拟屏即彻底恢复"], gray_bg, gray)
block((940, 90, 1500, 250), "小米电视 · HDMI 扩展屏 · 4K 16:9",
      ["USB-C DP Alt Mode 有线连接",
       "系统把它当成一块真实屏幕（不是镜像）",
       "display id 动态，按 FLAG_PRESENTATION 枚举"], orange_bg, orange)

# ===== 第二层：系统 =====
rrect((60, 300, 1500, 800), (255,255,255), dark, width=3, r=18)
d.text((80, 314), "Android 系统 · SurfaceFlinger 同时管理多块 Display（平板屏 / 虚拟屏 / 电视扩展屏）", font=h_f, fill=dark)

block((100, 370, 800, 640), "y700-vd 虚拟屏（App 内创建）",
      ["DisplayManager.createVirtualDisplay( \u2192",
       "   (\"y700-vd\", 2560×1440, 320dpi, flags)",
       "· 画布天生 16:9，内容渲染无黑边",
       "· PUBLIC | OWN_CONTENT_ONLY，不受信任",
       "   → 无 ZUI 任务栏/状态栏遮挡",
       "· 系统注册为真实 Display（id 动态 2/3/4…）",
       "· am start --display <vd> --windowingMode 1",
       "   → 应用/桌面全屏跑在虚拟屏上"], blue_bg, blue)

block((880, 370, 1460, 640), "Mirror.java · EGL/GLES 同帧双路渲染",
      ["从虚拟屏获取 SurfaceTexture（零拷贝）",
       "把同一帧画面同时画到两个 SurfaceView：",
       "① 电视 Presentation 的全屏 SurfaceView → 满屏",
       "② 平板预览 SurfaceView（1600×912）→ 本机可见",
       "纯 GPU 合成：不抓屏、不转码、不编码推流",
       "2560×1440 帧由 GPU 拉伸绘制到 4K 全屏"], green_bg, green)

arrow((804, 500), (876, 500), blue, width=5)
d.text((840, 470), "帧", font=s_f, fill=blue, anchor="mm")
arrow((1170, 366), (1220, 256), green, width=5)
d.text((1240, 305), "满屏输出", font=s_f, fill=green)

# ===== 第三层：输入回传 =====
rrect((60, 840, 1500, 1050), purple_bg, purple, width=3, r=18)
d.text((80, 854), "输入回传：让平板变成虚拟屏的『触摸板 + 键盘』", font=h_f, fill=purple)
chain = ["预览上的触控/键盘", "坐标按比例映射\n到 VD 坐标", "写 FIFO inj.fifo\n(App 私有目录)", "root Injector 读取\n(KernelSU app_process)", "injectInputEvent(ev)\n+ setDisplayId(vd)", "事件注入回虚拟屏"]
cx = 90; cw = 210; gap = 26; cy = 920; ch = 90
for i, t in enumerate(chain):
    x0 = cx + i*(cw+gap)
    rrect((x0, cy, x0+cw, cy+ch), (255,255,255), purple, width=2, r=10)
    parts = t.split("\n")
    ty = cy + (ch - len(parts)*24)//2
    for p in parts:
        d.text((x0+cw//2, ty), p, font=s_f, fill=dark, anchor="mm")
        ty += 24
    if i < len(chain)-1:
        arrow((x0+cw+3, cy+ch//2), (x0+cw+gap-3, cy+ch//2), purple, width=3, head=10)
arrow((300, 836), (300, 646), purple, width=4)
d.text((312, 730), "注入回虚拟屏", font=s_f, fill=purple)

# ===== 底部：为什么用虚拟屏 =====
notes = [
 ("为什么不用改 wm size？", "改分辨率影响全系统、有风险，\n已降级为兜底『兼容镜像』\n(15s 倒计时自动回滚)"),
 ("满屏 = 同比画布 + 全屏窗口", "虚拟屏 16:9 天生无黑边，\n电视是扩展屏且 SurfaceView\n铺满整屏，GPU 硬件拉伸"),
 ("随时可恢复、零残留", "虚拟屏是 App 进程内的对象，\n退出投送/杀进程即消失，\n主屏与系统设置从未被改动"),
]
bw = (1440 - 40) // 3
for i, (t, body) in enumerate(notes):
    x0 = 60 + i*(bw+20)
    rrect((x0, 1090, x0+bw, 1260), (255,255,255), dark, width=2, r=12)
    d.text((x0+16, 1106), t, font=h_f, fill=dark)
    yy = 1140
    for ln in body.split("\n"):
        d.text((x0+16, yy), ln, font=s_f, fill=gray)
        yy += 24

img.save("tmp_virtual_display.png")
print("SAVED")