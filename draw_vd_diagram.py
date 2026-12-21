# -*- coding: utf-8 -*-
"""Y700 扩展投送：虚拟屏的作用 / 原理 / 为什么满屏输出 —— 单图示意"""
from PIL import Image, ImageDraw, ImageFont

W, H = 2100, 1360
img = Image.new("RGB", (W, H), (246, 248, 251))
d = ImageDraw.Draw(img)

FB = "C:/Windows/Fonts/msyhbd.ttc"
FR = "C:/Windows/Fonts/msyh.ttc"
f_title = ImageFont.truetype(FB, 38)
f_h     = ImageFont.truetype(FB, 24)
f_b     = ImageFont.truetype(FR, 19)
f_bb    = ImageFont.truetype(FB, 21)
f_s     = ImageFont.truetype(FR, 17)
f_sb    = ImageFont.truetype(FB, 18)

INK   = (15, 23, 42)
BLUE  = (37, 99, 235)
GREEN = (22, 163, 74)
PURPLE= (126, 34, 206)
ORANGE= (234, 88, 12)
GRAY  = (71, 85, 105)

def arrow(p1, p2, color, width=5, head=14):
    d.line([p1, p2], fill=color, width=width)
    import math
    ang = math.atan2(p2[1] - p1[1], p2[0] - p1[0])
    for da in (math.radians(150), -math.radians(150)):
        d.line([p2, (p2[0] + head * math.cos(ang + da), p2[1] + head * math.sin(ang + da))],
               fill=color, width=width)

def poly_arrow(pts, color, width=5, head=14):
    for a, b in zip(pts, pts[1:]):
        d.line([a, b], fill=color, width=width)
    arrow(pts[-2], pts[-1], color, width, head)

def ctext(cx, cy, s, font, fill):
    w = d.textlength(s, font=font)
    d.text((cx - w / 2, cy), s, font=font, fill=fill)

def rrect(box, fill, outline, width=3, radius=14, dash=None):
    if dash:
        # dashed rectangle: draw segments along the border
        x0, y0, x1, y1 = box
        on, off = dash
        def seg(a, b, horizontal):
            pos = a
            while pos < b:
                end = min(pos + on, b)
                if horizontal:
                    d.line([(pos, y0), (end, y0)], fill=outline, width=width)
                    d.line([(pos, y1), (end, y1)], fill=outline, width=width)
                else:
                    d.line([(x0, pos), (x0, end)], fill=outline, width=width)
                    d.line([(x1, pos), (x1, end)], fill=outline, width=width)
                pos = end + off
        seg(x0, x1, True); seg(x0, x1, True)
        seg(y0, y1, False); seg(y0, y1, False)
        # corner arcs skipped (sharp corners) - acceptable schematic style
    else:
        d.rounded_rectangle(box, radius=radius, fill=fill, outline=outline, width=width)

# ---------------- title ----------------
ctext(W / 2, 26, "Y700 扩展投送 · 虚拟屏：作用、原理与为什么能满屏输出", f_title, INK)

# ---------------- tablet (left) ----------------
ctext(265, 96, "平板 Y700 · 本机画面完全不变", f_bb, GRAY)
rrect((60, 130, 470, 790), (51, 65, 85), INK, 5, 26)
rrect((92, 162, 438, 750), (241, 245, 249), (148, 163, 184), 2, 10)
# upper: own desktop
rrect((100, 170, 430, 440), (226, 232, 240), GRAY, 2, 8)
d.text((114, 182), "本机桌面 · display 0", font=f_bb, fill=INK)
for i, s in enumerate(["3040×1904 / 440dpi 原生", "wm size / density 不改", "投送时照常独立使用"]):
    d.text((114, 218 + i * 30), s, font=f_s, fill=GRAY)
# lower: preview
rrect((100, 456, 430, 742), (220, 252, 231), GREEN, 2, 8)
d.text((114, 468), "投送预览 SurfaceView", font=f_bb, fill=GREEN)
for i, s in enumerate(["与电视同帧画面", "触控 / 键盘输入源", "控制条 · 应用面板"]):
    d.text((114, 504 + i * 30), s, font=f_s, fill=(21, 128, 61))

# ---------------- system container (middle) ----------------
rrect((520, 96, 1470, 840), (255, 255, 255), INK, 3, 16)
d.text((545, 770), "SurfaceFlinger 同时管理三块 Display：平板屏 · 虚拟屏 · 电视扩展屏", font=f_h, fill=INK)

# virtual display canvas (dashed = no physical screen)
rrect((560, 170, 1120, 495), (239, 246, 255), BLUE, 3, 12, dash=(14, 8))
d.text((578, 182), "虚拟屏 y700-vd · 没有物理屏幕的『显示器』", font=f_bb, fill=BLUE)
d.text((578, 210), "作用：应用画面在此独立生成，与平板本机屏互不干扰", font=f_s, fill=BLUE)
# app tiles
for i in range(4):
    rrect((590 + i * 84, 246, 646 + i * 84, 302), (191, 219, 254), BLUE, 2, 8)
d.text((930, 262), "← 桌面 / 应用全屏跑在它上面", font=f_sb, fill=INK)
for i, s in enumerate([
    "createVirtualDisplay(2560×1440 @320dpi) → 16:9 画布",
    "系统登记为真实 Display（id 动态 2/3/4…）",
    "am start --display <vd> --windowingMode 1 → 应用全屏",
    "PUBLIC | OWN_CONTENT_ONLY · 不受信任 → 无 ZUI 任务栏/状态栏",
]):
    d.text((578, 330 + i * 30), s, font=f_s, fill=INK)

