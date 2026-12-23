#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Generate TV-side floating Dock (app overlay) UI concept boards. No runtime code."""
from PIL import Image, ImageDraw, ImageFont, ImageFilter
import math, os, random

ROOT = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(ROOT, "ui")
os.makedirs(OUT, exist_ok=True)

REG = r"C:\Windows\Fonts\msyh.ttc"
BOLD = r"C:\Windows\Fonts\msyhbd.ttc"


def font(size, bold=False):
    return ImageFont.truetype(BOLD if bold else REG, int(round(size)))


def rgba(h, a=255):
    if isinstance(h, (tuple, list)):
        return (h[0], h[1], h[2], a)
    h = h.lstrip("#")
    return (int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16), a)


JADE = (74, 222, 168)
JADE_LIGHT = "#8DF4D1"
JADE_SOFT = "#7BEBC2"
TEXT = "#F1F5F2"
DIM = "#94ADA3"
SOFT = "#DDE9E3"
INK = "#052017"


def vgrad(w, h, stops):
    """Vertical RGBA gradient. stops = [(t, (r,g,b[,a])), ...]"""
    img = Image.new("RGBA", (w, h))
    px = img.load()
    ss = []
    for t, c in stops:
        if len(c) == 3:
            c = (c[0], c[1], c[2], 255)
        ss.append((t, c))
    for y in range(h):
        t = y / max(1, h - 1)
        i = 0
        while i + 1 < len(ss) and t > ss[i + 1][0]:
            i += 1
        if i + 1 >= len(ss):
            c = ss[-1][1]
        else:
            t0, c0 = ss[i]
            t1, c1 = ss[i + 1]
            k = 0 if t1 == t0 else max(0.0, min(1.0, (t - t0) / (t1 - t0)))
            c = tuple(int(round(c0[j] + (c1[j] - c0[j]) * k)) for j in range(4))
        for x in range(w):
            px[x, y] = c
    return img


def radial_overlay(size, cx, cy, rx, ry, color, power=2.0):
    """Soft elliptical glow as RGBA layer."""
    w, h = size
    layer = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    px = layer.load()
    r, g, b, a = color
    x0, x1 = max(0, int(cx - rx)), min(w, int(cx + rx))
    y0, y1 = max(0, int(cy - ry)), min(h, int(cy + ry))
    for y in range(y0, y1):
        dy = (y - cy) / ry
        for x in range(x0, x1):
            dx = (x - cx) / rx
            d = dx * dx + dy * dy
            if d < 1.0:
                v = (1.0 - d) ** power
                px[x, y] = (r, g, b, int(a * v))
    return layer


def rounded_mask(w, h, radius):
    m = Image.new("L", (w, h), 0)
    ImageDraw.Draw(m).rounded_rectangle((0, 0, w - 1, h - 1), radius=radius, fill=255)
    return m


def paste_rounded(dst, src, xy, radius):
    w, h = src.size
    dst.paste(src.convert("RGB"), xy, rounded_mask(w, h, radius))


