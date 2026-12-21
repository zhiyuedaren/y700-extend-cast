#!/usr/bin/env python
"""用平板 root screencap 当眼睛：截取内屏(d0)/外接(tv)/虚拟屏(vd)并缩放为 jpg。
用法: python tools/eyes.py [d0] [tv] [vd:<sfid>] [--raw]
不带参数默认 d0 tv。输出到 tmp/shots/。
"""
import subprocess, sys, os, re, io

ADB = r"D:\dev\tools\android-sdk\platform-tools\adb.exe"
SERIAL = "192.168.124.9:5555"
OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "tmp", "shots")


def sh(cmd):
    r = subprocess.run([ADB, "-s", SERIAL, "shell", cmd], capture_output=True)
    return r.stdout.decode("utf-8", "replace")


def display_ids():
    out = sh("su 0 -c 'dumpsys SurfaceFlinger --display-id'")
    res = {}
    for line in out.splitlines():
        m = re.match(r"Display (\d+) \(HWC display (\d+)\): .*displayName=\"(.*)\"", line)
        if m:
            sfid, hwc, name = m.group(1), int(m.group(2)), m.group(3)
            res[hwc] = (sfid, name)
    return res


def capture(sfid, name):
    os.makedirs(OUT, exist_ok=True)
    subprocess.run([ADB, "-s", SERIAL, "shell", "su 0 -c 'screencap -p -d %s /data/local/tmp/_eye.png'" % sfid], capture_output=True)
    raw = subprocess.run([ADB, "-s", SERIAL, "exec-out", "cat /data/local/tmp/_eye.png"], capture_output=True)
    data = raw.stdout
    if len(data) < 1000:
        print("capture failed", name, data[:200])
        return None
    from PIL import Image
    im = Image.open(io.BytesIO(data)).convert("RGB")
    w, h = im.size
    if w > 1280:
        im = im.resize((1280, int(h * 1280 / w)), Image.LANCZOS)
    path = os.path.join(OUT, name + ".jpg")
    im.save(path, quality=88)
    print("saved", path, im.size, "src", w, "x", h)
    return path


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    if not args:
        args = ["d0", "tv"]
    ids = display_ids()
    for a in args:
        if a == "d0":
            sfid = ids.get(0, (None, ""))[0]
            if sfid:
                capture(sfid, "d0")
        elif a == "tv":
            sfid = None
            for hwc, (s, n) in ids.items():
                if hwc != 0 and n:
                    sfid, nm = s, n
            if sfid:
                capture(sfid, "tv")
            else:
                print("no external display")
        elif a.startswith("vd"):
            m = re.search(r"(\d{15,})", a)
            if m and m.group(1) in [v[0] for v in ids.values()]:
                capture(m.group(1), "vd")
            else:
                # 取非内屏/非已成名的 display
                known = {ids[0][0]}
                cand = None
                for hwc, (s, n) in ids.items():
                    if hwc == 0:
                        continue
                    if n and "Mi TV" in n:
                        continue
                    cand = s
                if cand:
                    capture(cand, "vd")
                else:
                    print("no vd display; ids=", ids)


if __name__ == "__main__":
    main()
