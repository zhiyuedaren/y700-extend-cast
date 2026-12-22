#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Generate TV-side dock overlay concept art (no runtime code)."""
from PIL import Image, ImageDraw, ImageFont, ImageFilter
import numpy as np
import os, random

ROOT = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(ROOT, "ui")
os.makedirs(OUT, exist_ok=True)

REG = r"C:\Windows\Fonts\msyh.ttc"
BOLD = r"C:\Windows\Fonts\msyhbd.ttc"

def font(size, bold=False):
    return ImageFont.truetype(BOLD if bold else REG, size)

def rgba(h, a=255):
    h = h.lstrip('#')
    return (int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16), a)

JADE = "#4ADEA8"
JADE_LIGHT = "#8DF4D1"
INK = "#052017"
TEXT = "#F1F5F2"
DIM = "#94ADA3"
SOFT = "#DDE9E3"

W, H = 2560, 1700
TV_X, TV_Y, TV_W, TV_H = 320, 220, 1920, 1080

# ---------------- board background ----------------
yy = np.linspace(0, 1, H)[:, None]
xx = np.linspace(0, 1, W)[None, :]
arr = np.zeros((H, W, 3), dtype=np.float32)
top = np.array([6, 15, 13], dtype=np.float32)
bot = np.array([11, 20, 18], dtype=np.float32)
arr[:, :, :] = top + (bot - top) * yy[:, :, None]
# muted jade ambient glows
for cx, cy, sx, sy, col in [(350, 170, 520, 240, (12, 44, 34)), (2220, 150, 560, 260, (10, 34, 31)), (1400, 1690, 900, 160, (10, 26, 23))]:
    g = np.exp(-(((np.arange(W)[None, :] - cx) / sx) ** 2 + ((np.arange(H)[:, None] - cy) / sy) ** 2))
    arr += g[:, :, None] * np.array(col, dtype=np.float32)
arr = np.clip(arr, 0, 255).astype(np.uint8)
board = Image.fromarray(arr, "RGB").convert("RGB")

d = ImageDraw.Draw(board, "RGBA")
d.text((320, 63), "Y700 扩展投送  /  TV OVERLAY CONCEPT", font=font(21, True), fill=rgba(JADE, 235))
d.text((320, 103), "电视端 Dock：底部悬浮控制栏", font=font(52, True), fill=rgba(TEXT))
sub = "投送期间叠在 16:9 App 画面上  ·  与平板 Dock 共享同一份实时状态"
d.text((2238, 128), sub, font=font(25), fill=rgba(DIM), anchor="ra")

# ---------------- simulated 16:9 app frame ----------------
w, h = TV_W, TV_H
y = np.linspace(0, 1, h)[:, None]
x = np.linspace(0, 1, w)[None, :]
base = np.zeros((h, w, 3), dtype=np.float32)
sky_top = np.array([6, 18, 31], dtype=np.float32)
sky_mid = np.array([15, 45, 54], dtype=np.float32)
sky_bot = np.array([40, 56, 52], dtype=np.float32)
t = np.clip(y * 1.18, 0, 1)
base[:] = sky_top + (sky_mid - sky_top) * np.clip(t * 1.8, 0, 1)[:, :, None]
base[:] = base * (1 - np.clip((t - .53) * 1.6, 0, 1))[:, :, None] + sky_bot * np.clip((t - .53) * 1.6, 0, 1)[:, :, None]
# warm horizon glow
g1 = np.exp(-(((x - .70) / .29) ** 2 + ((y - .37) / .17) ** 2))
base += g1[:, :, None] * np.array([114, 61, 28], dtype=np.float32)
g2 = np.exp(-(((x - .70) / .10) ** 2 + ((y - .40) / .13) ** 2))
base += g2[:, :, None] * np.array([90, 50, 25], dtype=np.float32)
# cool atmospheric light left
g3 = np.exp(-(((x - .22) / .33) ** 2 + ((y - .35) / .24) ** 2))
base += g3[:, :, None] * np.array([10, 45, 41], dtype=np.float32)
base = np.clip(base, 0, 255).astype(np.uint8)
screen = Image.fromarray(base, "RGB").convert("RGBA")
sd = ImageDraw.Draw(screen, "RGBA")
# sparse dust / soft lens dots
random.seed(17)
for _ in range(42):
    px = random.randint(40, w - 40)
    py = random.randint(35, int(h * .67))
    r = random.choice([1, 1, 1, 2])
    a = random.randint(18, 62)
    sd.ellipse((px - r, py - r, px + r, py + r), fill=(184, 239, 223, a))