# ---------------- cinematic app scene 1920x1080 ----------------
def render_app_scene():
    W, H = 1920, 1080
    bg = vgrad(W, H, [
        (0.00, (5, 14, 24)),
        (0.22, (10, 32, 42)),
        (0.44, (28, 58, 60)),
        (0.58, (86, 67, 52)),
        (0.655, (196, 118, 62)),
        (0.70, (120, 74, 46)),
        (0.745, (24, 40, 42)),
        (0.82, (14, 32, 35)),
        (1.00, (6, 19, 23)),
    ])
    # big sunset glow
    bg = Image.alpha_composite(bg, radial_overlay((W, H), 1270, 720, 760, 430, (255, 168, 96, 150), 2.2))
    bg = Image.alpha_composite(bg, radial_overlay((W, H), 1270, 700, 300, 220, (255, 214, 150, 165), 1.9))
    bg = Image.alpha_composite(bg, radial_overlay((W, H), 320, 360, 720, 420, (22, 92, 88, 95), 2.0))
    # stars
    random.seed(29)
    stars = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    sd = ImageDraw.Draw(stars)
    for _ in range(90):
        px = random.randint(20, W - 20)
        py = random.randint(20, int(H * 0.55))
        r = random.choice([1, 1, 1, 2])
        a = random.randint(35, 140)
        sd.ellipse((px - r, py - r, px + r, py + r), fill=(220, 244, 238, a))
    bg = Image.alpha_composite(bg, stars)
    d = ImageDraw.Draw(bg, "RGBA")
    # sun
    d.ellipse((1270 - 46, 700 - 46, 1270 + 46, 700 + 46), fill=(255, 232, 188, 235))
    # distant ridges
    far = [(0, 690), (150, 636), (300, 668), (455, 600), (600, 660), (760, 628),
           (920, 688), (1090, 640), (1260, 668), (1430, 606), (1590, 666), (1750, 632),
           (1920, 684), (1920, 860), (0, 860)]
    d.polygon(far, fill=(20, 42, 44, 232))
    near = [(0, 752), (180, 702), (360, 738), (540, 684), (720, 748), (900, 706),
            (1080, 762), (1260, 718), (1440, 764), (1620, 708), (1800, 752), (1920, 724),
            (1920, 900), (0, 900)]
    d.polygon(near, fill=(8, 24, 27, 246))
    # water + warm reflection (keeps lower area bright enough to prove translucency)
    water = vgrad(W, H - 760, [
        (0.0, (42, 47, 40, 210)),
        (0.25, (94, 70, 48, 200)),
        (0.55, (40, 54, 48, 200)),
        (1.0, (9, 24, 27, 235)),
    ])
    bg.alpha_composite(water, (0, 760))
    refl = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    rd = ImageDraw.Draw(refl)
    random.seed(7)
    for i in range(120):
        yy = random.randint(765, H - 6)
        t = (yy - 760) / (H - 760)
        span = 40 + 150 * t
        xx = 1270 + random.randint(-int(span * 0.42), int(span * 0.42))
        ww = random.randint(18, 110) * (0.6 + t)
        a = random.randint(24, 118)
        col = (255, 184, 112, a) if random.random() < 0.72 else (126, 224, 206, int(a * 0.7))
        rd.rounded_rectangle((xx - ww / 2, yy, xx + ww / 2, yy + random.choice([2, 3, 4])), radius=2, fill=col)
    refl = refl.filter(ImageFilter.GaussianBlur(1.2))
    bg = Image.alpha_composite(bg, refl)
    d = ImageDraw.Draw(bg, "RGBA")
    # faint cinematic letterbox hints + player HUD
    hud = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    hd = ImageDraw.Draw(hud)
    hd.rounded_rectangle((54, 44, 300, 92), radius=16, fill=(4, 14, 16, 92), outline=(255, 255, 255, 28), width=1)
    hd.ellipse((74, 60, 90, 76), fill=(255, 110, 104, 230))
    hd.text((102, 68), "正在播放", font=font(19, True), fill=(236, 245, 241, 228), anchor="lm")
    hd.text((210, 68), "4K HDR · 60fps", font=font(17), fill=(190, 214, 205, 205), anchor="lm")
    hd.text((W - 58, 68), "正在播放  ·  00:42:17 / 01:58:06", font=font(18), fill=(230, 242, 237, 200), anchor="rm")
    # subtitle above dock
    sub = "这一刻，山风替你回答了所有问题。"
    sf = font(38, True)
    tw = hd.textlength(sub, font=sf)
    sx, sy = W / 2, 884
    hd.text((sx + 2, sy + 3), sub, font=sf, fill=(0, 0, 0, 165), anchor="mm")
    hd.text((sx, sy), sub, font=sf, fill=(247, 250, 247, 242), anchor="mm")
    bg = Image.alpha_composite(bg, hud)
    return bg


# ---------------- icons ----------------
def icon_back(d, cx, cy, col, s=1.0, w=3):
    d.line([(cx - 6 * s, cy - 10 * s), (cx - 17 * s, cy), (cx - 6 * s, cy + 10 * s)], fill=col, width=w, joint="curve")
    d.line([(cx - 16 * s, cy), (cx + 15 * s, cy), (cx + 15 * s, cy + 7 * s)], fill=col, width=w, joint="curve")


def icon_home(d, cx, cy, col, s=1.0, w=3):
    pts = [(cx, cy - 14 * s), (cx - 17 * s, cy), (cx - 11 * s, cy), (cx - 11 * s, cy + 13 * s),
           (cx - 3 * s, cy + 13 * s), (cx - 3 * s, cy + 4 * s), (cx + 4 * s, cy + 4 * s),
           (cx + 4 * s, cy + 13 * s), (cx + 11 * s, cy + 13 * s), (cx + 11 * s, cy), (cx + 17 * s, cy)]
    d.line(pts + [pts[0]], fill=col, width=w, joint="curve")


def icon_tasks(d, cx, cy, col, s=1.0, w=3):
    d.rounded_rectangle((cx - 17 * s, cy - 12 * s, cx + 5 * s, cy + 6 * s), radius=4, outline=col, width=w)
    d.rounded_rectangle((cx - 5 * s, cy - 4 * s, cx + 17 * s, cy + 14 * s), radius=4, outline=col, width=w)


def icon_apps(d, cx, cy, col, s=1.0):
    g = 6 * s
    for ox, oy in [(-10, -10), (3, -10), (-10, 3), (3, 3)]:
        d.rounded_rectangle((cx + ox * s, cy + oy * s, cx + ox * s + g, cy + oy * s + g), radius=2, fill=col)


