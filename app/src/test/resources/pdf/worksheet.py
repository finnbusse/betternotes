"""Writes worksheet.pdf, the printed pages of the tests of the highlighter:

    python3 worksheet.py worksheet.pdf

1  A worksheet as schools hand it out: text in two columns, a formula, a picture, a table, tasks.
2  A slide with white print on a dark ground.
3  A page with a picture and no print at all.
4  A page lying on its side in the file, turned upright by /Rotate, with a crop box that cuts its margins.
5  A text to be discussed: its lines are numbered in the margin, the numbers of the tasks are as high as
   two lines, and there are lines to write on.

Needs reportlab and the fonts Carlito and Caladea. The pictures beside it are pages 1, 2 and 5 as
they are seen: pdftoppm -r 216 -png, reduced to a few colours.
"""
import math
import sys

from reportlab.lib.colors import HexColor, black, white
from reportlab.lib.enums import TA_JUSTIFY
from reportlab.lib.styles import ParagraphStyle
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.pdfgen.canvas import Canvas
from reportlab.platypus import Paragraph

W, H = 595, 842
DIR = "/usr/share/fonts/truetype/crosextra/"
for name in ("Carlito-Regular", "Carlito-Bold", "Carlito-Italic", "Caladea-Regular", "Caladea-Italic"):
    pdfmetrics.registerFont(TTFont(name, DIR + name + ".ttf"))
pdfmetrics.registerFontFamily("Carlito-Regular", normal="Carlito-Regular", bold="Carlito-Bold", italic="Carlito-Italic", boldItalic="Carlito-Bold")

BODY = ParagraphStyle("body", fontName="Carlito-Regular", fontSize=11, leading=14.3, alignment=TA_JUSTIFY, spaceAfter=0)


def block(c, text, x, top, width, style=BODY):
    """Sets a paragraph with its upper edge at [top] from the top of the page; returns where it ends."""
    p = Paragraph(text, style)
    _, h = p.wrap(width, 2000)
    p.drawOn(c, x, H - top - h)
    return top + h


def line(c, text, x, y, font="Carlito-Regular", size=11.0):
    c.setFont(font, size)
    c.drawString(x, H - y, text)
    return x + pdfmetrics.stringWidth(text, font, size)


def formula(c, x, y):
    """n1 / n2 = sin b / sin a, with indices, as two fractions."""
    def font(text):
        return "Carlito-Italic" if text in "αβ" else "Caladea-Italic"

    def fraction(x, up, down, wide):
        for text, dy in ((up, -5), (down, 13)):
            at = x + (wide - sum(pdfmetrics.stringWidth(t, font(t), s) for t, s in text)) / 2
            for t, s in text:
                at = line(c, t, at, y + dy + (2.5 if s < 10 else 0), font(t), s)
        c.setLineWidth(0.7)
        c.line(x, H - y, x + wide, H - y)
        return x + wide
    x = fraction(x, [("sin ", 12), ("α", 12)], [("sin ", 12), ("β", 12)], 36)
    x = line(c, " = ", x + 2, y + 3.5, "Caladea-Regular", 12)
    x = fraction(x + 2, [("c", 12), ("1", 8)], [("c", 12), ("2", 8)], 18)
    x = line(c, " = ", x + 2, y + 3.5, "Caladea-Regular", 12)
    fraction(x + 2, [("n", 12), ("2", 8)], [("n", 12), ("1", 8)], 18)


def rays(c, x, y, w, h):
    """A ray that goes from air into glass. The labels are print as well."""
    c.setFillColor(HexColor("#d9e4ec"))
    c.rect(x, H - y - h, w, h / 2, stroke=0, fill=1)
    c.setFillColor(black)
    c.setLineWidth(1)
    c.line(x, H - y - h / 2, x + w, H - y - h / 2)
    c.setDash(3, 3)
    c.line(x + w / 2, H - y, x + w / 2, H - y - h)
    c.setDash()
    c.setLineWidth(1.6)
    c.line(x + w * 0.14, H - y - 4, x + w / 2, H - y - h / 2)
    c.line(x + w / 2, H - y - h / 2, x + w * 0.7, H - y - h + 4)
    c.setLineWidth(0.7)
    c.arc(x + w / 2 - 26, H - y - h / 2 - 26, x + w / 2 + 26, H - y - h / 2 + 26, 90, 52)
    c.arc(x + w / 2 - 26, H - y - h / 2 - 26, x + w / 2 + 26, H - y - h / 2 + 26, 270, 24)
    line(c, "Luft", x + 6, y + h / 2 - 7, "Carlito-Italic", 9.5)
    line(c, "Glas", x + 6, y + h / 2 + 14, "Carlito-Italic", 9.5)
    line(c, "α", x + w / 2 - 17, y + h / 2 - 30, "Carlito-Italic", 12)
    line(c, "β", x + w / 2 + 6, y + h / 2 + 40, "Carlito-Italic", 12)


