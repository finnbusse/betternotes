#!/usr/bin/env python3
"""papers.py <folder>   writes the sheets that the walk takes as paper: a letterhead with a round logo, upright, lying and turned."""
import sys

K = 0.5523


def circle(x, y, r):
    k = K * r
    return (f"{x + r} {y} m {x + r} {y + k} {x + k} {y + r} {x} {y + r} c {x - k} {y + r} {x - r} {y + k} {x - r} {y} c "
            f"{x - r} {y - k} {x - k} {y - r} {x} {y - r} c {x + k} {y - r} {x + r} {y - k} {x + r} {y} c h ")


def text(x, y, size, words, font="F1"):
    return f"BT /{font} {size} Tf {x} {y} Td ({words}) Tj ET\n"


def sheet(w, h):
    """The marks in the corners show whether something is cut off, the ring whether something is pulled out of shape."""
    s = "0.10 0.35 0.62 rg " + circle(w - 90, h - 80, 38) + "f\n"
    s += "1 1 1 rg " + circle(w - 90, h - 80, 26) + "f\n"
    s += "0.93 0.55 0.10 rg " + circle(w - 90, h - 80, 14) + "f\n"
    s += "0.10 0.10 0.12 rg\n" + text(56, h - 70, 22, "Musterschule Nord", "F2") + text(56, h - 90, 10, "Lindenweg 12, 24103 Kiel")
    s += text(56, h - 104, 6, "Kleine Schrift, sechs Punkt: Physik Mathematik Deutsch 0123456789")
    s += f"0.10 0.35 0.62 RG 1.2 w 56 {h - 130} m {w - 56} {h - 130} l S\n"
    s += f"0.6 0.6 0.65 RG 0.4 w 56 60 m {w - 56} 60 l S\n" + text(56, 44, 8, "Oben ist das Logo rechts, unten steht diese Zeile.")
    s += "0.85 0.15 0.15 RG 2 w\n"
    for x, y, dx, dy in ((6, 6, 1, 1), (w - 6, 6, -1, 1), (6, h - 6, 1, -1), (w - 6, h - 6, -1, -1)):
        s += f"{x + 24 * dx} {y} m {x} {y} l {x} {y + 24 * dy} l S\n"
    return s.encode("latin-1")


def pdf(path, content, box, rotate=0):
    objects = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        f"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 {box[0]} {box[1]}] /Rotate {rotate} /Contents 4 0 R "
        "/Resources << /Font << /F1 5 0 R /F2 6 0 R >> >> >>".encode(),
        b"<< /Length %d >>\nstream\n" % len(content) + content + b"\nendstream",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>",
    ]
    out, at = b"%PDF-1.4\n", []
    for n, body in enumerate(objects, 1):
        at.append(len(out))
        out += b"%d 0 obj\n" % n + body + b"\nendobj\n"
    start = len(out)
    out += b"xref\n0 %d\n0000000000 65535 f \n" % (len(objects) + 1) + b"".join(b"%010d 00000 n \n" % a for a in at)
    out += b"trailer << /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(objects) + 1, start)
    open(path, "wb").write(out)


folder = sys.argv[1]
pdf(f"{folder}/Briefpapier.pdf", sheet(595, 842), (595, 842))
pdf(f"{folder}/Querformat.pdf", sheet(842, 595), (842, 595))
# A sheet that lies on its side in the file and is turned upright by the note in it, as scanners write them.
turned = b"0 1 -1 0 842 0 cm\n" + sheet(595, 842)
pdf(f"{folder}/Gedreht.pdf", turned, (842, 595), rotate=90)