def icon_rotate(d, cx, cy, col, s=1.0, w=3):
    d.arc((cx - 14 * s, cy - 14 * s, cx + 14 * s, cy + 14 * s), start=45, end=315, fill=col, width=w)
    d.line([(cx + 9 * s, cy - 15 * s), (cx + 15 * s, cy - 5 * s), (cx + 4 * s, cy - 4 * s)], fill=col, width=w, joint="curve")


def icon_sleep(layer, cx, cy, col, s=1.0):
    tmp = Image.new("RGBA", layer.size, (0, 0, 0, 0))
    td = ImageDraw.Draw(tmp)
    td.ellipse((cx - 14 * s, cy - 14 * s, cx + 14 * s, cy + 14 * s), fill=col)
    td.ellipse((cx - 5 * s, cy - 18 * s, cx + 23 * s, cy + 10 * s), fill=(0, 0, 0, 0))
    # cut only inside layer bounds using mask
    layer.alpha_composite(tmp)


def icon_exit(d, cx, cy, col, s=1.0, w=3):
    d.line([(cx - 4 * s, cy - 13 * s), (cx - 15 * s, cy - 13 * s), (cx - 15 * s, cy + 13 * s), (cx - 4 * s, cy + 13 * s)], fill=col, width=w, joint="curve")
    d.line([(cx - 8 * s, cy), (cx + 15 * s, cy)], fill=col, width=w)
    d.line([(cx + 7 * s, cy - 8 * s), (cx + 15 * s, cy), (cx + 7 * s, cy + 8 * s)], fill=col, width=w, joint="curve")


def icon_boost(d, cx, cy, col, s=1.0, w=3):
    d.line([(cx - 15 * s, cy - 4 * s), (cx - 8 * s, cy - 4 * s), (cx + 1 * s, cy - 12 * s), (cx + 1 * s, cy + 12 * s), (cx - 8 * s, cy + 4 * s), (cx - 15 * s, cy + 4 * s)], fill=col, width=w, joint="curve")
    d.arc((cx - 1 * s, cy - 7 * s, cx + 9 * s, cy + 7 * s), start=-55, end=55, fill=col, width=w)
    d.arc((cx + 3 * s, cy - 11 * s, cx + 16 * s, cy + 11 * s), start=-52, end=52, fill=col, width=w)


def icon_onlytv(d, cx, cy, col, s=1.0, w=3):
    d.rounded_rectangle((cx - 15 * s, cy - 12 * s, cx + 15 * s, cy + 7 * s), radius=3, outline=col, width=w)
    d.line([(cx - 6 * s, cy + 13 * s), (cx + 6 * s, cy + 13 * s)], fill=col, width=w)
    d.line([(cx, cy + 7 * s), (cx, cy + 13 * s)], fill=col, width=w)


def center_text(d, x, cy, txt, f, fill):
    d.text((x, cy), txt, font=f, fill=fill, anchor="mm")


# ---------------- dock in 1920 design coords ----------------
DX, DY, DW, DH = 28, 938, 1864, 122
BTN_TOP, BTN_H = 952, 94


