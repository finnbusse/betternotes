// Letters as outlines, each one a thing of its own that can be moved, turned, bent, pulled apart.
import opentype from './opentype.js'
const fonts = {}
export async function loadFonts() {
  for (const n of ['serif', 'serif-text', 'serif-thin', 'serif-bold', 'serif-black', 'serif-italic', 'sans', 'sans-medium', 'thin', 'wide', 'narrow', 'round-heavy', 'mono', 'math', 'math-italic', 'instrument', 'instrument-italic', 'bodoni', 'playfair-italic', 'anton', 'typewriter', 'spacemono', 'rubikmono', 'pixel', 'fraktur', 'caveat']) {
    const b = await (await fetch(`fonts/${n}.ttf`)).arrayBuffer()
    fonts[n] = opentype.parse(b)
    const f = new FontFace(n, b); await f.load(); document.fonts.add(f)   // for g.font = "40px serif-text"
  }
}
const kept = new Map()
/**
 * A word as letters: {w, size, letters:[{ch, x, w, path: Path2D, cmds}]}. x is the left edge of the letter from the left edge of the word, the
 * baseline is y = 0. cmds are opentype commands (M L Q C Z with x, y, x1, y1, x2, y2) relative to the letter's own left edge, to bend them.
 */
export function word(text, { font = 'serif', size = 64, track = 0 } = {}) {
  const key = text + '|' + font + '|' + size + '|' + track
  let r = kept.get(key); if (r) return r
  const f = fonts[font], k = size / f.unitsPerEm, gs = f.stringToGlyphs(text); let x = 0; const letters = []
  gs.forEach((gl, i) => {
    const p = gl.getPath(0, 0, size), w = gl.advanceWidth * k
    letters.push({ ch: text[i], i, x, w, path: new Path2D(p.toPathData(3)), cmds: p.commands })
    x += w + track * size + (i + 1 < gs.length ? f.getKerningValue(gl, gs[i + 1]) * k : 0)
  })
  r = { text, w: x - track * size, size, letters, xh: size * .45, cap: size * .66 }
  kept.set(key, r); return r
}
/**
 * Draws a word with its middle at x (or its left edge, align 'left') and its baseline at y.
 * letter(i, n, l) may give {x, y, r, s, sx, sy, a, blur, color} per letter: moved, turned round its middle, scaled, see-through, blurred.
 */
export function drawWord(g, wd, x, y, { color = '#fff', align = 'center', letter = null, a = 1, blur = 0, scale = 1 } = {}) {
  g.save(); g.translate(x, y); g.scale(scale, scale); g.translate(align === 'center' ? -wd.w / 2 : align === 'right' ? -wd.w : 0, 0)
  g.fillStyle = color
  for (const l of wd.letters) {
    const m = letter ? letter(l.i, wd.letters.length, l) || {} : {}
    const al = a * (m.a ?? 1); if (al <= .002) continue
    g.save(); g.globalAlpha *= al
    const b = m.blur ?? blur; if (b > .3) g.filter = `blur(${b}px)`
    g.translate(l.x + l.w / 2 + (m.x || 0), (m.y || 0) - wd.xh / 2); g.rotate(m.r || 0); g.scale((m.s ?? 1) * (m.sx ?? 1), (m.s ?? 1) * (m.sy ?? 1)); g.translate(-l.w / 2, wd.xh / 2)
    if (m.color) g.fillStyle = m.color
    g.fill(l.path); g.restore()
  }
  g.restore()
}
/** The outline of a letter with every point sent through move(x, y) -> [x, y] (word coordinates when dx is the letter's x). */
export function bent(l, move, dx = 0) {
  const p = new Path2D(); let cx = 0, cy = 0
  const line = (x, y) => { for (let k = 1; k <= 6; k++) { const q = move(cx + (x - cx) * k / 6 + dx, cy + (y - cy) * k / 6); p.lineTo(q[0], q[1]) } cx = x; cy = y }
  for (const c of l.cmds) {
    if (c.type === 'M') { const q = move(c.x + dx, c.y); p.moveTo(q[0], q[1]); cx = c.x; cy = c.y }
    else if (c.type === 'L') line(c.x, c.y)
    else if (c.type === 'Q') { const ax = cx, ay = cy; for (let k = 1; k <= 8; k++) { const u = k / 8, v = 1 - u, q = move(v * v * ax + 2 * v * u * c.x1 + u * u * c.x + dx, v * v * ay + 2 * v * u * c.y1 + u * u * c.y); p.lineTo(q[0], q[1]) } cx = c.x; cy = c.y }
    else if (c.type === 'C') { const ax = cx, ay = cy; for (let k = 1; k <= 10; k++) { const u = k / 10, v = 1 - u, q = move(v ** 3 * ax + 3 * v * v * u * c.x1 + 3 * v * u * u * c.x2 + u ** 3 * c.x + dx, v ** 3 * ay + 3 * v * v * u * c.y1 + 3 * v * u * u * c.y2 + u ** 3 * c.y); p.lineTo(q[0], q[1]) } cx = c.x; cy = c.y }
    else p.closePath()
  }
  return p
}