LEFT = [
    "Trifft ein Lichtstrahl schräg auf die Grenze zwischen Luft und Glas, so ändert er seine Richtung. Diese Erscheinung heißt <b>Brechung</b>. "
    "Der Winkel zwischen dem einfallenden Strahl und dem Lot ist der <i>Einfallswinkel</i> α, der Winkel auf der anderen Seite der <i>Brechungswinkel</i> β.",
    "Beim Übergang in ein optisch dichteres Medium wird der Strahl zum Lot hin gebrochen, beim Übergang in ein optisch dünneres vom Lot weg.",
    "Trifft der Strahl senkrecht auf die Grenzfläche, geht er ohne Knick hindurch. Ein Teil des Lichts wird an der Grenzfläche außerdem immer reflektiert.",
]
RIGHT = [
    "Ursache ist die unterschiedliche Geschwindigkeit des Lichts. In Glas läuft es nur etwa zwei Drittel so schnell wie in Luft. "
    "Das Verhältnis der Geschwindigkeiten bestimmt, wie stark der Strahl abknickt:",
]
ROWS = [
    ("Stoff", "Brechzahl n", "Lichtgeschwindigkeit c", "Grenzwinkel"),
    ("Wasser", "1,33", "225 000 km/s", "48,8°"),
    ("Kronglas", "1,52", "197 000 km/s", "41,1°"),
    ("Flintglas", "1,62", "185 000 km/s", "38,1°"),
    ("Diamant", "2,42", "124 000 km/s", "24,4°"),
]
TASKS = [
    ("1", "Zeichne den Verlauf eines Lichtstrahls, der unter 30° auf eine Glasplatte trifft."),
    ("2", "Berechne den Brechungswinkel für den Übergang von Luft in Wasser bei α = 45°."),
    ("3", "Erkläre, warum ein gerader Stab im Wasser geknickt erscheint, und fertige dazu eine Skizze an. Verwende die Begriffe Lot, Einfallswinkel und Brechungswinkel."),
]


def worksheet(c):
    line(c, "Physik Q1", 57, 50, "Carlito-Regular", 10)
    line(c, "Name:", 300, 50, "Carlito-Regular", 10)
    line(c, "Datum:", 446, 50, "Carlito-Regular", 10)
    c.setLineWidth(0.5)
    c.line(330, H - 52, 436, H - 52)
    c.line(480, H - 52, 538, H - 52)
    c.line(57, H - 60, 538, H - 60)
    line(c, "Die Brechung des Lichts", 57, 92, "Carlito-Bold", 20)
    y = 108
    for text in LEFT:
        y = block(c, text, 57, y, 228) + 6
    y = 108
    for text in RIGHT:
        y = block(c, text, 310, y, 228) + 6
    formula(c, 368, y + 16)
    rays(c, 310, 236, 228, 104)
    top = 366
    line(c, "Brechzahlen einiger Stoffe", 57, top, "Carlito-Bold", 13)
    columns = (57, 160, 268, 428, 538)
    c.setLineWidth(0.5)
    for i, row in enumerate(ROWS):
        y = top + 12 + 21 * i
        if i == 0:
            c.setFillColor(HexColor("#e6e6e6"))
            c.rect(57, H - y - 21, 481, 21, stroke=0, fill=1)
            c.setFillColor(black)
        for x, text in zip(columns, row):
            line(c, text, x + 7, y + 14.5, "Carlito-Bold" if i == 0 else "Carlito-Regular", 11)
    for i in range(len(ROWS) + 1):
        c.line(57, H - top - 12 - 21 * i, 538, H - top - 12 - 21 * i)
    for x in columns:
        c.line(x, H - top - 12, x, H - top - 12 - 21 * len(ROWS))
    y = top + 12 + 21 * len(ROWS) + 32
    line(c, "Aufgaben", 57, y, "Carlito-Bold", 13)
    y += 10
    for number, text in TASKS:
        line(c, number + ".", 57, y + 11.6, "Carlito-Bold", 11)
        y = block(c, text, 75, y, 463) + 7
    line(c, "Merksatz: Je größer die Brechzahl, desto langsamer das Licht.", 57, 806, "Carlito-Italic", 9)