def draw_dock(img, overlay=True, focus_idx=3, progress=0.62, with_countdown=True):
    """Draw dock directly over img (1920x1080). overlay=True => translucent in-app overlay."""
    W, H = img.size
    # local scrim: lighter for overlay so app stays clearly visible
    scrim = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    sp = ImageDraw.Draw(scrim)
    y_start = 840 if overlay else 760
    max_a = 90 if overlay else 236
    for yy in range(y_start, H):
        t = (yy - y_start) / (H - y_start)
        a = int(max_a * (t ** 1.55))
        sp.line((0, yy, W, yy), fill=(2, 9, 8, a))
    img.alpha_composite(scrim)

    # shadow/glow
    glow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    gd = ImageDraw.Draw(glow)
    gd.rounded_rectangle((DX, DY + 5, DX + DW, DY + DH + 5), radius=27, fill=(0, 0, 0, 190))
    gd.rounded_rectangle((DX - 2, DY - 2, DX + DW + 2, DY + DH + 2), radius=29, outline=(74, 222, 168, 52), width=3)
    glow = glow.filter(ImageFilter.GaussianBlur(11))
    img.alpha_composite(glow)

    layer = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer, "RGBA")
    rail_fill = (9, 21, 17, 184) if overlay else (11, 24, 20, 247)
    d.rounded_rectangle((DX, DY, DX + DW, DY + DH), radius=25, fill=rail_fill)
    # subtle glass edge
    d.rounded_rectangle((DX + 1, DY + 1, DX + DW - 1, DY + DH - 1), radius=24,
                        outline=(147, 244, 212, 72 if overlay else 58), width=1)
    d.line((DX + 34, DY + 2, DX + DW - 34, DY + 2), fill=(224, 255, 243, 46 if overlay else 28), width=1)
    # faint inner rail line
    d.rounded_rectangle((DX + 6, DY + 6, DX + DW - 6, DY + DH - 6), radius=21,
                        outline=(74, 222, 168, 22 if overlay else 14), width=1)

    labels = ["返回", "主页", "多任务", "应用"]
    kinds = ["back", "home", "tasks", "apps"]
    for i in range(4):
        x = 46 + i * 116
        box = (x, BTN_TOP, x + 108, BTN_TOP + BTN_H)
        cx, cy = x + 54, BTN_TOP + 34
        active = (focus_idx == i)
        if active:
            ag = Image.new("RGBA", (W, H), (0, 0, 0, 0))
            ad = ImageDraw.Draw(ag)
            ad.rounded_rectangle((x - 2, BTN_TOP - 2, x + 110, BTN_TOP + BTN_H + 2), radius=21, fill=(74, 222, 168, 95))
            ag = ag.filter(ImageFilter.GaussianBlur(9))
            layer.alpha_composite(ag)
            d = ImageDraw.Draw(layer, "RGBA")
            d.rounded_rectangle(box, radius=19, fill=(44, 196, 146, 255), outline=(160, 250, 221, 250), width=2)
            col = rgba("#042319", 255)
            txt = rgba("#032017", 255)
        else:
            d.rounded_rectangle(box, radius=19, fill=(228, 255, 245, 16 if overlay else 15),
                                outline=(228, 255, 245, 28), width=1)
            col = rgba("#E8F5EE", 245)
            txt = rgba("#DCECE4", 235)
        if kinds[i] == "back":
            icon_back(d, cx, cy, col, 1.0, 3)
        elif kinds[i] == "home":
            icon_home(d, cx, cy, col, 1.0, 3)
        elif kinds[i] == "tasks":
            icon_tasks(d, cx, cy, col, 1.0, 3)
        else:
            icon_apps(d, cx, cy, col, 1.0)
        center_text(d, x + 54, BTN_TOP + 76, labels[i], font(18, active), txt)

    # dividers
    d.line((530, DY + 24, 530, DY + DH - 24), fill=(190, 235, 214, 30), width=1)
    d.line((1320, DY + 24, 1320, DY + DH - 24), fill=(190, 235, 214, 30), width=1)

    def metric(x, label, value, color=TEXT, vsize=20, bar=None):
        d.text((x, DY + 31), label, font=font(14), fill=rgba("#8FA9A0", 238), anchor="lm")
        d.text((x, DY + 67), value, font=font(vsize, True), fill=rgba(color), anchor="lm")
        if bar is not None:
            frac, bc = bar
            by = DY + 89
            bw = 68
            d.rounded_rectangle((x, by, x + bw, by + 4), radius=2, fill=(220, 255, 240, 24))
            d.rounded_rectangle((x, by, x + max(4, int(bw * frac)), by + 4), radius=2, fill=rgba(bc, 238))

    metric(548, "输出", "3840 × 2160 · 60Hz", TEXT, 16.5)
    metric(738, "帧率", "60.0 fps", JADE_LIGHT, 19)
    metric(832, "渲染", "3.8 ms", TEXT, 19, bar=(0.23, JADE))
    metric(930, "GPU", "12%", TEXT, 19, bar=(0.12, "#7DB7E8"))
    metric(1022, "CPU", "19%", TEXT, 19, bar=(0.19, "#F2B866"))
    metric(1114, "内存", "6.9 / 10.9 GB", SOFT, 14.5)
    # bypass pill switch (read-only / clickable in dock)
    d.text((1228, DY + 31), "旁路充电", font=font(13.5), fill=rgba("#8FA9A0", 238), anchor="lm")
    px0, py0, pw, ph = 1228, DY + 52, 48, 26
    d.rounded_rectangle((px0, py0, px0 + pw, py0 + ph), radius=13, fill=(255, 255, 255, 22),
                        outline=(255, 255, 255, 54), width=1)
    d.ellipse((px0 + 5, py0 + 5, px0 + 21, py0 + 21), fill=(150, 170, 160, 235))
    d.text((px0 + pw + 7, DY + 65), "未开启", font=font(14), fill=rgba("#C2D1C9", 228), anchor="lm")

    # right actions (match current TV dock order/layout)
    def action(x, wdt, label, kind, idx, warm=False):
        nonlocal d
        box = (x, BTN_TOP, x + wdt, BTN_TOP + BTN_H)
        cx, cy = x + wdt // 2, BTN_TOP + 34
        active = (focus_idx == idx)
        if warm:
            fill = (255, 122, 118, 24)
            outline = (255, 155, 149, 46)
            col = rgba("#FFB0A9", 245)
            txt = rgba("#FFC8C3", 240)
        else:
            fill = (228, 255, 245, 16)
            outline = (228, 255, 245, 28)
            col = rgba("#E8F5EE", 242)
            txt = rgba("#DCECE4", 235)
        if active:
            ag = Image.new("RGBA", (W, H), (0, 0, 0, 0))
            ad = ImageDraw.Draw(ag)
            ad.rounded_rectangle((x - 2, BTN_TOP - 2, x + wdt + 2, BTN_TOP + BTN_H + 2), radius=21, fill=(74, 222, 168, 95))
            ag = ag.filter(ImageFilter.GaussianBlur(9))
            layer.alpha_composite(ag)
            d2 = ImageDraw.Draw(layer, "RGBA")
            d2.rounded_rectangle(box, radius=19, fill=(44, 196, 146, 255), outline=(160, 250, 221, 250), width=2)
            col = rgba("#042319", 255)
            txt = rgba("#032017", 255)
        else:
            d.rounded_rectangle(box, radius=19, fill=fill, outline=outline, width=1)
        if kind == "rotate":
            icon_rotate(d, cx, cy, col, 1.0, 3)
        elif kind == "sleep":
            # draw crescent manually using an isolated layer so it can't erase the dock behind
            tmp = Image.new("RGBA", (W, H), (0, 0, 0, 0))
            td = ImageDraw.Draw(tmp)
            td.ellipse((cx - 14, cy - 14, cx + 14, cy + 14), fill=col)
            # erase shifted disc only from this temp layer
            erase = Image.new("RGBA", (W, H), (0, 0, 0, 0))
            ImageDraw.Draw(erase).ellipse((cx - 5, cy - 18, cx + 23, cy + 10), fill=(255, 255, 255, 255))
            tm = Image.new("L", (W, H), 255)
            tm.paste(0, mask=erase.split()[3])
            tmp.putalpha(Image.composite(tmp.split()[3], Image.new("L", (W, H), 0), tm))
            layer.alpha_composite(tmp)
            d = ImageDraw.Draw(layer, "RGBA")
        elif kind == "exit":
            icon_exit(d, cx, cy, col, 1.0, 3)
        elif kind == "boost":
            icon_boost(d, cx, cy, col, 1.0, 3)
        elif kind == "onlytv":
            icon_onlytv(d, cx, cy, col, 1.0, 3)
        center_text(d, cx, BTN_TOP + 76, label, font(18, active), txt)

    action(1336, 100, "声音增强", "boost", 4)
    action(1446, 100, "仅电视", "onlytv", 5)
    action(1556, 94, "翻转界面", "rotate", 6)
    action(1660, 98, "立即息屏", "sleep", 7)
    action(1768, 106, "断开", "exit", 8, warm=True)

    # focus ring (same as CastChrome drawTvRemoteFocus)
    tr = [
        (46, 952, 108, 94), (162, 952, 108, 94), (278, 952, 108, 94), (394, 952, 108, 94),
        (1336, 952, 100, 94), (1446, 952, 100, 94), (1556, 952, 94, 94),
        (1660, 952, 98, 94), (1768, 952, 106, 94),
    ]
    if 0 <= focus_idx < len(tr):
        x, y, w, h = tr[focus_idx]
        accent = (255, 122, 118) if focus_idx == 8 else JADE
        rg = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        rd = ImageDraw.Draw(rg)
        rd.rounded_rectangle((x - 7, y - 7, x + w + 7, y + h + 7), radius=26, outline=accent + (105,), width=8)
        rg = rg.filter(ImageFilter.GaussianBlur(7))
        layer.alpha_composite(rg)
        d = ImageDraw.Draw(layer, "RGBA")
        d.rounded_rectangle((x - 5, y - 5, x + w + 5, y + h + 5), radius=24, outline=(234, 255, 246, 255), width=3)

    # 3s auto-hide hairline (inside bottom edge)
    if overlay and with_countdown:
        hx0, hx1, hy = DX + 36, DX + DW - 36, DY + DH - 5
        d.rounded_rectangle((hx0, hy - 1, hx1, hy + 1), radius=1, fill=(255, 255, 255, 26))
        fill_w = max(12, int((hx1 - hx0) * progress))
        d.rounded_rectangle((hx0, hy - 1, hx0 + fill_w, hy + 1), radius=1, fill=(74, 222, 168, 205))
        # tiny clock mark at left end? keep pure hairline, add annotation outside
    img.alpha_composite(layer)