# distant ridges (original abstract silhouettes)
far = [(0, 675), (170, 608), (285, 640), (430, 565), (560, 632), (710, 610), (830, 668), (970, 590), (1110, 658), (1250, 600), (1410, 681), (1535, 616), (1700, 664), (1810, 632), (1920, 675), (1920, 1080), (0, 1080)]
sd.polygon(far, fill=(12, 32, 37, 218))
near = [(0, 760), (160, 684), (290, 721), (480, 651), (610, 729), (800, 695), (960, 780), (1110, 725), (1280, 780), (1430, 712), (1580, 774), (1730, 710), (1850, 763), (1920, 738), (1920, 1080), (0, 1080)]
sd.polygon(near, fill=(5, 19, 23, 245))
# subtle placeholder watermark
sd.text((54, 46), "被投送 App 画面", font=font(23, False), fill=(218, 239, 232, 95))
sd.text((54, 80), "16:9  ·  全屏占位示例", font=font(17, False), fill=(178, 210, 199, 82))
# bottom cinematic scrim so dock stays legible over bright frames
scrim = Image.new("RGBA", (w, h), (0, 0, 0, 0))
sp = np.zeros((h, w, 4), dtype=np.uint8)
for iy in range(730, h):
    tt = (iy - 730) / (h - 730)
    a = int(232 * (tt ** 1.65))
    sp[iy, :, 0:3] = [2, 8, 7]
    sp[iy, :, 3] = a
scrim = Image.fromarray(sp, "RGBA")
screen = Image.alpha_composite(screen, scrim).convert("RGB")
sd = ImageDraw.Draw(screen, "RGBA")

# ---------------- dock ----------------
DX, DY, DW, DH = 28, 938, 1864, 122
# shadow / glow
glow = Image.new("RGBA", (w, h), (0, 0, 0, 0))
gd = ImageDraw.Draw(glow)
gd.rounded_rectangle((DX, DY + 4, DX + DW, DY + DH + 4), radius=27, fill=(0, 0, 0, 215))
gd.rounded_rectangle((DX - 2, DY - 2, DX + DW + 2, DY + DH + 2), radius=29, outline=(74, 222, 168, 45), width=3)
glow = glow.filter(ImageFilter.GaussianBlur(12))
screen = Image.alpha_composite(screen.convert("RGBA"), glow).convert("RGB")
# Draw the whole OSD on a transparent layer, then composite once so translucent fills blend correctly.
dock_layer = Image.new("RGBA", (w, h), (0, 0, 0, 0))
sd = ImageDraw.Draw(dock_layer)
# graphite translucent rail
rail_fill = (11, 24, 20, 244)
sd.rounded_rectangle((DX, DY, DX + DW, DY + DH), radius=25, fill=rail_fill)
# subtle inner top highlight + jade hairline
sd.rounded_rectangle((DX + 1, DY + 1, DX + DW - 1, DY + DH - 1), radius=24, outline=(140, 244, 209, 48), width=1)
sd.line((DX + 32, DY + 1, DX + DW - 32, DY + 1), fill=(220, 255, 241, 28), width=1)
# very subtle horizontal texture band
sd.rounded_rectangle((DX + 6, DY + 6, DX + DW - 6, DY + DH - 6), radius=21, outline=(74, 222, 168, 14), width=1)

BTN_TOP, BTN_H = 952, 94

def center_text(x, cy, txt, f, fill, bold=False):
    sd.text((x, cy), txt, font=f, fill=fill, anchor="mm")

def draw_nav(x, label, kind, active=False):
    box = (x, BTN_TOP, x + 108, BTN_TOP + BTN_H)
    cx, cy = x + 54, BTN_TOP + 34
    if active:
        ag = Image.new("RGBA", (w, h), (0, 0, 0, 0))
        ad = ImageDraw.Draw(ag)
        ad.rounded_rectangle((x - 2, BTN_TOP - 2, x + 110, BTN_TOP + BTN_H + 2), radius=21, fill=(74, 222, 168, 95))
        ag = ag.filter(ImageFilter.GaussianBlur(9))
        dock_layer.alpha_composite(ag)
        sd.rounded_rectangle(box, radius=19, fill=(37, 185, 136, 255), outline=(155, 248, 218, 245), width=2)
        col = rgba("#042319", 255)
        txt = rgba("#032017", 255)
    else:
        sd.rounded_rectangle(box, radius=19, fill=(228, 255, 245, 15), outline=(228, 255, 245, 25), width=1)
        col = rgba("#E8F5EE", 245)
        txt = rgba("#DCECE4", 235)
    if kind == "back":
        sd.line([(cx - 6, cy - 10), (cx - 17, cy), (cx - 6, cy + 10)], fill=col, width=3, joint="curve")
        sd.line([(cx - 16, cy), (cx + 15, cy), (cx + 15, cy + 7)], fill=col, width=3, joint="curve")
    elif kind == "home":
        pts = [(cx, cy - 14), (cx - 17, cy), (cx - 11, cy), (cx - 11, cy + 13), (cx - 3, cy + 13), (cx - 3, cy + 4), (cx + 4, cy + 4), (cx + 4, cy + 13), (cx + 11, cy + 13), (cx + 11, cy), (cx + 17, cy)]
        sd.line(pts + [pts[0]], fill=col, width=3, joint="curve")
    elif kind == "tasks":
        sd.rounded_rectangle((cx - 17, cy - 12, cx + 5, cy + 6), radius=4, outline=col, width=3)
        sd.rounded_rectangle((cx - 5, cy - 4, cx + 17, cy + 14), radius=4, outline=col, width=3)
    elif kind == "apps":
        s = 6
        for ox, oy in [(-10, -10), (3, -10), (-10, 3), (3, 3)]:
            sd.rounded_rectangle((cx + ox, cy + oy, cx + ox + s, cy + oy + s), radius=2, fill=col)
    center_text(x + 54, BTN_TOP + 76, label, font(18, active), txt)