# mirror block
rrect((560, 540, 1120, 700), (220, 252, 231), GREEN, 3, 12)
d.text((578, 552), "Mirror.java · EGL/GLES 同帧双路渲染", font=f_bb, fill=GREEN)
for i, s in enumerate([
    "取虚拟屏 SurfaceTexture（零拷贝，不截屏）",
    "同一帧同时画到两块 SurfaceView：",
    "① 电视 Presentation 全屏 SurfaceView → 满屏输出",
    "② 平板预览 SurfaceView → 本机可见",
]):
    d.text((578, 584 + i * 28), s, font=f_s, fill=(21, 128, 61))

# frame arrow VD -> Mirror
arrow((840, 495), (840, 540), BLUE, 5)
d.text((856, 505), "帧", font=f_sb, fill=BLUE)

# ---------------- TV (right) ----------------
rrect((1540, 140, 1960, 760), (51, 65, 85), INK, 5, 22)
rrect((1572, 172, 1928, 728), (15, 23, 42), (71, 85, 105), 2, 8)
d.text((1590, 186), "满屏 SurfaceView", font=f_h, fill=(74, 222, 128))
for i, s in enumerate(["Presentation 窗口占满整块电视", "同一帧 GPU 拉伸到 4K 全屏", "HDMI2 · 4K · 16:9", "扩展屏（不是镜像）"]):
    d.text((1590, 222 + i * 28), s, font=f_s, fill=(226, 232, 240))
rrect((1600, 350, 1900, 518), (20, 83, 45), (74, 222, 128), 3, 8)
ctext(1750, 420, "满屏 16:9 画面", f_bb, (187, 247, 208))
ctext(1750, 786, "小米电视 · USB-C DP Alt Mode 有线", f_bb, ORANGE)

# mirror -> TV arrow
arrow((1120, 620), (1536, 470), GREEN, 6)
ctext(1290, 492, "满屏输出 · GPU 拉伸 4K", f_bb, GREEN)
# mirror -> tablet preview arrow
arrow((560, 640), (474, 620), GREEN, 5)

# ---------------- input return strip ----------------
rrect((60, 870, 1960, 1050), (245, 243, 255), PURPLE, 3, 14)
d.text((85, 884), "输入回传：平板 = 虚拟屏的『触摸板 + 键盘』", font=f_h, fill=PURPLE)
boxes = [["预览上触控/键盘"], ["坐标按比例映射到 VD"], ["写入 FIFO inj.fifo"],
         ["root Injector 读取", "(KernelSU)"], ["injectInputEvent", "+ setDisplayId(vd)"], ["事件注入回虚拟屏"]]
bw, gap, x0, by = 290, 26, 85, 930
for i, lines in enumerate(boxes):
    x = x0 + i * (bw + gap)
    rrect((x, by, x + bw, by + 86), (255, 255, 255), PURPLE, 2, 10)
    if len(lines) == 1:
        ctext(x + bw / 2, by + 30, lines[0], f_sb, PURPLE)
    else:
        ctext(x + bw / 2, by + 14, lines[0], f_sb, PURPLE)
        ctext(x + bw / 2, by + 46, lines[1], f_sb, PURPLE)
    if i < 5:
        arrow((x + bw + 2, by + 43), (x + bw + gap - 4, by + 43), PURPLE, 4, 11)
# tablet -> first box
arrow((255, 792), (222, 926), PURPLE, 5)
# injection loop: last box -> around right/top -> into VD top
poly_arrow([(1787, 973), (2030, 973), (2030, 70), (840, 70), (840, 166)], PURPLE, 5)
ctext(1880, 22, "事件按 display id 注入回虚拟屏", f_bb, PURPLE)

# ---------------- why fullscreen ----------------
d.text((60, 1082), "为什么可以满屏输出？", font=f_title, fill=INK)
cards = [
    ("① 画布原生 16:9", "虚拟屏 2560×1440 与电视 16:9 同比例，\n应用按 1280×720dp 原生排版渲染，\n无黑边、无裁切、无变形。", BLUE),
    ("② 扩展屏而非镜像", "电视是独立 Display，Presentation 的\nSurfaceView 占满整块电视；\n不是把 16:10 主屏缩小塞进去。", GREEN),
    ("③ 无系统栏遮挡", "VD 不受信任 + --windowingMode 1\n全屏窗口：无 ZUI 任务栏/状态栏压边，\n画面真正铺满。", ORANGE),
    ("④ GPU 硬件拉伸", "EGL 把 SurfaceTexture 硬件缩放到\n4K 满屏 SurfaceView；不截屏不转码，\n低延迟、同帧双路。", PURPLE),
]
cw, cgap = 452, 24
for i, (t, body, color) in enumerate(cards):
    x = 60 + i * (cw + cgap)
    rrect((x, 1130, x + cw, 1300), (255, 255, 255), color, 3, 12)
    d.text((x + 18, 1144), t, font=f_bb, fill=color)
    for j, line in enumerate(body.split("\n")):
        d.text((x + 18, 1182 + j * 30), line, font=f_s, fill=INK)
ctext(W / 2, 1322, "结束投送 / 杀进程 → 虚拟屏立即销毁，主屏与系统设置零残留（兼容镜像仅作兜底，15s 自动回退）", f_sb, GRAY)

img.save("vd_principle_diagram.png")
print("SAVED vd_principle_diagram.png")