# ---------------- desktop scene 1920x1080 ----------------
def render_desktop_scene():
    W, H = 1920, 1080
    bg = vgrad(W, H, [(0.0, (14, 29, 24)), (0.5, (9, 20, 17)), (1.0, (7, 16, 14))])
    bg = Image.alpha_composite(bg, radial_overlay((W, H), 140, 40, 860, 560, (74, 222, 168, 60), 2.0))
    bg = Image.alpha_composite(bg, radial_overlay((W, H), 1860, 960, 780, 520, (125, 183, 232, 40), 2.0))
    d = ImageDraw.Draw(bg, "RGBA")
    # brand
    mark = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    md = ImageDraw.Draw(mark)
    md.rounded_rectangle((60, 40, 98, 78), radius=12, fill=(74, 222, 168, 245))
    # cast glyph
    md.line([(72, 66), (72, 56), (86, 56), (86, 66), (80, 66), (80, 62)], fill=(5, 32, 23, 255), width=2)
    bg.alpha_composite(mark)
    d = ImageDraw.Draw(bg, "RGBA")
    d.text((109, 57), "Y700 扩展桌面", font=font(24, True), fill=(243, 248, 245, 250), anchor="lm")
    d.text((109, 82), "虚拟屏 3840×2160 · 60Hz", font=font(15), fill=(128, 151, 140, 245), anchor="lm")
    # top right pills
    d.rounded_rectangle((1610, 40, 1750, 82), radius=14, fill=(9, 17, 14, 172), outline=(255, 255, 255, 28), width=1)
    d.text((1680, 61), "已固定 4 个", font=font(19), fill=(168, 190, 179, 245), anchor="mm")
    d.rounded_rectangle((1770, 40, 1884, 82), radius=14, fill=(255, 255, 255, 20), outline=(255, 255, 255, 36), width=1)
    d.text((1827, 61), "整理首页", font=font(19), fill=(220, 235, 227, 245), anchor="mm")
    # clock
    d.text((64, 130), "16:43", font=font(168, True), fill=(245, 249, 246, 252))
    d.text((68, 334), "12月22日 · 星期二 · 下午", font=font(30), fill=(168, 189, 178, 245))
    d.text((68, 382), "虚拟屏已连接 · 平板触控直接操作", font=font(20), fill=(111, 139, 126, 245))
    # tiles
    tiles = [
        ("哔哩哔哩HD", "#FB5C95", "#E5367A", "b"),
        ("视界 MPV", "#2F9BFF", "#1A61E2", "▶"),
        ("网易爆米花", "#FFC04A", "#F15A29", "爆"),
        ("视界 MPV TV", "#52D6C6", "#4E67D8", "TV"),
    ]
    tw, th, gap, top = 220, 220, 28, 440
    total = len(tiles) * tw + (len(tiles) - 1) * gap
    x0 = (W - total) / 2
    for i, (label, c1, c2, glyph) in enumerate(tiles):
        x = x0 + i * (tw + gap)
        tile = vgrad(tw, th, [(0.0, rgba(c1)), (1.0, rgba(c2))]).convert("RGBA")
        bg.alpha_composite(tile, (int(x), top))
        d = ImageDraw.Draw(bg, "RGBA")
        d.rounded_rectangle((x, top, x + tw, top + th), radius=34, outline=(255, 255, 255, 42), width=1)
        # icon plate
        d.rounded_rectangle((x + 62, top + 32, x + 158, top + 128), radius=22, fill=(255, 255, 255, 238))
        d.text((x + tw / 2, top + 80), glyph, font=font(40, True), fill=rgba(c2, 255), anchor="mm")
        d.text((x + tw / 2, top + 180), label, font=font(24, True), fill=(240, 246, 242, 250), anchor="mm")
        if i == 0:
            d.rounded_rectangle((x - 6, top - 6, x + tw + 6, top + th + 6), radius=40,
                                outline=(234, 255, 246, 245), width=3)
    draw_dock(bg, overlay=False, focus_idx=-1, with_countdown=False)
    return bg