x_nav = 46
for i, (label, kind) in enumerate([("返回", "back"), ("主页", "home"), ("多任务", "tasks"), ("应用", "apps")]):
    draw_nav(x_nav + i * 116, label, kind, active=(kind == "apps"))

# separators / metrics
sd.line((530, DY + 26, 530, DY + DH - 26), fill=(190, 235, 214, 28), width=1)
sd.line((1538, DY + 26, 1538, DY + DH - 26), fill=(190, 235, 214, 28), width=1)

def metric(x, label, value, color=TEXT, vsize=21, bar=None):
    sd.text((x, DY + 30), label, font=font(15), fill=rgba("#8FA9A0", 240), anchor="lm")
    sd.text((x, DY + 66), value, font=font(vsize, True), fill=rgba(color), anchor="lm")
    if bar is not None:
        frac, bc = bar
        by = DY + 88
        sd.rounded_rectangle((x, by, x + 72, by + 4), radius=2, fill=(220, 255, 240, 22))
        sd.rounded_rectangle((x, by, x + max(4, int(72 * frac)), by + 4), radius=2, fill=rgba(bc, 235))

metric(554, "输出", "3840 × 2160 · 60Hz", TEXT, 19)
metric(828, "帧率", "60 fps", JADE_LIGHT, 21)
metric(930, "渲染", "0.8 ms", TEXT, 21, bar=(0.18, JADE))
metric(1040, "GPU", "12%", TEXT, 21, bar=(0.12, "#7DB7E8"))
metric(1142, "CPU", "19%", TEXT, 21, bar=(0.19, "#F2B866"))
metric(1246, "内存", "7.8 / 10.9 GB", SOFT, 18)
metric(1412, "旁路充电", "未开启", "#B9C9C1", 18)

# right actions

def draw_action(x, wdt, label, kind, warm=False):
    box = (x, BTN_TOP, x + wdt, BTN_TOP + BTN_H)
    cx, cy = x + wdt // 2, BTN_TOP + 34
    if warm:
        fill = (255, 122, 118, 20)
        outline = (255, 155, 149, 42)
        col = rgba("#FFB0A9", 245)
        txt = rgba("#FFD0CB", 235)
    else:
        fill = (228, 255, 245, 15)
        outline = (228, 255, 245, 25)
        col = rgba("#E8F5EE", 242)
        txt = rgba("#DCECE4", 235)
    sd.rounded_rectangle(box, radius=19, fill=fill, outline=outline, width=1)
    if kind == "rotate":
        sd.arc((cx - 14, cy - 14, cx + 14, cy + 14), start=45, end=315, fill=col, width=3)
        sd.line([(cx + 9, cy - 15), (cx + 15, cy - 5), (cx + 4, cy - 4)], fill=col, width=3, joint="curve")
    elif kind == "sleep":
        # crescent: outer bright disc, cut by dark shifted disc in a temporary layer
        tmp = Image.new("RGBA", (w, h), (0, 0, 0, 0))
        td = ImageDraw.Draw(tmp)
        td.ellipse((cx - 14, cy - 14, cx + 14, cy + 14), fill=col)
        td.ellipse((cx - 5, cy - 18, cx + 23, cy + 10), fill=(15, 30, 26, 255))
        dock_layer.alpha_composite(tmp)
    elif kind == "exit":
        sd.line([(cx - 4, cy - 13), (cx - 15, cy - 13), (cx - 15, cy + 13), (cx - 4, cy + 13)], fill=col, width=3, joint="curve")
        sd.line([(cx - 8, cy), (cx + 15, cy)], fill=col, width=3)
        sd.line([(cx + 7, cy - 8), (cx + 15, cy), (cx + 7, cy + 8)], fill=col, width=3, joint="curve")
    center_text(cx, BTN_TOP + 76, label, font(18, False), txt)