def sideways(c):
    """Print of an upright page of 400 x 560, turned by 90 degrees in the file; its box begins at (80, 50)."""
    c.setPageSize((720, 520))
    c.setCropBox((80, 50, 640, 450), name="crop")
    c.setPageRotation(90)
    c.saveState()
    # upright: x to the right, y up, from the lower left corner of what is seen
    c.transform(0, 1, -1, 0, 640, 50)
    for i, text in enumerate((
        "Kapitel 4: Der freie Fall",
        "Alle Körper fallen im Vakuum gleich schnell, unabhängig von",
        "ihrer Masse. Die Beschleunigung beträgt an der Erdoberfläche",
        "ungefähr 9,81 Meter pro Quadratsekunde.",
    )):
        c.setFont("Carlito-Bold" if i == 0 else "Carlito-Regular", 16 if i == 0 else 12)
        c.drawString(40, 560 - 60 - (0 if i == 0 else 12 + 17 * i), text)
    c.restoreState()


def slide(c):
    c.setPageSize((720, 405))
    c.setFillColor(HexColor("#14233f"))
    c.rect(0, 0, 720, 405, stroke=0, fill=1)
    c.setFillColor(white)
    c.setFont("Carlito-Bold", 34)
    c.drawString(52, 405 - 84, "Totalreflexion")
    c.setFont("Carlito-Regular", 20)
    for i, text in enumerate((
        "Licht im Glas trifft flach auf die Grenze zur Luft",
        "Ab dem Grenzwinkel verlässt es das Glas nicht mehr",
        "Anwendung: Glasfaser, Endoskop, Prisma im Fernglas",
    )):
        c.drawString(52, 405 - 150 - 44 * i, "•")
        c.drawString(74, 405 - 150 - 44 * i, text)


def picture(c):
    c.setPageSize((W, H))
    c.setFillColor(black)
    for i in range(12):
        a = i * math.pi / 6
        c.circle(300 + 150 * math.cos(a), 420 + 150 * math.sin(a), 30, stroke=1, fill=i % 2)


STORY = (
    "Am Abend lag das Tal schon im Schatten, nur oben am Grat stand noch ein schmaler Streifen Licht. Jonas zog die Tür hinter "
    "sich zu und blieb auf der Stufe stehen. Unten im Dorf schlug ein Hund an, dann war es still. Er hätte jetzt gehen können, "
    "niemand hätte ihn gefragt, wohin. Stattdessen setzte er sich auf die Bank neben dem Brunnen und hörte dem Wasser zu, wie er es "
    "als Kind getan hatte. Nach einer Weile kam sein Vater aus dem Stall, stellte die Laterne ab und setzte sich neben ihn. „Es "
    "wird Regen geben“, sagte er. Jonas nickte, obwohl kein Wind ging und der Himmel klar war. Sie wussten beide, dass es nicht um "
    "das Wetter ging. Als die Laterne herunterbrannte, war über den Brief noch immer kein Wort gefallen."
)


def text(c):
    # the page before it lies on its side
    c.setPageSize((W, H))
    c.setCropBox((0, 0, W, H), name="crop")
    c.setPageRotation(0)
    line(c, "Deutsch Q1", 57, 50)
    line(c, "Name: " + "_" * 26, 300, 50)
    line(c, "Der Brief", 57, 92, "Carlito-Bold", 20)
    p = Paragraph(STORY, BODY)
    _, h = p.wrap(440, 2000)
    p.drawOn(c, 82, H - 110 - h)
    for i in range(4, round(h / 14.3), 5):
        line(c, str(i + 1), 62, 110 + 14.3 * i + 11.2, size=9)
    y = 110 + h + 30
    for number, first, second in (
        ("1", "Markiere im Text, was Jonas hört, und beschreibe die", "Stimmung am Anfang in eigenen Worten."),
        ("2", "Worum geht es, wenn vom Wetter gesprochen wird?", "Belege deine Antwort mit zwei Stellen aus dem Text."),
    ):
        line(c, number, 57, y + 24, "Carlito-Bold", 34)
        line(c, first, 84, y + 9.5)
        line(c, second, 84, y + 23.8)
        for i in range(3):
            line(c, "_" * 80, 84, y + 52 + 24 * i)
        y += 130


if __name__ == "__main__":
    canvas = Canvas(sys.argv[1], pagesize=(W, H), invariant=1)
    canvas.setTitle("Die Brechung des Lichts")
    for page in (worksheet, slide, picture, sideways, text):
        page(canvas)
        canvas.showPage()
    canvas.save()