# ---------------- board 1: concept ----------------
def build_concept():
    W, H = 2560, 1700
    board = vgrad(W, H, [(0, (6, 15, 13)), (1, (11, 20, 18))])
    board = Image.alpha_composite(board, radial_overlay((W, H), 350, 170, 520, 240, (12, 44, 34, 190), 2.0))
    board = Image.alpha_composite(board, radial_overlay((W, H), 2220, 150, 560, 260, (10, 34, 31, 190), 2.0))
    board = Image.alpha_composite(board, radial_overlay((W, H), 1400, 1690, 900, 160, (10, 26, 23, 190), 2.0))
    d = ImageDraw.Draw(board, "RGBA")
    d.text((320, 63), "Y700 扩展投送  /  TV OVERLAY v1", font=font(21, True), fill=rgba(JADE, 238))
    d.text((320, 103), "电视端悬浮 Dock：App 内长按主页呼出", font=font(52, True), fill=rgba(TEXT))
    d.text((2238, 128), "投送期间叠在 App 画面上  ·  半透明不遮挡  ·  3 秒无操作自动隐藏", font=font(25), fill=rgba(DIM), anchor="ra")

    screen = render_app_scene()
    draw_dock(screen, overlay=True, focus_idx=3, progress=0.62, with_countdown=True)

    TV_X, TV_Y, TV_W, TV_H = 320, 210, 1920, 1080
    shadow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    ImageDraw.Draw(shadow).rounded_rectangle((TV_X - 8, TV_Y + 10, TV_X + TV_W + 8, TV_Y + TV_H + 18), radius=36, fill=(0, 0, 0, 220))
    shadow = shadow.filter(ImageFilter.GaussianBlur(28))
    board = Image.alpha_composite(board, shadow)
    d = ImageDraw.Draw(board, "RGBA")
    d.rounded_rectangle((TV_X - 12, TV_Y - 12, TV_X + TV_W + 12, TV_Y + TV_H + 12), radius=34, fill=(24, 31, 28, 255), outline=(70, 92, 82, 180), width=2)
    paste_rounded(board, screen, (TV_X, TV_Y), 23)
    d = ImageDraw.Draw(board, "RGBA")
    d.rounded_rectangle((TV_X, TV_Y, TV_X + TV_W - 1, TV_Y + TV_H - 1), radius=23, outline=(155, 230, 202, 30), width=1)

    # cards
    cards = [
        ("01", "显隐规则：桌面常驻，App 内按需呼出",
         "进入投送停在桌面 → 底部 Dock 常驻；\n启动 App → Dock 整条隐藏，只留 16:9 画面；\nApp 内长按主页 ≥600ms → Dock 半透明浮现，焦点落在 Dock。"),
        ("02", "交互与计时：与底座 Dock 同一套状态",
         "共用底栏焦点/按压/遥测/开关，左右选、OK 执行；\n任何 Dock 操作重置 3 秒计时；Back 仅收起，\n打开抽屉/任务/退出确认时自动让位。"),
        ("03", "App 画面完全不变，只存在于电视覆盖层",
         "不写入虚拟屏、不进 Mirror 视频帧、不重排/不暂停/不缩放；\n静态画面与动态视频都照常，平板预览底栏也不遮挡视频区。"),
    ]
    card_y, card_w, card_h, gap = 1392, 616, 214, 24
    for i, (num, title, body) in enumerate(cards):
        x = TV_X + i * (card_w + gap)
        d.rounded_rectangle((x, card_y, x + card_w, card_y + card_h), radius=22,
                            fill=(18, 32, 28, 210), outline=(104, 163, 141, 50), width=1)
        d.rounded_rectangle((x + 24, card_y + 24, x + 78, card_y + 66), radius=13,
                            fill=(74, 222, 168, 26), outline=(74, 222, 168, 86), width=1)
        d.text((x + 51, card_y + 45), num, font=font(21, True), fill=rgba(JADE_LIGHT), anchor="mm")
        d.text((x + 94, card_y + 45), title, font=font(22, True), fill=rgba("#EAF7F1"), anchor="lm")
        d.multiline_text((x + 26, card_y + 88), body, font=font(18), fill=rgba("#A7BDB4", 248), spacing=9)
    d.text((TV_X, 1650), "UI 概念稿  ·  示例画面为抽象占位  ·  实际数值、文案与高亮以运行状态为准", font=font(19), fill=rgba("#6F8D81", 238), anchor="lm")
    d.text((TV_X + TV_W, 1650), "电视端 1920 × 1080  /  投送中显示", font=font(19), fill=rgba("#6F8D81", 238), anchor="rm")

    out = board.convert("RGB")
    p1_path = os.path.join(OUT, "tv-app-dock-v1.png")
    out.save(p1_path, optimize=True)
    # detail crop around dock (2x)
    crop = out.crop((TV_X + 8, TV_Y + 908, TV_X + TV_W - 8, TV_Y + TV_H))
    detail = crop.resize((crop.width * 2, crop.height * 2), Image.Resampling.LANCZOS)
    p2_path = os.path.join(OUT, "tv-app-dock-v1-detail.png")
    detail.save(p2_path, optimize=True)
    print("saved", p1_path, out.size, os.path.getsize(p1_path))
    print("saved", p2_path, detail.size, os.path.getsize(p2_path))


