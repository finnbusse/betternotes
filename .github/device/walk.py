#!/usr/bin/env python3
"""walk.py <walk>...   uses the app on a running emulator the way people do and keeps pictures and window dumps in out/.

update   the released version, a notebook with ink in it, the new version over it, its news, the ink
tour     the places of the new version, a line that becomes a shape
paper    a PDF as paper
start    only the new version: start, a notebook, ink (for other versions of Android)
opens    both versions installed afresh: does the library open
films    films of the news, each on its own, with the memory they need; films=korb,menues says which; with the word released in the released version
dots     dotted paper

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


def dump(keep=None):
    for _ in range(4):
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


def start(wait=6):
    say(sh(f"am start -W -n {APP}/.MainActivity -a android.intent.action.MAIN -c android.intent.category.LAUNCHER").strip().replace("\n", " | "))
    time.sleep(wait)
    # Not while the app is still coming up: its first picture is almost empty as well.
    for n in range(4 if wait >= 5 else 0):
        picture = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout
        full = not picture or len(picture) > 25000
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


def pen(points, hold=0.0, tool="stylus", between=None, lift=True):
    """One stroke through [points]; it rests [hold] seconds at its end."""
    say(f"{tool} stroke, {len(points)} points, hold {hold}")
    if SDK >= 31:
        x, y = points[0]
        c = [f"input {tool} motionevent DOWN {x} {y}"] + [f"input {tool} motionevent MOVE {a} {b}" for a, b in points[1:]]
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
    tap("Dunkel", settle=2)
    tap("Lasso", settle=1.5)
    shot("old-settings")
    nodes = dump("old-settings")
    check("the old version: Dunkel and Lasso are on", chosen(nodes, "Dunkel") and chosen(nodes, "Lasso"))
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
    check("the news come by themselves after the update", any(matches(n, "Neu in " + re.escape(number)) for n in nodes), str(seen))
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
        go = done or next((n for n in nodes if matches(n, "Weiter")), None)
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


def tour():
    if "versionName=1.5" not in sh(f"dumpsys package {APP}"):
        say(adb("install", "-r", "new.apk", timeout=300).strip())
    sh(f"am force-stop {APP}")
    start(6)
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
    if "versionName=1.5" not in sh(f"dumpsys package {APP}"):
        say(adb("install", "-r", "new.apk", timeout=300).strip())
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


def begin():
    say(adb("install", "-r", "new.apk", timeout=300).strip())
    start(8)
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
    back_to_library()
    time.sleep(3)
    shot("library")
    sh(f"am force-stop {APP}")
    start(6)
    shot("library-restart")
    tap(r"Physik|Heft( \d+)?", settle=4)
    shot("ink-restart")
    alive("after a restart")


def opens():
    """Whether the library opens at all, in the released version and in the new one, each installed afresh."""
    for name in ("old", "new"):
        adb("uninstall", APP)
        say(adb("install", "-r", f"{name}.apk", timeout=300).strip())
        start(8)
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
    if "versionName=1.5" not in sh(f"dumpsys package {APP}"):
        say(adb("install", "-r", "new.apk", timeout=300).strip())
    sh(f"am force-stop {APP}")
    start(6)

    def look():
        tap("Punktiert", settle=1.5)
        shot("dots-sheet")

    new_notebook("Punkte", look)
    shot("dots-page")
    write("Ha", 1000, 560)
    tap("Seiten", settle=3)
    shot("dots-panel")
    alive("dotted paper")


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
sh("settings put secure immersive_mode_confirmations confirmed; settings put secure stylus_handwriting_enabled 0; cmd notification set_dnd on")
settle()
part(*[{"update": update, "tour": tour, "paper": paper, "start": begin, "opens": opens, "films": films, "dots": dots}[w.split("=")[0]] for w in (sys.argv[1:] or ["update", "tour"]) if w not in ("through", "released")])

log = sh("logcat -d", timeout=120)
found = [l for l in log.splitlines() if re.search(r"FATAL|ANR in|AndroidRuntime.*(Exception|Error)|betternotes_engine|panicked", l) and not re.search(r"nativeloader.*: ok$", l)]
open(f"{OUT}/log-found.txt", "w").write("\n".join(found))
own = [l for l in found if re.search(r"betternotes|panicked", l)]
check("nothing bad in the log", not own, " / ".join(own[:6]))
pids = set(re.findall(r"Start proc (\d+):" + re.escape(APP), log))
open(f"{OUT}/log-app.txt", "w").write("\n".join(l for l in log.splitlines() if (l.split() + [""] * 4)[2] in pids))

print("\n".join(f"{'OK  ' if ok else 'FAIL'} {name}  {detail}" for ok, name, detail in checks))
open(f"{OUT}/checks.txt", "w").write("\n".join(f"{'OK  ' if ok else 'FAIL'} {name}  {detail}" for ok, name, detail in checks))
sys.exit(0 if all(ok for ok, _, _ in checks) else 1)
