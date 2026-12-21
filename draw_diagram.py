from PIL import Image, ImageDraw, ImageFont

W, H = 1720, 1120
img = Image.new("RGB", (W, H), (248, 250, 252))
d = ImageDraw.Draw(img)

FB = "C:/Windows/Fonts/msyhbd.ttc"
FR = "C:/Windows/Fonts/msyh.ttc"
title_f = ImageFont.truetype(FB, 34)
h_f = ImageFont.truetype(FB, 22)
b_f = ImageFont.truetype(FR, 18)
s_f = ImageFont.truetype(FB, 20)
sm_f = ImageFont.truetype(FR, 16)

dark = (30, 41, 59)
blue = (37, 99, 235)
blue_bg = (219, 234, 254)
green = (5, 150, 105)
green_bg = (209, 250, 229)
orange = (234, 88, 12)
orange_bg = (255, 237, 213)
purple = (124, 58, 237)
purple_bg = (237, 233, 254)
gray = (100, 116, 139)

d.text((W//2, 28), "Y700 扩展投屏原理：如何做到电视满屏 16:9", font=title_f, fill=dark, anchor="mm")

def rrect(xy, fill, outline, width=3, r=14):
    d.rounded_rectangle(xy, radius=r, fill=fill, outline=outline, width=width)

def block(xy, title, lines, fill, tcolor, tfont=h_f, bfont=b_f):
    x0, y0, x1, y1 = xy
    rrect(xy, fill, tcolor)
    d.text((x0 + 18, y0 + 12), title, font=tfont, fill=tcolor)
    yy = y0 + 14 + tfont.size + 8
    for ln in lines:
        d.text((x0 + 18, yy), ln, font=bfont, fill=dark)
        yy += bfont.size + 8

def arrow(p1, p2, color, width=4, head=16, dashed=False):
    import math
    x1, y1 = p1; x2, y2 = p2
    ang = math.atan2(y2 - y1, x2 - x1)
    bx, by = x2 - head * math.cos(ang), y2 - head * math.sin(ang)
    d.line([x1, y1, bx, by], fill=color, width=width)
    for s in (-1, 1):
        a2 = ang + s * 2.6
        d.line([bx, by, x2 + head * 0.4 * math.cos(a2), y2 + head * 0.4 * math.sin(a2)], fill=color, width=width)


# ===== 平板 (left) =====
tx0, ty0, tx1, ty1 = 40, 80, 640, 870
rrect((tx0, ty0, tx1, ty1), (255, 255, 255), blue, width=4, r=18)
d.text((tx0 + 20, ty0 + 12), "平板 Y700 本机屏 (3040x1912)  -  画面完全不变", font=h_f, fill=blue)

# 本机桌面
block((tx0+20, ty0+52, tx1-20, ty0+142), "本机桌面 (display 0)",
      ["原生系统照常运行，不改 wm size/density，触摸不失灵"], (241,245,249), gray)

# 虚拟屏
block((tx0+20, ty0+162, tx1-20, ty0+332), "虚拟屏 y700-vd (App 内创建，无物理屏)",
      ["DisplayManager.createVirtualDisplay(2560x1440, 320dpi)",
       "= 16:9 画布；PUBLIC | OWN_CONTENT_ONLY、不受信任",
       "(所以没有 ZUI 任务栏/状态栏遮挡)",
       "am start --display <vd> --windowingMode 1",
       "-> 应用全屏启动到虚拟屏上"], blue_bg, blue)

# Mirror
block((tx0+20, ty0+352, tx1-20, ty0+472), "Mirror.java  (EGL / GLES 合成器)",
      ["从虚拟屏拿 SurfaceTexture，",
       "把同一帧画面同时画到两个 SurfaceView"], green_bg, green)

# 预览
block((tx0+20, ty0+492, tx1-20, ty0+592), "平板预览 SurfaceView (1600x912)",
      ["投送画面 + 触控光标显示在这里"], green_bg, green)

# 输入回传
block((tx0+20, ty0+612, tx1-20, ty0+770), "触控/键盘回传链路",
      ["预览上的坐标 按比例映射到 VD 坐标",
       "Bridge -> FIFO /data/user/0/.../files/inj.fifo",
       "root 守护 Injector (app_process, KernelSU 拉起)",
       "InputManagerGlobal.injectInputEvent(ev)",
       "+ setDisplayId(vd)  ->  事件注入进虚拟屏"], purple_bg, purple)

d.text((tx0+20, ty0+790), "FIFO 协议: d/m/u 单指  mt 多指  key 键  txt 文本  am 启动", font=sm_f, fill=gray)

# ===== 电视 (right) =====
cx0, cy0, cx1, cy1 = 1080, 80, 1690, 870
rrect((cx0, cy0, cx1, cy1), (255, 255, 255), orange, width=4, r=18)
d.text((cx0 + 20, cy0 + 12), "小米电视 (HDMI2, 4K 16:9)", font=h_f, fill=orange)

block((cx0+20, cy0+52, cx1-20, cy0+172), "连接方式",
      ["USB-C DP Alt Mode  ->  HDMI 有线",
       "电视作为平板的【扩展屏】(不是镜像)",
       "DisplayManager 按 FLAG_PRESENTATION 枚举"], (255,251,235), orange)

block((cx0+20, cy0+202, cx1-20, cy0+392), "Presentation 全屏窗口",
      ["电视 = 一块真实的第二屏幕 (display id 动态)",
       "在其上打开 SurfaceView 铺满整屏",
       "EGL 把虚拟屏 2560x1440 的帧",
       "GPU 拉伸绘制到这个全屏 SurfaceView",
       "16:9 -> 16:9 无黑边, 即满屏"], orange_bg, orange)

block((cx0+20, cy0+422, cx1-20, cy0+532), "纯 GPU 合成",
      ["不抓屏、不转码、不编码推流",
       "电视拿到的就是 DP 输出的原生帧"], (255,251,235), orange)

# ===== 中间箭头 =====
arrow((660, ty0+412), (1070, cy0+292), green, width=5)
d.text((855, 330), "同一帧画面 双路渲染", font=h_f, fill=green, anchor="mm")
d.text((855, 362), "(电视全屏 + 平板预览)", font=sm_f, fill=green, anchor="mm")

# 虚拟屏 -> Mirror -> 预览 (平板内部)
arrow((340, ty0+332), (340, ty0+352), blue, width=4)
arrow((340, ty0+472), (340, ty0+492), green, width=4)
arrow((340, ty0+592), (340, ty0+612), purple, width=4)
d.text((352, ty0+596), "触摸坐标", font=sm_f, fill=purple)

# 注入回虚拟屏 (左侧回环)
d.line([tx0+10, ty0+690, tx0+10, ty0+250], fill=purple, width=4)
arrow((tx0+10, ty0+250), (tx0+18, ty0+250), purple, width=4)
d.text((tx0+2, ty0+470), "注\n入\n回\n虚\n拟\n屏", font=sm_f, fill=purple, anchor="mm")

# 电视画面 -> 用户看到
# ===== 底部满屏原理说明 =====
notes = [
    ("1. 虚拟屏天生 16:9", "2560x1440 画布与电视 16:9 完全同比,\n内容不会有黑边/裁剪"),
    ("2. 电视是扩展屏非镜像", "Presentation 窗口直接占据\n电视整块屏幕"),
    ("3. GPU 拉伸铺满", "EGL 把 SurfaceTexture 画满\n全屏 SurfaceView, 硬件缩放"),
    ("4. 不受信任虚拟屏", "没有 ZUI 任务栏/状态栏叠加,\n画面纯净满屏"),
]
nx = 40
gap = 15
bw = (W - 80 - gap*3) // 4
for i, (t, body) in enumerate(notes):
    x0 = nx + i*(bw+gap)
    rrect((x0, 900, x0+bw, 1080), (255,255,255), dark, width=2, r=12)
    d.text((x0+16, 916), t, font=s_f, fill=dark)
    for j, ln in enumerate(body.split("\n")):
        d.text((x0+16, 950 + j*26), ln, font=sm_f, fill=gray)

img.save("tmp_cast_diagram.png")
print("SAVED")