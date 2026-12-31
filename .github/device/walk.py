#!/usr/bin/env python3
"""walk.py <walk>...   uses the app on a running emulator the way people do and keeps pictures and window dumps in out/.

update   the released version, a notebook with ink in it, the new version over it, its news, the ink
tour     the places of the new version, a line that becomes a shape
paper    a PDF as paper
start    only the new version: start, a notebook, ink (for other versions of Android)
opens    both versions installed afresh: does the library open
films    films of the news, each on its own, with the memory they need; films=korb,menues says which; with the word released in the released version
dots     dotted paper
welcome  the welcome of somebody new, with a finger: the opening, every page of the setup, the way into the app, the tour
wpen     the same with a pen, in the dark, and the page of the tour pulled up
wbreak   the welcome is ended in the middle by the system and by force, and once without animations
wagain   the welcome from the page for debugging, over an app that is in use
look     a word beside update: the news lead into the welcome, and back leads out of it
half     a word beside them: a quarter of the pixels, for ink that moves slowly here; phone: a phone that stands

Things are found by what is written on them, never by fixed places. The log ends with one line per check.
"""
import os, re, subprocess, sys, time, traceback
import xml.etree.ElementTree as ET

APP = "de.finnbusse.betternotes"
OUT = "out"
os.makedirs(OUT, exist_ok=True)
began = time.time()
checks = []
count = 0


def say(*what):
    print(f"[{time.time() - began:6.1f}]", *what, flush=True)


def check(name, ok, detail=""):
    checks.append((bool(ok), name, detail))
    say("OK  " if ok else "FAIL", name, detail)
    return ok


def adb(*args, timeout=90):
    try:
        r = subprocess.run(["adb", *args], capture_output=True, timeout=timeout)
        return (r.stdout + r.stderr).decode("utf-8", "replace")
    except subprocess.TimeoutExpired:
        say("adb did not answer:", args[:3])
        return ""


def sh(command, timeout=90):
    return adb("shell", command, timeout=timeout)


SDK = int(sh("getprop ro.build.version.sdk").strip() or 0)


def shot(name):
    global count
    count += 1
    name = f"{count:03d}-{name}"
    try:
        png = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout
        open(f"{OUT}/{name}.png", "wb").write(png)
        say("shot", name)
    except subprocess.TimeoutExpired:
        say("no shot", name)
    return f"{OUT}/{name}.png"


def keep_log():
    """Writes the log of the system and the memory that is used while the walk goes on: an emulator that ends takes both along."""
    subprocess.Popen(["adb", "logcat", "-v", "threadtime"], stdout=open(f"{OUT}/log-live.txt", "wb"), stderr=subprocess.DEVNULL)
    subprocess.Popen(["bash", "-c", "while sleep 3; do echo \"$(date +%T) $(free -m | awk '/Mem/{print $3,$7}') "
                      "$(ps -eo rss,comm | awk '/qemu/{print int($1/1024)}' | tr '\\n' ' ')\"; done"], stdout=open(f"{OUT}/memory.txt", "wb"))


def memory(where):
    """What the app uses and how it draws, for places that are heavy."""
    said = sh(f"dumpsys meminfo {APP} | grep -E 'TOTAL|Graphics|Native Heap|GL mtrack|EGL'; dumpsys gfxinfo {APP} | grep -E 'Total frames|Janky|percentile|Total GPU|MB'")
    open(f"{OUT}/memory-{where}.txt", "w").write(said)


class Node:
    def __init__(self, e):
        self.text, self.desc, self.kind = e.get("text") or "", e.get("content-desc") or "", e.get("class") or ""
        self.app = e.get("package") or ""
        self.on = "true" in (e.get("checked"), e.get("selected"))
        self.l, self.t, self.r, self.b = map(int, re.findall(r"-?\d+", e.get("bounds")))
        self.x, self.y = (self.l + self.r) // 2, (self.t + self.b) // 2

    def __repr__(self):
        return f"{self.text!r}/{self.desc!r} [{self.l},{self.t} {self.r},{self.b}]"


def dump(keep=None, tries=4):
    for _ in range(tries):
        said = sh("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; cat /sdcard/ui.xml", timeout=40)
        at = said.find("<?xml")
        if at >= 0:
            try:
                root = ET.fromstring(said[at:].strip())
            except ET.ParseError:
                continue
            if keep:
                open(f"{OUT}/{keep}.xml", "w").write(said[at:])
            return [Node(e) for e in root.iter("node")]
        time.sleep(1)
    return []


def matches(node, what):
    return any(re.fullmatch(what, s.strip(), re.S) for s in (node.text, node.desc) if s)


def find(what, wait=12, last=False, inside=None):
    """The node whose text or description is [what], a regular expression for the whole of it."""
    end = time.time() + wait
    while True:
        nodes = [n for n in dump() if n.r > n.l and n.b > n.t]
        hit = [n for n in nodes if matches(n, what) and (inside is None or inside(n))]
        if hit:
            return hit[-1 if last else 0]
        watch()
        if time.time() > end:
            return None


def tap(what, wait=12, last=False, settle=1.0, inside=None):
    node = find(what, wait, last, inside)
    if node is None:
        shot("missing-" + re.sub(r"\W+", "-", what)[:30])
        dump(f"{count:03d}-missing")
        raise LookupError(f"nothing says {what!r}")
    say("tap", node)
    sh(f"input tap {node.x} {node.y}")
    time.sleep(settle)
    return node


pressed = {}


def watch():
    """Closes what the system lays over the app, and says so when that was because the app did not answer. True when there was something."""
    focus = sh("dumpsys window | grep -E 'mCurrentFocus'")
    if "Application Not Responding" not in focus and "Application Error" not in focus:
        return False
    window = focus.strip()
    pressed[window] = pressed.get(window, 0) + 1
    if pressed[window] == 1:
        shot("system-window")
        check("no window of the system over the app", APP not in focus, window)
    nodes = dump()
    # Closing only when waiting does not help: without its bars and its lock screen the system leaves the picture black.
    names = ("Warten|Wait", "App schließen|Close app")
    for name in names if pressed[window] <= 2 else names[::-1]:
        for n in nodes:
            if re.fullmatch(name, n.text):
                sh(f"input tap {n.x} {n.y}")
                time.sleep(1)
                return True
    return True


def settle():
    """Until the system has been quiet for a quarter of a minute: it starts slowly on a busy machine."""
    quiet = 0
    for _ in range(60):
        load = float((sh("cat /proc/loadavg").split() or ["9"])[0])
        quiet = 0 if watch() or load > 4 else quiet + 1
        if quiet == 5:
            break
        time.sleep(3)
    say("load", load)


W, H = 2560, 1600
# px of a dp
D = 1.5


def window():
    """The size of the screen, or another one for this run."""
    global W, H, D
    size = {(True, False): "1280x800; wm density 120", (False, True): "1080x2340; wm density 420", (True, True): "540x1170; wm density 210"}.get(("half" in sys.argv, "phone" in sys.argv))
    if size:
        sh(f"wm size {size}")
    time.sleep(3)
    W, H = map(int, re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1])
    D = int(re.findall(r"\d+", sh("wm density"))[-1]) / 160
    if "phone" not in sys.argv and W < H:
        W, H = H, W
    say("window", W, H, D)