# ---------------- board 2: three states ----------------
def build_states():
    W, H = 2560, 900
    board = vgrad(W, H, [(0, (6, 15, 13)), (1, (11, 20, 18))])
    board = Image.alpha_composite(board, radial_overlay((W, H), 260, 120, 520, 240, (12, 44, 34, 180), 2.0))
    board = Image.alpha_composite(board, radial_overlay((W, H), 2300, 100, 520, 220, (10, 34, 31, 180), 2.0))
    d = ImageDraw.Draw(board, "RGBA")
    d.text((120, 55), "Y700 扩展投送  /  TV DOCK STATES v1", font=font(20, True), fill=rgba(JADE, 235))
    d.text((120, 92), "三态流转：桌面常驻  →  App 内隐藏  →  长按主页浮出", font=font(44, True), fill=rgba(TEXT))
    d.text((2440, 112), "同一套 Dock / 同一份状态 / 遥控自动唤起", font=font(23), fill=rgba(DIM), anchor="ra")

    # state scenes at 1920x1080 then downscale to 720x405
    s_desktop = render_desktop_scene()
    s_app = render_app_scene()
    s_over = render_app_scene()
    draw_dock(s_over, overlay=True, focus_idx=3, progress=0.72, with_countdown=True)
    scenes = [s_desktop, s_app, s_over]
    SW, SH = 704, 396
    xs = [96, 924, 1752]
    top = 196
    titles = [
        ("① 桌面态 · Dock 常驻", "投送后停在桌面：底部 Dock 常驻，可遥控在磁贴与 Dock 间切换", False),
        ("② App 前台 · Dock 隐藏", "启动 App 后 Dock 整条收起，16:9 画面满屏；短按主页仍回桌面", False),
        ("③ App 内长按主页 · Dock 浮出", "焦点立即落在 Dock（默认「应用」），3 秒无操作或 Back 自动收起", True),
    ]
    for i, sc in enumerate(scenes):
        thumb = sc.resize((SW, SH), Image.Resampling.LANCZOS)
        # bezel / shadow
        shadow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        ImageDraw.Draw(shadow).rounded_rectangle((xs[i] - 5, top + 4, xs[i] + SW + 5, top + SH + 10), radius=18, fill=(0, 0, 0, 210))
        shadow = shadow.filter(ImageFilter.GaussianBlur(16))
        board = Image.alpha_composite(board, shadow)
        d = ImageDraw.Draw(board, "RGBA")
        d.rounded_rectangle((xs[i] - 5, top - 5, xs[i] + SW + 5, top + SH + 5), radius=16, fill=(22, 29, 26, 255), outline=(74, 96, 86, 190), width=1)
        paste_rounded(board, thumb, (xs[i], top), 11)
        d = ImageDraw.Draw(board, "RGBA")
        d.rounded_rectangle((xs[i], top, xs[i] + SW - 1, top + SH - 1), radius=11, outline=(160, 232, 205, 30), width=1)
        # caption
        title, body, hi = titles[i]
        ty = top + SH + 36
        d.text((xs[i] + 2, ty), title, font=font(25, True), fill=rgba(JADE_LIGHT if hi else "#EDF7F2"))
        d.text((xs[i] + 2, ty + 38), body, font=font(16.5), fill=rgba("#9FB7AD", 245))

    # arrows between frames
    def arrow(x1, x2, y, label, sub):
        d.line((x1 + 6, y, x2 - 6, y), fill=(74, 222, 168, 135), width=2)
        d.polygon([(x2 - 6, y - 7), (x2 + 4, y), (x2 - 6, y + 7)], fill=(74, 222, 168, 190))
        d.text(((x1 + x2) / 2, y - 26), label, font=font(17, True), fill=(210, 244, 232, 240), anchor="mm")
        d.text(((x1 + x2) / 2, y + 28), sub, font=font(14), fill=rgba("#8FA99E", 230), anchor="mm")

    arrow(xs[0] + SW + 10, xs[1] - 4, top + SH // 2, "启动 App", "Dock 隐藏")
    arrow(xs[1] + SW + 10, xs[2] - 4, top + SH // 2, "长按主页", "≥ 600ms")
    # return annotations under third frame
    d.text((xs[2] + 2, top + SH + 112), "隐藏后：遥控路由回到 App / 指针；指针模式同时恢复指针位置与抓取状态", font=font(16), fill=rgba("#7F9C90", 235))

    # bottom summary pills
    pills = ["桌面：常驻", "App：隐藏", "长按主页：浮出 + 焦点落 Dock", "3 秒无操作：自动隐藏", "Back：仅收起", "App 画面：不暂停 / 不重排 / 不写入虚拟屏"]
    px = 96
    py = 812
    for txt in pills:
        w = int(d.textlength(txt, font=font(18)) + 36)
        d.rounded_rectangle((px, py, px + w, py + 40), radius=20, fill=(14, 30, 25, 205), outline=(74, 222, 168, 70), width=1)
        d.text((px + w / 2, py + 20), txt, font=font(18), fill=(196, 230, 216, 240), anchor="mm")
        px += w + 14

    out = board.convert("RGB")
    p = os.path.join(OUT, "tv-app-dock-v1-states.png")
    out.save(p, optimize=True)
    print("saved", p, out.size, os.path.getsize(p))


if __name__ == "__main__":
    build_concept()
    build_states()
