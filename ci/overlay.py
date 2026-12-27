import subprocess, re, json, time, sys, os, zlib, struct
OUT = sys.argv[1]; os.makedirs(OUT, exist_ok=True)
P = "com.refview.app"
log = open(OUT + "/log.txt", "w")
def say(*a):
    print(*a, flush=True); print(*a, file=log, flush=True)
def adb(*a, data=None):
    r = subprocess.run(["adb", *a], input=data, capture_output=True)
    return r.stdout.decode(errors="replace") + r.stderr.decode(errors="replace")
def sh(c): return adb("shell", c)
def png(w, h):
    raw = b"".join(b"\0" + b"".join(bytes((x * 255 // w, y * 255 // h, 160)) for x in range(w)) for y in range(h))
    ch = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d))
    return b"\x89PNG\r\n\x1a\n" + ch(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + ch(b"IDAT", zlib.compress(raw)) + ch(b"IEND", b"")
n = 0
def state(name):
    global n
    time.sleep(4); n += 1
    with open(f"{OUT}/{n:02d}-{name}.png", "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
    wins = []
    for b in re.split(r"\n  Window #", sh("dumpsys window windows")):
        if P not in b.split("\n")[0] or "APPLICATION_OVERLAY" not in b: continue
        f = re.search(r"\bframe=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", b)
        a = re.search(r"alpha=([\d.]+)", b.split("Requested")[0])
        wins.append(dict(frame=tuple(map(int, f.groups())) if f else None, alpha=float(a.group(1)) if a else 1.0,
                         passthrough="NOT_TOUCHABLE" in b, view=re.search(r"mViewVisibility=(\S+)", b).group(1)))
    say(f"[{n:02d} {name}]")
    for w in wins: say("    ", w)
    return wins
def tap(x, y): say(f"  tap {x},{y}"); sh(f"input tap {int(x)} {int(y)}")
def tap_text(t):
    for _ in range(5):
        sh("uiautomator dump /sdcard/u.xml"); x = sh("cat /sdcard/u.xml")
        m = re.search(rf'text="{t}"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x)
        if m:
            a, b, c, d = map(int, m.groups()); tap((a + c) / 2, (b + d) / 2); return
        time.sleep(2)
    say("  NOT FOUND", t, x[:600])
def panel(ws): return max((w for w in ws if w["frame"]), key=lambda w: (w["frame"][2]-w["frame"][0])*(w["frame"][3]-w["frame"][1]))
def bubble(ws): return min((w for w in ws if w["frame"]), key=lambda w: (w["frame"][2]-w["frame"][0])*(w["frame"][3]-w["frame"][1]))
def mid(w): a, b, c, d = w["frame"]; return (a + c) / 2, (b + d) / 2
fails = []
def check(ok, what):
    say(("PASS " if ok else "FAIL ") + what)
    if not ok: fails.append(what)

den = int(re.findall(r"\d+", sh("wm density"))[-1]) / 160
say("android", sh("getprop ro.build.version.release").strip(), sh("wm size").strip(), "density", den)
def head(ws, i):  # i-th header button from the right: close, minimise, edit, lock, opacity, grey
    a, b, c, d = panel(ws)["frame"]; return c - den * (36 * i + 18), b + den * 20

say(adb("install", "-r", "app/build/outputs/apk/debug/app-debug.apk").strip())
sh(f"appops set --uid {P} SYSTEM_ALERT_WINDOW allow")
sh(f"run-as {P} mkdir -p files/images")
open("/tmp/a", "wb").write(png(600, 400))
board = dict(version=1, items=[dict(id="a", file="a", w=600, h=400, x=0, y=0, scale=1, rotation=0, flip=False, gray=False)])
open("/tmp/b", "w").write(json.dumps(board))
for f, to in (("/tmp/a", "images/a"), ("/tmp/b", "board.json")):
    adb("push", f, "/data/local/tmp/x"); sh("chmod 644 /data/local/tmp/x"); say(sh(f"run-as {P} cp /data/local/tmp/x files/{to}").strip())
sh("settings put global hide_error_dialogs 1"); sh("logcat -c"); time.sleep(45)
sh("input keyevent HOME"); time.sleep(5)
start = f"am start -n {P}/.MainActivity"
sh(start); time.sleep(8); state("editor")
tap_text("Float"); ws = state("floating"); check(len(ws) == 1 and ws[0]["alpha"] == 1, "window opens solid")
def area(ws, y0, y1):
    from PIL import Image
    im = Image.open(sorted(__import__("glob").glob(f"{OUT}/{n:02d}-*.png"))[0]).convert("RGB"); a, b, c, d = panel(ws)["frame"]
    return [im.getpixel((x, int(b + den * y))) for x in range(int(c - den * 170), int(c - 20), 7) for y in range(y0, y1, 3)]
def diff(p, q): return sum(abs(i - j) for a, b in zip(p, q) for i, j in zip(a, b)) / len(p) / 3
solid_board, solid_bar = area(ws, 50, 290), area(ws, 10, 32); last = 0
for want in (0.75, 0.5, 0.3, 1.0):
    tap(*head(ws, 4)); ws = state(f"opacity-{want}")
    now, bar = diff(solid_board, area(ws, 50, 290)), diff(solid_bar, area(ws, 10, 32))
    say("   board changed", round(now, 1), "bar changed", round(bar, 1))
    check((now > last + 1) if want < 1 else now < 1, f"opacity {want}: images fade"); check(bar < 2, "   buttons stay solid"); last = now
tap(*head(ws, 3)); ws = state("locked"); check(len(ws) == 2 and panel(ws)["passthrough"], "lock shows bubble, touches pass through")
if len(ws) == 2: tap(*mid(bubble(ws)))
ws = state("unlocked"); check(len(ws) == 1 and not panel(ws)["passthrough"] and panel(ws)["alpha"] == 1, "bubble unlocks")
tap(*head(ws, 4)); ws = state("opacity-after-unlock"); check(diff(solid_board, area(ws, 50, 290)) > 1, "opacity works after unlock")
for _ in range(3): tap(*head(ws, 4)); time.sleep(2)
ws = state("solid"); tap(*head(ws, 3)); ws = state("locked-again")
sh(start); time.sleep(2); ws = state("editor-while-locked")
tap_text("Float"); ws = state("float-again"); check(len(ws) == 1 and not panel(ws)["passthrough"], "Float again unlocks")
tap(*head(ws, 1)); ws = state("minimised"); tap(*mid(bubble([w for w in ws if w["view"] == "0x0"] or ws)))
ws = state("restored"); check(len(ws) == 1 and ws[0]["view"] == "0x0", "minimise and restore")
def colourful(name):
    from PIL import Image
    im = Image.open(f"{OUT}/{n:02d}-{name}.png").convert("RGB"); a, b, c, d = panel(ws)["frame"]
    px = [im.getpixel((x, y)) for x in range(a + 40, c - 40, 25) for y in range(int(b + den * 50), d - 40, 25)]
    return max(max(p) - min(p) for p in px)
tap(*head(ws, 5)); ws = state("grey"); check(colourful("grey") < 12, "grey view removes colour")
tap(*head(ws, 5)); ws = state("colour"); check(colourful("colour") > 100, "grey view turns off")
crash = sh("logcat -d -b crash"); check(P not in crash, "no crash"); say(crash[-3000:])
say("RESULT", "all passed" if not fails else fails)