draw_action(1544, 108, "翻转界面", "rotate")
draw_action(1660, 100, "立即息屏", "sleep")
draw_action(1768, 106, "断开", "exit", warm=True)

screen = Image.alpha_composite(screen.convert("RGBA"), dock_layer).convert("RGB")
# paste screen onto board with rounded mask
mask = Image.new("L", (TV_W, TV_H), 0)
ImageDraw.Draw(mask).rounded_rectangle((0, 0, TV_W - 1, TV_H - 1), radius=23, fill=255)
# tv shadow
shadow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
ImageDraw.Draw(shadow).rounded_rectangle((TV_X - 8, TV_Y + 10, TV_X + TV_W + 8, TV_Y + TV_H + 18), radius=36, fill=(0, 0, 0, 220))
shadow = shadow.filter(ImageFilter.GaussianBlur(28))
board = Image.alpha_composite(board.convert("RGBA"), shadow).convert("RGB")
d = ImageDraw.Draw(board, "RGBA")
# thin TV bezel
d.rounded_rectangle((TV_X - 12, TV_Y - 12, TV_X + TV_W + 12, TV_Y + TV_H + 12), radius=34, fill=(24, 31, 28, 255), outline=(70, 92, 82, 180), width=2)
board.paste(screen.convert("RGB"), (TV_X, TV_Y), mask)
d = ImageDraw.Draw(board, "RGBA")
# tiny TV stand indicator light and label below bezel
# re-add subtle outline over pasted screen edges
d.rounded_rectangle((TV_X, TV_Y, TV_X + TV_W - 1, TV_Y + TV_H - 1), radius=23, outline=(155, 230, 202, 28), width=1)

# ---------------- annotations beneath TV ----------------
cards = [
    ("01", "叠在画面底部，不改变 16:9 投送", "全宽底部渐变遮罩让视频自然过渡到深色；\nDock 距左右 28px、底边 20px，高约 122px。"),
    ("02", "与平板同一套 Dock 状态", "左侧四导航、中部实时遥测、右侧旋转/息屏/断开；\n示例焦点停在「应用」，青玉高亮同步出现在电视。"),
    ("03", "打开抽屉或任务时全屏接管", "Dock 之上再覆盖应用库/运行中；关闭后恢复实时 App 画面。\n第一屏首页不输出到电视。"),
]
card_y, card_w, card_h, gap = 1416, 616, 188, 24
start_x = TV_X
for i, (num, title, body) in enumerate(cards):
    x = start_x + i * (card_w + gap)
    d.rounded_rectangle((x, card_y, x + card_w, card_y + card_h), radius=22, fill=(18, 32, 28, 205), outline=(104, 163, 141, 48), width=1)
    d.rounded_rectangle((x + 24, card_y + 26, x + 78, card_y + 68), radius=13, fill=(74, 222, 168, 26), outline=(74, 222, 168, 82), width=1)
    d.text((x + 51, card_y + 47), num, font=font(21, True), fill=rgba(JADE_LIGHT), anchor="mm")
    d.text((x + 96, card_y + 47), title, font=font(24, True), fill=rgba("#EAF7F1"), anchor="lm")
    d.multiline_text((x + 26, card_y + 92), body, font=font(19), fill=rgba("#A7BDB4", 245), spacing=9)
d.text((TV_X, 1640), "概念稿  ·  示例画面为抽象占位  ·  实际数值、文案与高亮以运行状态为准", font=font(19), fill=rgba("#6F8D81", 238), anchor="lm")
d.text((TV_X + TV_W, 1640), "电视端 1920 × 1080  /  投送中显示", font=font(19), fill=rgba("#6F8D81", 238), anchor="rm")

board_rgb = board.convert("RGB")
full_path = os.path.join(OUT, "tv-dock-overlay-concept.png")
board_rgb.save(full_path, optimize=True)

# enlarged detail crop around the dock, padded slightly
crop = board_rgb.crop((TV_X + 8, TV_Y + 900, TV_X + TV_W - 8, TV_Y + TV_H))
detail = crop.resize((crop.width * 2, crop.height * 2), Image.Resampling.LANCZOS)
detail_path = os.path.join(OUT, "tv-dock-overlay-detail.png")
detail.save(detail_path, optimize=True)
print("saved", full_path, board_rgb.size, os.path.getsize(full_path))
print("saved", detail_path, detail.size, os.path.getsize(detail_path))