def start(wait=6):
    say(sh(f"am start -W -n {APP}/.MainActivity -a android.intent.action.MAIN -c android.intent.category.LAUNCHER").strip().replace("\n", " | "))
    time.sleep(wait)
    # Not while the app is still coming up: its first picture is almost empty as well.
    for n in range(4 if wait >= 5 else 0):
        picture = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout
        full = not picture or len(picture) > 25000 * W * H / 4096000
        if n and (full or n == 3):
            check("the screen shows something after the start", full, f"it was empty, and {n} times off and on again")
        if full or n == 3:
            break
        sh("input keyevent SLEEP; sleep 2; input keyevent WAKEUP; sleep 1; wm dismiss-keyguard")
        time.sleep(5)


def alive(where):
    crash = sh("logcat -b crash -d")
    open(f"{OUT}/crash-{re.sub(r'[^a-z0-9]+', '-', where.lower())}.txt", "w").write(crash)
    pid = sh(f"pidof {APP}").strip()
    ours = [line for line in crash.splitlines() if APP in line or "betternotes" in line.lower()]
    check(f"{where}: runs and has not crashed", re.fullmatch(r"[\d ]+", pid) and not ours, f"pid {pid or 'none'}" + (" " + " / ".join(ours[:3]) if ours else ""))


def pen(points, hold=0.0, tool="stylus", between=None, lift=True, rest=0.0):
    """One stroke through [points]; it rests [rest] seconds at its beginning and [hold] seconds at its end."""
    say(f"{tool} stroke, {len(points)} points, hold {hold}")
    if SDK >= 31:
        x, y = points[0]
        c = [f"input {tool} motionevent DOWN {x} {y}"] + ([f"sleep {rest}"] if rest else []) + [f"input {tool} motionevent MOVE {a} {b}" for a, b in points[1:]]
        if hold:
            c.append(f"sleep {hold}")
        sh("; ".join(c), timeout=120)
        if between:
            between()
        if lift:
            sh(f"input {tool} motionevent UP {points[-1][0]} {points[-1][1]}")
    else:
        for a, b in zip(points, points[1:]):
            sh(f"input {tool} swipe {a[0]} {a[1]} {b[0]} {b[1]} 200")
    time.sleep(0.3)


def line(x0, y0, x1, y1, n=14, wobble=0):
    return [(round(x0 + (x1 - x0) * i / n), round(y0 + (y1 - y0) * i / n + (wobble if i % 4 == 2 else -wobble if i % 4 == 0 and 0 < i < n else 0))) for i in range(n + 1)]


LETTERS = {
    "H": [[(0, 0), (0, 10)], [(0, 5), (6, 5)], [(6, 0), (6, 10)]],
    "a": [[(5, 5), (2, 4), (0, 7), (2, 10), (5, 8), (5, 5), (5, 10)]],
    "l": [[(1, 0), (1, 9), (2, 10)]],
    "o": [[(3, 4), (0, 6), (1, 10), (4, 10), (5, 6), (3, 4)]],
}


def written(word, x, y, size, tool):
    """The same as [write] without a pause between the strokes, as somebody writes a word."""
    c = []
    for letter in word:
        for stroke in LETTERS[letter]:
            at = [(round(x + size * a), round(y + size * b)) for a, b in stroke]
            c += [f"input {tool} motionevent {'MOVE' if i else 'DOWN'} {a} {b}" for i, (a, b) in enumerate(at)] + [f"input {tool} motionevent UP {at[-1][0]} {at[-1][1]}"]
        x += size * 8
    sh("; ".join(c), timeout=120)


def write(word, x, y, size=12):
    for letter in word:
        for stroke in LETTERS[letter]:
            pts = []
            for (ax, ay), (bx, by) in zip(stroke, stroke[1:]):
                pts += [(round(x + size * (ax + (bx - ax) * i / 3)), round(y + size * (ay + (by - ay) * i / 3))) for i in range(3)]
            pts.append((round(x + size * stroke[-1][0]), round(y + size * stroke[-1][1])))
            pen(pts)
        x += size * 8


def name_it(name):
    if SDK == 28:
        return say("the suggested name stays: on this Android no window is read while a cursor blinks")
    field = next((n for n in dump() if n.kind.endswith("EditText")), None)
    if field is None:
        return say("no field for a name")
    sh(f"input tap {field.x} {field.y}")
    time.sleep(0.8)
    if SDK >= 31:
        sh("input keycombination 113 29")
    else:
        sh("input keyevent 123; for i in 1 2 3 4 5 6 7 8 9 10 11 12; do input keyevent 67; done")
    sh(f"input text {name}")
    time.sleep(0.8)


def chosen(nodes, what):
    """Whether the choice that is called [what] is the one that is on: it says so itself or the field around its name."""
    return any(matches(n, what) and any(f.on and f.l <= n.x < f.r and f.t <= n.y < f.b and f.r - f.l < 600 for f in nodes) for n in nodes)


def new_notebook(name, before_create=None):
    find("Neues Heft|Neu erstellen", 40)
    nodes = dump()
    if any(matches(n, "Neues Heft") for n in nodes):
        tap("Neues Heft")
    else:
        tap("Neu erstellen")
        tap("Heft", last=True)
    find("Erstellen")
    name_it(name)
    if before_create:
        before_create()
    tap("Erstellen", settle=4)
    # The bar of the launcher sometimes lies over the button and takes the tap.
    if find("Zeichenfläche", 3) is None and find("Erstellen", 1):
        tap("Erstellen", settle=4)


def back_to_library():
    tap("Zurück", settle=3)


def in_library(wait=20):
    return find("Einstellungen|Navigation öffnen", wait)


def data(name):
    """What lies in the folder of the app, where the machine lets one look."""
    open(f"{OUT}/{name}.txt", "w").write(sh(f"ls -lR /data/data/{APP}/files /data/data/{APP}/databases /data/data/{APP}/no_backup"))


# -- the walks -----------------------------------------------------------------------------------


RED = "Farbe #D9483B"
PULL = "Zieh die Tinte nach oben"


def raw():
    """The colours of the screen: asks for the pixel at x, y. While the ink of the opening moves there is no window dump, so its places are looked for."""
    got = subprocess.run(["adb", "exec-out", "screencap"], capture_output=True, timeout=60).stdout
    if len(got) < 16:
        return lambda x, y: (0, 0, 0)
    w, h = int.from_bytes(got[:4], "little"), int.from_bytes(got[4:8], "little")
    first = len(got) - w * h * 4

    def at(x, y):
        o = first + (min(max(round(y), 0), h - 1) * w + min(max(round(x), 0), w - 1)) * 4
        return tuple(got[o:o + 3])

    return at


def is_ink(c):
    return c[2] - c[0] > 25 and c[0] < 110


def opening_there(wait):
    """The ink lies at the bottom and says that one should pull it."""
    end = time.time() + wait
    while True:
        at = raw()
        if is_ink(at(W / 2, H * .955)) and not is_ink(at(W / 2, H * .1)):
            if any(min(at(W / 2 + x * 2, y)) > 190 for y in range(round(H * .82), round(H * .95), 3) for x in range(round(-50 * D), round(50 * D), 2)):
                return True
        if time.time() > end:
            return False
        time.sleep(1)


def button_there(wait):
    """The middle of the light button on the ink of the opening, how far down it is; None when there is none."""
    end = time.time() + wait
    while True:
        at = raw()
        x, y, run = W / 2 - 80 * D, round(H * .98), 0
        while y > H * .7:
            if min(at(x, y)) > 215:
                run += 1
            elif run:
                break
            y -= 1
        # Ink above it and below it: the paper is light as well.
        if 40 * D < run < 75 * D and is_ink(at(x, y - 6 * D)) and is_ink(at(x, y + run + 8 * D)):
            time.sleep(1.5)
            return round(y + run / 2)
        if time.time() > end:
            return None
        time.sleep(1)


def press_button(y, below=0, settle=1.0):
    say("tap the button of the opening at", y + below)
    sh(f"input tap {W // 2} {round(y + below)}")
    time.sleep(settle)


def install_new():
    say(adb("install", "-r", "new.apk", timeout=300).strip())


def pull_ink(tries=3):
    """Pulls the ink up until the drop is free: the finger stays up there, for a machine that draws slowly. Says where the button is then."""
    y = round(H * .93)
    for n in range(tries):
        if SDK >= 31:
            pen(line(W // 2, y, W // 2, round(H * .3), 12), hold=3 + 4 * n, tool="touchscreen")
        else:
            sh(f"input touchscreen swipe {W // 2} {y} {W // 2} {round(H * .3)} {5000 + 4000 * n}")
        button = button_there(100)
        if button:
            return button
    return None


def greeted():
    """Somebody new meets the welcome first. The shortest way past it is the one of whoever has notebooks already."""
    for _ in range(12):
        if opening_there(4):
            break
        if any(matches(n, "Neues Heft|Neu erstellen|Einstellungen|Navigation öffnen") for n in dump(tries=1)):
            return
    shot("welcome")
    button = pull_ink()
    shot("welcome-pulled")
    if not check("the ink of the welcome can be pulled up", button):
        raise LookupError("not past the welcome")
    press_button(button, 56 * D, settle=4)
    check("past the welcome: the settings where notebooks are brought back", find(r"Backup & Daten(?s:.*)", 60))
    shot("welcome-past")
    tap("Start", settle=3)


def no_welcome(where):
    nodes = dump()
    seen = [n for n in nodes if matches(n, PULL + "|Los geht.s|Ich habe schon Hefte|Wie heißt du.*")]
    check(f"no welcome {where}", nodes and not seen and not opening_there(0), str(seen or ""))
# Whether the update goes through the news to their end; otherwise it leaves them at the first step.
THROUGH = "through" in sys.argv


def update():
    say(adb("install", "-r", "old.apk", timeout=300).strip())
    start(8)
    shot("old-first-start")
    dump("old-first-start")
    new_notebook("Physik")
    shot("old-notebook-empty")
    write("Hallo", 1000, 520)
    pen(line(1000, 760, 1500, 760, wobble=5))
    tap(RED, settle=1)
    pen(line(1000, 800, 1400, 860))
    time.sleep(1.5)
    shot("old-notebook-ink")
    check("the old version: the red pen is on", chosen(dump("old-notebook-ink"), RED))
    back_to_library()
    in_library()
    tap("Einstellungen", settle=2)
    for page, what in (("Darstellung", "Dunkel"), ("Stift & Eingabe", "Lasso")):
        # Until 1.4 all of them were on one page.
        if find(what, 2) is None:
            settings_page(page)
        tap(what, settle=2)
        shot(f"old-settings-{what.lower()}")
        check(f"the old version: {what} is on", chosen(dump(f"old-settings-{what.lower()}"), what))
    tap("Start", settle=2)
    time.sleep(2)
    shot("old-library")
    alive("the old version")
    data("data-old")
    sh("input keyevent HOME")
    time.sleep(2)

    before = sh(f"dumpsys package {APP} | grep versionName").strip().split("=")[-1]
    say(adb("install", "-r", "new.apk", timeout=300).strip())
    version = sh(f"dumpsys package {APP} | grep versionName").strip()
    number = version.split("=")[-1]
    check("the new version is installed", number and number != before, f"{before} -> {number}")
    start(0)
    seen = find(r"Neu in .*|Neuerungen", 45, inside=lambda n: n.app == APP)
    shot("new-after-update")
    nodes = dump("new-after-update")
    check("the news come by themselves after the update", any(matches(n, "Neu in " + re.escape(number.removesuffix(".0")) + r"(\.0)?") for n in nodes), str(seen))
    no_welcome("after the update")
    alive("after the update")
    for step in range(8):
        time.sleep(2.5)
        shot(f"news-{step + 1}-a")
        time.sleep(3)
        shot(f"news-{step + 1}-b")
        nodes = dump(f"news-{step + 1}")
        done = next((n for n in nodes if matches(n, "Fertig")), None)
        # The last steps are films, which this emulator does not survive (see films): away before them.
        away = next((n for n in nodes if matches(n, "Überspringen")), None) if not THROUGH else None
        done = done or away
        # Some have one picture only, and a way into what they show.
        go = done or next((n for n in nodes if matches(n, "Weiter")), None)
        if go is None and "look" in sys.argv:
            look_at_it()
            break
        if go is None:
            go = done = next((n for n in nodes if matches(n, "Schließen")), None)
        if go is None:
            break
        sh(f"input tap {go.x} {go.y}")
        if done:
            break
    time.sleep(2)
    shot("new-library")
    nodes = dump("new-library")
    check("the news are closed", nodes and not any(matches(n, r"Neu in .*|Überspringen") for n in nodes))
    check("the notebook is still there", any("Physik" in n.text + n.desc for n in nodes))
    no_welcome("behind the news")
    tap(".*Physik.*", settle=4)
    shot("new-notebook-ink")
    check("the red pen is still on", chosen(dump("new-notebook-ink"), RED))
    alive("the old notebook open")
    write("Ha", 1000, 960)
    time.sleep(1)
    shot("new-notebook-more-ink")
    back_to_library()
    time.sleep(4)
    data("data-new")

    for again in ("first", "second"):
        sh(f"am force-stop {APP}")
        time.sleep(1)
        start(0)
        came = find(r"Neu in .*", 22)
        check(f"no news at the {again} start after that", came is None, str(came or ""))
        no_welcome(f"at the {again} start after that")
    shot("new-restart")
    tap(".*Physik.*", settle=4)
    shot("new-restart-notebook")
    alive("after two restarts")
    back_to_library()
    in_library()
    tap("Einstellungen", settle=2)
    shot("new-settings")
    settings_page("Darstellung")
    check("Dunkel is still on", chosen(dump("new-settings-look"), "Dunkel"))
    settings_page("Stift & Eingabe")
    check("Lasso is still on", chosen(dump("new-settings-pen"), "Lasso"))


def look_at_it():
    """The news of 1.6 lead into the welcome, over an app that is in use; back leads out of it."""
    film = record("look")
    tap("Ansehen", settle=0)
    several("look", 5)
    check("the news lead into the welcome", opening_there(100))
    time.sleep(2)
    shot("look-opening")
    button = pull_ink()
    check("the welcome from the news: the ink is pulled", button)
    shot("look-claim")
    if button:
        press_button(button)
        page("look-name", "Wie heißt du.*")
        # At the full size of a tablet the window is seldom at rest for long enough to be read.
        tap("Ohne Namen weiter", 200, settle=1)
        page("look-look", "Hell oder dunkel.*")
        tap(said("Hell"), 200, settle=2)
    back_out("look")
    recorded(film)


def tour():
    install_new()
    sh(f"am force-stop {APP}")
    start(6)
    greeted()
    in_library()
    shot("library-start")
    dump("library-start")
    part(tour_shapes, tour_menus, tour_settings, tour_notes)


def tour_shapes():
    def look():
        shot("new-notebook")
        dump("new-notebook")
        tap("Papier anpassen|Anpassen", settle=2)
        shot("paper-adjust")
        dump("paper-adjust")
        tap("Kariert")
        shot("paper-adjust-squared")
        tap("Zurück", last=True, settle=1.5)
        shot("new-notebook-squared")

    new_notebook("Formen", look)
    shot("notebook")
    dump("notebook")
    pen(line(950, 520, 1500, 640, wobble=6), hold=1.2, between=lambda: shot("line-held"))
    time.sleep(1)
    shot("line-lifted")
    box = line(950, 780, 1300, 785, 8, 4) + line(1300, 785, 1296, 1050, 8) + line(1296, 1050, 948, 1046, 8, 4) + line(948, 1046, 950, 786, 8)
    pen(box, hold=1.2, between=lambda: shot("box-held"))
    time.sleep(1)
    shot("box-lifted")
    sh("input tap 1225 580")
    time.sleep(1.5)
    shot("line-tapped")
    dump("line-tapped")
    alive("shapes")
    sh("input tap 1700 1300")
    time.sleep(1)
    sh("input tap 1120 783")
    time.sleep(1.5)
    shot("box-tapped")
    dump("box-tapped")
    sh("input tap 1700 1300")
    time.sleep(1)


def tour_menus():
    tap("Mehr", settle=1.5)
    shot("notebook-menu")
    dump("notebook-menu")
    tap("Seiten anpassen", settle=1.5)
    shot("notebook-menu-adjust")
    dump("notebook-menu-adjust")
    sh("input keyevent BACK")
    time.sleep(1)
    if find("Seiten anpassen", 2):
        sh("input keyevent BACK")
        time.sleep(1)
    tap("Stift", settle=1)
    if not find("Stift anpassen", 3):
        tap("Stift", settle=1)
    shot("pen-menu")
    dump("pen-menu")
    sh("input keyevent BACK")
    time.sleep(1)
    tap("Seiten", settle=2.5)
    shot("page-overview")
    dump("page-overview")
    sh("input keyevent BACK")
    time.sleep(1.5)
    if find("Neu erstellen|Neues Heft", 1) is None:
        back_to_library()
    alive("menus")


def settings_page(name):
    """A page of the settings by its point in the menu: the name stands there with what applies now below it."""
    tap(re.escape(name) + "(?s:\\n.*)?", settle=1.5)


def tour_settings():
    in_library()
    tap("Einstellungen", settle=2)
    shot("settings")
    dump("settings")
    for name in ("Stift & Eingabe", "Papier", "Handschrift", "Darstellung", "Backup & Daten", "Neuerungen"):
        settings_page(name)
        shot("settings-" + re.sub(r"\W+", "-", name.lower()))
    shot("news-list")
    dump("news-list")
    # Three that one tries and two films: a picture while the hand shows it, and one after trying.
    for name in ("Formen, die einrasten", "Formen antippen und ändern", "Papier anpassen") + (("Aufgeräumte Menüs", "PDF als Papier") if THROUGH else ()):
        tap(re.escape(name) + "(?s:.*)", settle=1.5)
        key = re.sub(r"\W+", "-", name.lower())
        shot(f"film-{key}-1")
        time.sleep(2.5)
        shot(f"film-{key}-2")
        time.sleep(3)
        shot(f"film-{key}-3")
        memory(f"film-{key}")
        if name == "Formen, die einrasten":
            stage(key)
        dump(f"film-{key}")
        tap("Schließen", settle=1.5)
    alive("news in the settings")


def stage(key):
    """Draws a round on the picture of the open window: the picture has no text, it lies left of the words or above them."""
    from math import cos, pi, sin
    nodes = dump()
    close = next(n for n in nodes if matches(n, "Schließen"))
    head = next(n for n in nodes if matches(n, r"Neu in .*"))
    words = [n for n in nodes if n.app == APP and (n.text or n.desc)]
    window = max((n for n in nodes if n.app == APP and n.r - n.l < 2400), key=lambda n: (n.r - n.l) * (n.b - n.t))
    say("window", window, "words begin at", head, close)
    beside = head.l > window.l + 300
    r, b = (head.l, window.b) if beside else (window.r, head.t)
    x, y = (window.l + r) // 2, (window.t + b) // 2
    radius = min(r - window.l, b - window.t) * 0.24
    time.sleep(3)
    pts = [(round(x + radius * cos(a * 2 * pi / 28 - 1.5) * 1.05), round(y + radius * sin(a * 2 * pi / 28 - 1.5))) for a in range(30)]
    pen(pts, hold=1.0, tool="touchscreen", between=lambda: shot(f"try-{key}-held"))
    time.sleep(1)
    shot(f"try-{key}-lifted")


def tour_notes():
    sh(f"am force-stop {APP}")
    start(6)
    in_library()
    tap("Notizen", settle=2)
    shot("notes")
    dump("notes")
    tap("Sortieren und mehr|Mehr", settle=1.5)
    shot("notes-menu")
    dump("notes-menu")
    sh("input keyevent BACK")
    alive("notes")


def paper():
    install_new()
    start(6)
    greeted()
    os.makedirs("papers", exist_ok=True)
    subprocess.run([sys.executable, os.path.join(os.path.dirname(os.path.abspath(__file__)), "papers.py"), "papers"], check=True)
    for name in ("Briefpapier", "Querformat", "Gedreht"):
        adb("push", f"papers/{name}.pdf", f"/sdcard/Download/{name}.pdf")
    sh("content call --uri content://media --method scan_volume --arg external_primary")
    part(lambda: letter("Briefpapier"), lambda: letter("Querformat"), lambda: letter("Gedreht"))


def letter(name):
    sh(f"am force-stop {APP}")
    start(5)
    in_library()
    key = name.lower()

    def choose():
        tap("Papier anpassen|Anpassen", settle=2)
        if find("PDF als Papier", 3) is None:
            sh("input swipe 1400 1100 1400 700 400")
        tap("PDF als Papier", settle=4)
        shot(f"pdf-{key}-picker")
        dump(f"pdf-{key}-picker")
        tap(rf"{name}\.pdf", wait=10, settle=5)
        shot(f"pdf-{key}-adjust")
        dump(f"pdf-{key}-adjust")
        tap("Zurück", last=True, settle=1.5)
        shot(f"pdf-{key}-sheet")

    new_notebook(name, choose)
    shot(f"pdf-{key}-notebook")
    dump(f"pdf-{key}-notebook")
    write("Hallo", 1000, 700)
    pen(line(1000, 900, 1500, 900, wobble=5))
    time.sleep(2)
    shot(f"pdf-{key}-ink")
    tap("Seiten", settle=3)
    shot(f"pdf-{key}-overview")
    dump(f"pdf-{key}-overview")
    if name == "Briefpapier":
        tap("Seite hinzufügen|Neue Seite", settle=2.5)
        shot(f"pdf-{key}-added")
        tap("Leere Seite", settle=4)
        shot(f"pdf-{key}-second")
        nodes = dump(f"pdf-{key}-second")
        check("there are two pages", any(matches(n, r"\d / 2") for n in nodes))
        tap("Als Raster anzeigen", settle=3)
        shot(f"pdf-{key}-grid")
        dump(f"pdf-{key}-grid")
        tap("Seite 2", settle=3)
        sh("input keyevent BACK")
        time.sleep(2)
        shot(f"pdf-{key}-after-grid")
        dump(f"pdf-{key}-after-grid")
        if find("Seite hinzufügen", 2):
            sh("input keyevent BACK")
            time.sleep(2)
        shot(f"pdf-{key}-second-page")
        write("Ha", 1000, 900)
        time.sleep(1.5)
        shot(f"pdf-{key}-second-ink")
    else:
        sh("input keyevent BACK")
    time.sleep(1.5)
    if find("Neu erstellen|Neues Heft", 1) is None:
        back_to_library()
    time.sleep(3)
    shot(f"pdf-{key}-library")
    dump(f"pdf-{key}-library")
    sh(f"am force-stop {APP}")
    start(6)
    in_library()
    shot(f"pdf-{key}-library-restart")
    tap(rf".*{name}.*", settle=4)
    shot(f"pdf-{key}-notebook-restart")
    alive(f"PDF as paper, {name}")
    back_to_library()


def whole_strokes():
    """The lines above are many short swipes on an old Android. One long swipe has to be one line without a gap."""
    for y, ms in ((1000, 800), (1080, 1500), (1160, 3000)):
        sh(f"input touchscreen swipe 1000 {y} 1900 {y} {ms}")
        time.sleep(1)
    at = raw()
    for y, ms in ((1000, 800), (1080, 1500), (1160, 3000)):
        ink = [any(sum(at(x, y + d)) < 240 for d in range(-12, 13, 2)) for x in range(1000, 1901)]
        drawn = [i for i, there in enumerate(ink) if there]
        gaps = sum(not there for there in ink[drawn[0]:drawn[-1]]) if drawn else -1
        check(f"one stroke of {ms} ms is whole", drawn and gaps == 0 and drawn[-1] > 700, f"from {1000 + drawn[0]} to {1000 + drawn[-1]}, {gaps} px of gaps" if drawn else "no ink")
    shot("ink-whole")


def begin():
    install_new()
    start(8)
    greeted()
    shot("start")
    dump("start")
    new_notebook("Physik")
    # Fingers draw until a pen was seen; older versions of the command cannot say that it is one.
    shot("notebook")
    tool = "stylus" if SDK >= 31 else "touchscreen"
    pen(line(1000, 600, 1500, 640, wobble=5), tool=tool)
    pen(line(1000, 700, 1400, 860), tool=tool)
    time.sleep(1.5)
    shot("ink")
    alive("a notebook with ink")
    if SDK < 31:
        whole_strokes()
    back_to_library()
    time.sleep(3)
    shot("library")
    sh(f"am force-stop {APP}")
    start(6)
    shot("library-restart")
    tap(r".*Physik|Heft( \d+)?", settle=4)
    shot("ink-restart")
    alive("after a restart")


def opens():
    """Whether the library opens at all, in the released version and in the new one, each installed afresh."""
    for name in ("old", "new"):
        adb("uninstall", APP)
        say(adb("install", "-r", f"{name}.apk", timeout=300).strip())
        start(8)
        greeted()
        shot(f"opens-{name}")
        check(f"{name}: the library opens", find("Neues Heft|Neu erstellen", 8) is not None, "Android API " + str(SDK))


# What the news call each film.
FILMS = {
    "einrasten": "Formen, die einrasten", "aendern": "Formen antippen und ändern", "anpassen": "Papier anpassen",
    "pdfpapier": "PDF als Papier", "menues": "Aufgeräumte Menüs", "neuerungen": "Alle Neuerungen",
    "kritzeln": "Durchkritzeln löscht", "einkreisen": "Einkreisen wählt aus", "auswahl": "Auswahl auf andere Seiten",
    "ecken": "Formen an den Ecken ziehen", "regler": "Regler für Buchstaben", "tastatur": "Formeltastatur",
    "kurve": "Mit dem Finger auf der Kurve", "wieder": "Graphen wieder öffnen", "tabs": "Tabs neben das Heft ziehen",
    "geodreieck": "Geodreieck", "koordinaten": "Koordinatensystem", "platz": "Platz schaffen",
    "teilen": "Ins Heft teilen", "marker": "Textmarker auf der Zeile", "widget": "Dein Heft als Widget",
    "schnell": "Schnellzugriff", "karte": "Hefte wachsen aus der Karte", "zwei": "Zwei Hefte nebeneinander",
    "staende": "Frühere Stände", "korb": "Papierkorb für Seiten", "kopie": "Kopie auf diesem Gerät",
    "lesbar": "Tinte bleibt lesbar", "pin": "Hefte anpinnen", "ziehen": "Ziehen für eine neue Seite",
    "seiten": "Seiten neben dem Heft", "scannen": "Arbeitsblätter scannen", "goodnotes": "Aus GoodNotes importieren",
    "server": "Backup auf dem Schulserver", "ordner": "In Ordner ziehen", "bleistift": "Bleistift",
    "seitentext": "Seitentext", "inhalt": "Inhalt von PDFs", "lesen": "Lesemodus",
    "sichern": "Backup in einen Ordner", "schreiben": "Schreiben mit dem Stift", "halten": "Halten für Form",
    "pdf": "PDFs beschriften", "aufnahmen": "Aufnahmen", "whiteboard": "Whiteboard",
    "suche": "Suche",
}


def films():
    """Films of the news, each on its own and for 50 seconds. "films=korb,pdfpapier" says which."""
    old = "released" in sys.argv
    say(adb("install", "-r", "old.apk" if old else "new.apk", timeout=300).strip())
    asked = next((w.split("=")[1].split(",") for w in sys.argv if w.startswith("films=")), None)
    for key in asked or (["auswahl", "ecken", "einkreisen"] if old else ["pdfpapier", "menues", "auswahl"]):
        sh(f"am force-stop {APP}")
        start(5)
        greeted()
        in_library()
        tap("Einstellungen", settle=2)
        settings_page("Neuerungen")
        # The whole field has to be on the screen, not only its first line.
        for _ in range(20):
            node = find(re.escape(FILMS[key]), 1, inside=lambda n: n.l > 420 and 190 < n.y < 1480)
            if node:
                break
            sh("input swipe 1600 1200 1600 760 500")
            time.sleep(1)
        if not node:
            check(f"film {key}: found in the list", False)
            continue
        say("film", key, node)
        sh(f"input tap {node.x} {node.y}")
        began = time.time()
        n = 0
        while time.time() - began < 50:
            time.sleep(3)
            n += 1
            shot(f"only-{key}-{n:02d}")
            if n == 3:
                memory(f"only-{key}")
        if adb("get-state").strip() != "device":
            check(f"film {key}: the emulator is still there", False)
            break
        alive(f"film {key}")


def dots():
    """Dotted paper: the tile, the page near and far, the panel of the pages."""
    install_new()
    sh(f"am force-stop {APP}")
    start(6)
    greeted()

    def look():
        tap("Punktiert", settle=1.5)
        shot("dots-sheet")

    new_notebook("Punkte", look)
    shot("dots-page")
    write("Ha", 1000, 560)
    tap("Seiten", settle=3)
    shot("dots-panel")
    alive("dotted paper")


# -- the welcome of somebody new -----------------------------------------------------------------


def said(name):
    """An answer by its name: the sentence below it is in the same node once it is chosen."""
    return re.escape(name) + r"(?s:[\n,.].*)?"


def record(name):
    """A film of the screen for at most three minutes, until [recorded]."""
    w, h = (W // 2, H // 2) if W > 1300 else (W, H)
    say("film of", name)
    return name, subprocess.Popen(["adb", "shell", f"screenrecord --size {w // 2 * 2}x{h // 2 * 2} --bit-rate 8000000 --time-limit 180 /sdcard/{name}.mp4"])


def recorded(film):
    name, process = film
    sh("pkill -INT screenrecord")
    try:
        process.wait(30)
    except subprocess.TimeoutExpired:
        process.kill()
    time.sleep(1)
    adb("pull", f"/sdcard/{name}.mp4", f"{OUT}/film-{name}.mp4")
    sh(f"rm -f /sdcard/{name}.mp4")


def frames(name=None):
    """Without a [name] the counting begins; with one it says how long the frames took since then."""
    if name is None:
        return sh(f"dumpsys gfxinfo {APP} reset > /dev/null")
    all_of_it = sh(f"dumpsys gfxinfo {APP} framestats")
    open(f"{OUT}/frames-{name}.txt", "w").write(all_of_it)
    say(f"frames {name}:", " | ".join(l.strip() for l in all_of_it.splitlines() if re.match(r"\s*(Total frames|Janky frames:|\d+th (gpu )?percentile|Number Missed)", l)))


def several(name, n, pause=0.0):
    for i in range(n):
        shot(f"{name}-{i + 1}")
        time.sleep(pause)


def fresh():
    adb("uninstall", APP)
    say(adb("install", "new.apk", timeout=300).strip())


def opening(name, film=True):
    """From the first picture to the button under the claim, with a finger that pulls the ink slowly."""
    film = record(f"{name}-opening") if film else None
    start(0)
    several(f"{name}-opening", 3)
    there = opening_there(100)
    check(f"{name}: the opening asks to pull the ink", there)
    time.sleep(2)
    shot(f"{name}-opening-rests")
    if not there:
        raise LookupError("no opening")
    frames()
    x, y, top = W // 2, round(H * .93), round(H * .3)
    # The ink stands 210 dp high and the drop tears off 150 dp above that.
    half = round(H - 330 * D)
    pen(line(x, y, x + round(10 * D), half, 14), tool="touchscreen", lift=False)
    several(f"{name}-pulled", 3)
    sh("; ".join(f"input touchscreen motionevent MOVE {a} {b}" for a, b in line(x, half, x - round(20 * D), top, 10)))
    several(f"{name}-pulled-further", 3)
    sh(f"input touchscreen motionevent UP {x - round(20 * D)} {top}")
    several(f"{name}-torn", 6, .4)
    button = button_there(120)
    if button is None:
        check(f"{name}: one pull with a finger is enough", False)
        button = pull_ink(2)
    check(f"{name}: after the ink there is a button", button is not None)
    frames(f"{name}-opening")
    time.sleep(3)
    several(f"{name}-claim", 3, 1)
    alive(f"{name}: the opening")
    if film:
        recorded(film)
    if button is None:
        raise LookupError("no button")
    press_button(button, settle=0)


def page(name, title):
    """Waits for the page called [title] and keeps two pictures of it: as it comes and when it lies still."""
    node = find(title, 90 if W * H < 2e6 else 300)
    check(f"{name}: the page “{title}”", node is not None)
    time.sleep(2.5)
    shot(f"{name}-rests")
    dump(f"{name}-rests")
    if node is None:
        raise LookupError(title)


def go_on():
    tap("Weiter", 20, settle=.3)


def type_name(name, who):
    node = next((n for n in dump() if n.kind.endswith("EditText")), None) or find("Wie heißt du.*", 5, last=True)
    if node:
        sh(f"input tap {node.x} {node.y}")
        time.sleep(1)
    shot(f"{name}-name-cursor")
    sh(f"input text {who}")
    time.sleep(1.5)
    shot(f"{name}-name-typed")


def sign(name, tool, tries=2):
    """A signature on the field for it: one line with loops, as it is written without lifting the pen."""
    from math import cos, pi, sin
    field = find("Feld für deine Unterschrift", 20)
    check(f"{name}: there is a field to sign on", field is not None)
    if field is None:
        return
    say("field", field)
    w, h = field.r - field.l, field.b - field.t
    known = "Stift erkannt.*" if tool == "stylus" else "Du schreibst mit dem Finger.*"
    # On the page, which lies on the right of the open cover, and over its line.
    for y in (.44, .56)[:tries]:
        pts = []
        for i in range(56):
            u = i / 55
            pts.append((round(field.l + w * (.48 + .37 * u) - w * .03 * sin(u * 10 * pi)), round(field.t + h * y - h * .07 * cos(u * 10 * pi) * (1 - .6 * u))))
        pen(pts, tool=tool, between=lambda: shot(f"{name}-signing"))
        time.sleep(1.5)
        shot(f"{name}-signed")
        if find("Weiter", 4):
            break
    check(f"{name}: the signature is taken", find("Weiter", 4))
    check(f"{name}: it says what one writes with", find(r"(?s:.*)" + known, 4))


def maybe(what, act):
    """A choice that does not take the rest of the way with it when it cannot be made."""
    try:
        act()
    except Exception as e:
        check(what, False, repr(e))
        traceback.print_exc()


def setup(name, who, tool, dark, last):
    """Every page of the setup, one answer on each, up to the last one."""
    several(f"{name}-to-name", 3)
    page(f"{name}-name", "Wie heißt du.*")
    type_name(name, who)
    go_on()
    several(f"{name}-to-look", 1)
    page(f"{name}-look", "Hell oder dunkel.*")
    tap(said("Dunkel"), settle=0)
    several(f"{name}-dark", 3)
    if not dark:
        tap(said("Hell"), settle=1.5)
        shot(f"{name}-light")
    group = find("Farbe der Tinte", 3)
    if group:
        inks = [n for n in dump() if n.desc and not matches(n, "Farbe der Tinte") and group.l <= n.x <= group.r and group.t - 9 <= n.y <= group.b + 9]
        say("inks", inks)
        if len(inks) > 2:
            sh(f"input tap {inks[2].x} {inks[2].y}")
            time.sleep(1.5)
            shot(f"{name}-other-ink")
    else:
        check(f"{name}: there are inks to choose", False)
    go_on()
    page(f"{name}-pen", "Unterschreib mal.*")
    sign(name, tool)

    def bold():
        slider = max((n for n in dump() if matches(n, "Wie kräftig schreibst du.*")), key=lambda n: (n.r - n.l, n.b - n.t))
        say("slider", slider)
        y = (slider.t + slider.b) // 2
        pen(line(slider.x, y, slider.r - round(16 * D), y, 10), tool="touchscreen", between=lambda: shot(f"{name}-bold-held"))
        time.sleep(1.5)

    maybe(f"{name}: a bolder pen", bold)
    shot(f"{name}-bold")
    alive(f"{name}: signed")
    go_on()
    page(f"{name}-paper", "Worauf schreibst du gern.*")
    maybe(f"{name}: dotted paper", lambda: tap(said("Punktiert"), 5, settle=1.5))
    shot(f"{name}-paper-dotted")
    go_on()
    page(f"{name}-notebooks", "Was kommt in deine Hefte.*")
    for subject in ("Mathe", "Physik", "Kunst"):
        maybe(f"{name}: a notebook for {subject}", lambda: tap(said(subject), 5, settle=.8))
    shot(f"{name}-notebooks-chosen")

    def own():
        tap("Eigenes", settle=1.5)
        sh("input text Klavier")
        time.sleep(1)
        shot(f"{name}-notebooks-own")
        dump(f"{name}-notebooks-own")
        tap("Hinzufügen", settle=1.5)

    maybe(f"{name}: a notebook of one's own", own)
    shot(f"{name}-notebooks-all")
    film = record(f"{name}-into-the-app")
    go_on()
    several(f"{name}-ready", 4, .5)
    check(f"{name}: the last page", find(f"Alles bereit, {who}.*", 30))
    find(last, 40)
    time.sleep(1.5)
    shot(f"{name}-ready-rests")
    dump(f"{name}-ready-rests")
    alive(f"{name}: the setup")
    frames()
    tap(last, 20, settle=0)
    several(f"{name}-drains", 6)
    return film


def asked(name, title, wait=25):
    """The card asks for [title] now."""
    node = find(title, wait)
    say("asked for", title, node)
    return node


def tour_of_the_welcome(name, tool, to_the_end=True):
    """The moves of the tour on the first page, each as somebody does it. A move that is not recognised is done again once."""
    x, y, u = W * .40, H * .52, D / 1.5

    def move(what, act, then):
        for n in range(3):
            act(n)
            time.sleep(1)
            shot(f"{name}-tour-{what}{'' if n == 0 else f'-again-{n}'}")
            if asked(name, then, 12):
                check(f"{name}: the tour takes the move {what}", True, f"at try {n + 1}")
                return
        check(f"{name}: the tour takes the move {what}", False)
        raise LookupError(what)

    def scribble(n):
        at = []
        for i in range(11 + 2 * n):
            at.append((round(x - 12 * u + (330 * u if i % 2 else 0)), round(y - 14 * u + i * 13 * u)))
        pts = [at[0]]
        for a, b in zip(at, at[1:]):
            pts += [(round(a[0] + (b[0] - a[0]) * k / 3), round(a[1] + (b[1] - a[1]) * k / 3)) for k in (1, 2, 3)]
        pen(pts, tool=tool)

    # A phone is not as wide as the triangle of a tablet, and its corners have to be where a finger gets to.
    a, b, c = (round(x), round(y - 150 * u)), (round(x), round(y + 150 * u)), (round(min(x + 420 * u, W * .84)), round(y + 150 * u))

    def triangle(n):
        pen(line(*a, *b, 8) + line(*b, *c, 10)[1:] + line(*c, a[0] + 3, a[1] + 3, 10)[1:], hold=1.4, tool=tool, between=lambda: shot(f"{name}-tour-triangle-held"))

    def corner(n):
        pen([c] + line(*c, round(min(c[0] + 100 * u, W * .92)), round(c[1] - 90 * u), 10), rest=1.5, hold=.4, tool=tool, between=lambda: shot(f"{name}-tour-corner-held"))

    def pull(n):
        knob = None
        for _ in range(4):
            knob = next((k for k in dump() if re.match(r"Regler ", k.desc)), None)
            if knob:
                break
        dump(f"{name}-tour-slider")
        if knob is None:
            return say("the slider is not in the window dump")
        say("slider", knob)
        pen(line(knob.x, knob.y, round(knob.x + (90 if n % 2 == 0 else -90) * u), knob.y, 14), hold=.3, tool="touchscreen", between=lambda: shot(f"{name}-tour-slider-held"))

    def new_page(n):
        shot(f"{name}-tour-new-page-asked")
        if find("Tipp auf das Plus.*", 1):
            tap("Einfügen", settle=1.5)
            shot(f"{name}-tour-plus")
            tap("Neue Seite", settle=1.5)
        else:
            for _ in range(2 + n):
                pen(line(W // 2, round(H * .8), W // 2, round(H * .2), 14), hold=1, tool="touchscreen", between=lambda: shot(f"{name}-tour-page-held"))
                time.sleep(1)

    check(f"{name}: the tour begins", asked(name, "Schreib etwas", 60))
    time.sleep(3)
    shot(f"{name}-tour-ghost")
    time.sleep(1)
    dump(f"{name}-tour")
    move("word", lambda n: written("Hallo", x, y, 9 * u, tool), "Kritzel es wieder weg")
    time.sleep(2)
    move("scribble", scribble, "Zeichne ein Dreieck.*")
    move("triangle", triangle, "Halt eine Ecke fest.*")
    alive(f"{name}: the first moves of the tour")
    move("corner", corner, "Lass eine Funktion zeichnen")
    move("example", lambda n: tap("Beispiel einsetzen", settle=4), "Zieh mit dem Finger am Regler")
    move("slider", pull, "Zieh die Seite mit dem Finger.*|Tipp auf das Plus.*")
    move("page", new_page, "Mehr brauchst du nicht")
    dump(f"{name}-tour-end")
    tap("Loslegen", settle=2)
    shot(f"{name}-tour-over")
    alive(f"{name}: the tour")


def back_out(name):
    """Back from page to page, and from the opening into the app that lies below."""
    for n in range(8):
        sh("input keyevent BACK")
        time.sleep(4)
        shot(f"{name}-back-{n + 1}")
        if opening_there(0) or button_there(0):
            continue
        if any(matches(m, r"Einrichtung starten(?s:.*)|Neues Heft|Neu erstellen") for m in dump(tries=2)):
            break


def library_of(name, who, *notebooks):
    """What the welcome has made is in the library, now and after a start, and nobody is asked again."""
    in_library(30)
    time.sleep(2)
    shot(f"{name}-library")
    nodes = dump(f"{name}-library")
    if W < H:
        # Not all of them have room on a phone.
        pen(line(W // 2, round(H * .8), W // 2, round(H * .3), 14), tool="touchscreen")
        time.sleep(2)
        shot(f"{name}-library-below")
        nodes = nodes + dump(f"{name}-library-below")
    for title in (who, *notebooks):
        check(f"{name}: the notebook {title} is in the library", any(title in n.text + n.desc for n in nodes))
    sh(f"am force-stop {APP}")
    start(6)
    in_library(30)
    no_welcome(f"at the next start ({name})")
    shot(f"{name}-library-restart")


def welcome():
    """Everything with a finger, in the light, and the tour."""
    fresh()
    opening("finger")
    film = setup("finger", "Mia", "touchscreen", False, "Zeig mir, wie es geht")
    find("Zeichenfläche", 90)
    several("finger-in-the-notebook", 2)
    recorded(film)
    frames("finger-drain")
    part(lambda: tour_of_the_welcome("finger", "touchscreen"))
    if find("Zeichenfläche", 5):
        back_to_library()
    library_of("finger", "Mia", "Mathe", "Physik", "Kunst", "Klavier")


def welcome_pen():
    """The same with a pen and in the dark."""
    fresh()
    opening("pen")
    film = setup("pen", "Jonas", "stylus", True, "Zeig mir, wie es geht")
    find("Zeichenfläche", 90)
    several("pen-in-the-notebook", 2)
    recorded(film)
    frames("pen-drain")
    part(lambda: tour_of_the_welcome("pen", "stylus"))
    if find("Zeichenfläche", 5):
        back_to_library()
    library_of("pen", "Jonas", "Mathe", "Physik", "Kunst", "Klavier")


def welcome_break():
    """The setup ends in the middle: the system puts the app away, then somebody ends it, then without animations to the end."""
    fresh()
    start(0)
    opening_there(100)
    press_button(pull_ink(), settle=2)
    page("break-name", "Wie heißt du.*")
    type_name("break", "Lena")
    go_on()
    page("break-look", "Hell oder dunkel.*")
    tap(said("Dunkel"), settle=2)
    go_on()
    page("break-pen", "Unterschreib mal.*")
    sign("break", "stylus")
    sh("input keyevent HOME")
    time.sleep(6)
    sh(f"am kill {APP}")
    time.sleep(2)
    gone = not sh(f"pidof {APP}").strip()
    check("the system has put the app away in the middle of the setup", gone)
    start(0)
    several("break-back", 3, .5)
    check("it goes on at the page where it was", find("Unterschreib mal.*", 40))
    check("the signature is still there", find("Weiter", 5))
    time.sleep(2)
    shot("break-back-rests")
    alive("back in the setup")
    sh(f"am force-stop {APP}")
    time.sleep(2)
    start(0)
    check("ended by force it begins with the opening again", opening_there(100))
    shot("break-forced")
    alive("after it was ended by force")

    sh("settings put global animator_duration_scale 0; settings put global transition_animation_scale 0; settings put global window_animation_scale 0")
    try:
        sh(f"am force-stop {APP}")
        time.sleep(1)
        film = record("still")
        start(0)
        there = opening_there(60)
        shot("still-opening")
        if not check("without animations there is the opening too", there):
            raise LookupError("no opening without animations")
        sh(f"input tap {W // 2} {round(H * .93)}")
        button = button_there(30)
        shot("still-claim")
        if not check("without animations a tap on the ink is enough", button):
            button = pull_ink()
        press_button(button)
        page("still-name", "Wie heißt du.*")
        nodes = dump()
        check("the name from before is still there", any("Lena" in n.text for n in nodes))
        tap("Weiter|Ohne Namen weiter", settle=1)
        page("still-look", "Hell oder dunkel.*")
        go_on()
        page("still-pen", "Unterschreib mal.*")
        tap("Weiter|Ohne Unterschrift weiter", settle=1)
        page("still-paper", "Worauf schreibst du gern.*")
        go_on()
        page("still-notebooks", "Was kommt in deine Hefte.*")
        tap(said("Mathe"), settle=1)
        go_on()
        check("without animations: the last page", find("Direkt loslegen", 30))
        shot("still-ready")
        tap("Direkt loslegen", 20, settle=0)
        several("still-into-the-app", 3)
        recorded(film)
        library_of("still", "Lena", "Mathe")
        alive("without animations")
    finally:
        sh("settings put global animator_duration_scale 1; settings put global transition_animation_scale 1; settings put global window_animation_scale 1")


def welcome_again():
    """Over an app that is in use: the number of the version held for three seconds, the page for debugging, the setup, and back."""
    fresh()
    start(6)
    greeted()
    new_notebook("Physik")
    write("Ha", W * .4, H * .4)
    time.sleep(1)
    back_to_library()
    in_library()
    tap("Einstellungen", settle=2)
    check("the page for debugging is hidden at first", find("Debugging(?s:.*)", 3) is None)
    point = find(r"Neuerungen(?s:\n.*)?|Version .*", 10)
    sh(f"input touchscreen swipe {point.x} {point.y} {point.x} {point.y} 3700")
    time.sleep(1.5)
    shot("again-held")
    tap(r"Debugging(?s:\n.*)?", 10, settle=2)
    shot("again-debugging")
    dump("again-debugging")
    film = record("again")
    tap(r"Einrichtung starten(?s:.*)", settle=0)
    several("again-comes", 5)
    check("the welcome comes over the app", opening_there(100))
    time.sleep(1)
    shot("again-opening")
    recorded(film)
    # How long the frames take when nothing else looks at the screen.
    frames()
    time.sleep(8)
    frames("again-rest")
    frames()
    pen(line(W // 2, round(H * .93), W // 2, round(H * .3), 12), hold=3, tool="touchscreen")
    time.sleep(8)
    frames("again-pull")
    button = button_there(100) or pull_ink()
    check("the welcome over the app: the ink is pulled", button)
    shot("again-claim")
    press_button(button, settle=2)
    page("again-name", "Wie heißt du.*")
    check("it knows nothing of the name from before", find("Ohne Namen weiter", 5))
    tap("Ohne Namen weiter", settle=1)
    page("again-look", "Hell oder dunkel.*")
    tap(said("Dunkel"), settle=2)
    film = record("again-back")
    back_out("again")
    recorded(film)
    time.sleep(2)
    shot("again-over")
    dump("again-over")
    no_welcome("after the way back")
    check("the app is where it was", find(r"Einrichtung starten(?s:.*)|Neues Heft|Neu erstellen", 20))
    alive("the welcome once more")
    tap("Start", settle=2)
    shot("again-library")
    check("the notebook from before is still there", find(".*Physik.*", 20))


def part(*steps):
    """One step that fails does not take the others with it."""
    for step in steps:
        try:
            step()
        except Exception as e:
            check(f"walk {getattr(step, '__name__', 'step')}", False, repr(e))
            traceback.print_exc()
            shot("stopped")
            sh(f"am force-stop {APP}")
            start(6)


keep_log()
sh("logcat -G 16M")
window()
sh("settings put secure immersive_mode_confirmations confirmed; settings put secure stylus_handwriting_enabled 0; cmd notification set_dnd on")
settle()
WALKS = {
    "update": update, "tour": tour, "paper": paper, "start": begin, "opens": opens, "films": films, "dots": dots,
    "welcome": welcome, "wpen": welcome_pen, "wbreak": welcome_break, "wagain": welcome_again,
}
part(*[WALKS[w.split("=")[0]] for w in (sys.argv[1:] or ["update", "tour"]) if w not in ("through", "released", "half", "phone", "look")])

log = sh("logcat -d", timeout=120)
found = [l for l in log.splitlines() if re.search(r"FATAL|ANR in|AndroidRuntime.*(Exception|Error)|betternotes_engine|panicked", l) and not re.search(r"nativeloader.*: ok$", l)]
open(f"{OUT}/log-found.txt", "w").write("\n".join(found))
own = [l for l in found if re.search(r"betternotes|panicked", l)]
check("nothing bad in the log", not own, " / ".join(own[:6]))
pids = set(re.findall(r"Start proc (\d+):" + re.escape(APP), log))
ours = [l for l in log.splitlines() if (l.split() + [""] * 4)[2] in pids]
open(f"{OUT}/log-app.txt", "w").write("\n".join(ours))
odd = [l for l in ours if re.search(r"RuntimeShader|SkSL|AGSL|RenderEffect|[Ss]hader.*([Ee]rror|[Ff]ail)|StrictMode|BnWelcome", l)]
open(f"{OUT}/log-ink.txt", "w").write("\n".join(odd))
check("nothing about the shader, StrictMode or the welcome in the log", not odd, " / ".join(odd[:6]))

print("\n".join(f"{'OK  ' if ok else 'FAIL'} {name}  {detail}" for ok, name, detail in checks))
open(f"{OUT}/checks.txt", "w").write("\n".join(f"{'OK  ' if ok else 'FAIL'} {name}  {detail}" for ok, name, detail in checks))
sys.exit(0 if all(ok for ok, _, _ in checks) else 1)
