// The last sheet of the film (beats 100-127): the sentence "Every ____ you have, / written by hand." as one line that makes room for what stands in it. Used by scenes/every.js and scenes/sign.js.
// All places are functions of the time: `at(t)` gives where every part of the sentence is, `sentence(g, t, move)` draws it (move(x, y) -> [x, y, w?] may bend every point of it).
import { W, H, beat, clamp, lerp, prog, smooth, ease, spring, wander, hash2 } from './base.js'
import { word } from './type.js'
import { drawHand, cutHand, hand, tipOf } from './hand.js'
import { paper } from './look.js'
export const S = 96, X = W / 2, BASE = 566, LEAD = 156, INK = '#191512', BLUE = '#1C327E', DEEP = '#0C1637', RED = '#B5372A', XH = S * .512
export const serif = t => word(t, { font: 'serif', size: S })
export const SP = S * .245                                             // the space between two words
/** A step of a value: goes over by `by` when the beat b comes. lead: how many beats earlier it lets go; f, d: how it swings. */
export const step = (t, b, by, f = 2.7, d = .74, lead = .14) => by * spring(t - beat(b - lead), f, d)
export const beats = t => t / beat(1)
/** Things a hair before the beat, there on the beat. */
export const come = (b, at, d = .16) => smooth(prog(b, at - d * .55, at + d * .45))
// ---------------------------------------------------------------- the paper: the colour of the icon's paper, light from the upper left; made once and kept
let sheet = null
/** the sheet as it was drawn last (a canvas) */
export const paperNow = () => sheet.c
export function ground(g, film, t, light = [.24, 1.1]) {
  const w = g.canvas.width, up = Math.round(rise(t) * 4) / 4, key = w + '|' + up
  if (!sheet || sheet.key !== key) { const c = sheet?.c && sheet.c.width === w ? sheet.c : film.canvas(w, w * 9 / 16), q = c.getContext('2d'); q.setTransform(w / W, 0, 0, w / W, 0, 0); paper(q, { color: [.957, .949, .921], light, rough: .40, move: [0, up * w / W] }); sheet = { key, c } }
  g.drawImage(sheet.c, 0, 0, W, H)
}
// ---------------------------------------------------------------- the gap: [beat, width, swings a second, damping, beats earlier]
export const HW = 7.05                                                 // size of his writing against the data
let gap = null, E, Y
/** widths: {beat: width} in order, given by the scene that knows the words. */
export function setGap(list) { gap = list }
export function load() {
  E = serif('Every'); Y = serif('you have,')
  // his line in three words, so that they stand a little nearer to each other than he wrote them
  for (const q of PARTS) cutHand(LINE2, q[1], q[2], q[0])
}
const G = t => { let w = gap[0][1]; for (let i = 1; i < gap.length; i++) w += step(t, gap[i][0], gap[i][1] - gap[i - 1][1], gap[i][2], gap[i][3], gap[i][4]); return w }
const UP = 112.42
/** Everything about the first line at the time t: x of "Every", of the gap, of "you have,", the width of the gap; y of its parts. */
export function line1(t) {
  const w = G(t), all = E.w + SP + w + SP + Y.w, x = X - all / 2
  return { x, gap: x + E.w + SP, w, you: x + E.w + SP + w + SP }
}
// the blows of the brass: on 100 the sheet is slapped down, 101-107 a push of the horns, 108-111.5 the eight blows. Everything takes them: the picture stands a hair too near and falls back.
export const BLOWS = [[100, 1.15], ...[101, 102, 103, 104, 105, 106, 107].map(b => [b, .16]), ...[0, 1, 2, 3, 4, 5, 6, 7].map(i => [108 + i / 2, .74 + .065 * i])]
export const hit = t => { let v = 0; for (const [b, a] of BLOWS) { const s = t - beat(b); if (s >= 0 && s < .5) v += a * Math.exp(-s * 17) } return v }
const side = t => { const i = Math.floor((beats(t) - 108) * 2); return i < 0 || i > 7 ? .3 : i % 2 ? 1 : -1 }
/** Puts the picture before the eye: a slow way towards the sheet until the music stops, and the blows. */
export function view(g, t) {
  const b = beats(t), h = hit(t), z = 1 + .034 * (1 - (1 - prog(b, 100, 112)) ** 2) + .012 * smooth(prog(b, 116.2, 120.5)) + .036 * h
  g.translate(X, H / 2); g.rotate(.0028 * h * side(t)); g.scale(z, z); g.translate(-X, -H / 2)
}
// the verse: three steps down (poem)
export const stair = t => step(t, 103, 1, 2.5, .72, .1) - step(t, 104, 1, 2.9, .8, .16)
const LINE = 138
/** The sheet is pushed up to make room for the second line: paper and all. */
export const rise = t => -(LEAD / 2 + 4) * ease.inOut(prog(beats(t), UP - .22, UP + .26))
export const base1 = t => BASE + rise(t)
// ---------------------------------------------------------------- the second line: all of it by hand
const LINE2 = 'byhand1', PARTS = [['wr_', 0, 9, 112.72, 113.92, 0], ['by_', 10, 11, 114.12, 114.44, 35], ['hand_', 12, 15, 114.55, 115.30, 30]]
export const line2 = t => { const y = base1(t) + LEAD; let x = 0; const at = PARTS.map(q => { x += q[5]; const a = x; x += hand(q[0]).w * HW; return a }), all = x + 20, x0 = X - all / 2; return { at: at.map(v => v + x0), y, stop: x0 + all - 4 } }
export const STOP = 8.6, STOPB = 115.5
export const stopAt = t => { const l = line2(t); return [l.stop, l.y - STOP * .72] }
/** A gentle blow that runs through the lines when the drop lands . */
const shock = (t, x, y) => { const [sx, sy] = stopAt(t), d = Math.hypot(x - sx, y - sy), s = t - beat(STOPB) - d / 5200; return s <= 0 ? 0 : 3.4 * Math.exp(-s * 13) * Math.sin(s * 62) * Math.exp(-d / 620) }
/** The outline of a letter with every point sent through move(x, y); lines and curves are cut into pieces of a few pixels, so that they can be bent and drawn out. */
export function flow(cmds, move, x0 = 0, y0 = 0, piece = 5) {
  const p = new Path2D(); let ax = 0, ay = 0, sx = 0, sy = 0
  const run = (n, f) => { for (let k = 1; k <= n; k++) { const [x, y] = f(k / n), q = move(x + x0, y + y0); p.lineTo(q[0], q[1]) } }, many = d => Math.max(2, Math.ceil(d / piece)), to = (x, y) => { const bx = ax, by = ay; run(many(Math.hypot(x - bx, y - by)), u => [lerp(bx, x, u), lerp(by, y, u)]); ax = x; ay = y }
  for (const c of cmds) {
    if (c.type === 'M') { const q = move(c.x + x0, c.y + y0); p.moveTo(q[0], q[1]); ax = sx = c.x; ay = sy = c.y } else if (c.type === 'L') to(c.x, c.y)
    else if (c.type === 'Q') { const bx = ax, by = ay; run(many(Math.hypot(c.x1 - bx, c.y1 - by) + Math.hypot(c.x - c.x1, c.y - c.y1)), u => { const v = 1 - u; return [v * v * bx + 2 * v * u * c.x1 + u * u * c.x, v * v * by + 2 * v * u * c.y1 + u * u * c.y] }); ax = c.x; ay = c.y }
    else if (c.type === 'C') { const bx = ax, by = ay; run(many(Math.hypot(c.x1 - bx, c.y1 - by) + Math.hypot(c.x2 - c.x1, c.y2 - c.y1) + Math.hypot(c.x - c.x2, c.y - c.y2)), u => { const v = 1 - u; return [v ** 3 * bx + 3 * v * v * u * c.x1 + 3 * v * u * u * c.x2 + u ** 3 * c.x, v ** 3 * by + 3 * v * v * u * c.y1 + 3 * v * u * u * c.y2 + u ** 3 * c.y] }); ax = c.x; ay = c.y }
    else { to(sx, sy); p.closePath() }
  }
  return p
}
/** printed letters: pressed a little into the paper, so their lower right edge catches the light */
export const EDGE = [1.15, 1.35]
const place = (g, wd, xOf, y, color, t, move, a = 1, edge = 1) => {
  for (const l of wd.letters) {
    if (l.ch === ' ') continue
    const x = xOf(l), dy = shock(t, x, y), p = move ? flow(l.cmds, move, x, y + dy) : l.path
    g.save(); g.globalAlpha *= a; if (!move) { g.translate(x, y + dy); if (edge > .01) { g.save(); g.globalCompositeOperation = 'source-over'; g.globalAlpha *= .75 * edge; g.fillStyle = '#fff'; g.translate(...EDGE); g.fill(p); g.restore() } } g.fillStyle = color; g.fill(p); g.restore()
  }
}
/** "Every" and "you have,": the letters nearest to the gap feel it first, the others are drawn after. */
export function line(g, t, { move = null, a = 1, color = INK, edge = 1 } = {}) {
  const st = stair(t), y = base1(t)
  place(g, E, l => line1(t - .0055 * (4 - l.i)).x + l.x, y - LINE * st, color, t, move, a, edge)
  place(g, Y, l => line1(t - .0045 * l.i).you + l.x, y + LINE * st, color, t, move, a, edge)
}
/** Written in ink: blue, wet and shining where the pen has just been. */
export function wetHand(g, name, { x, y, scale = HW, p = 1, move = null, dry = 0, a = 1, color = BLUE, width = 1.42 }) {
  if (p <= 0) return
  const mv = move && ((px, py) => { const m = move(x + px * scale, y + py * scale); return [(m[0] - x) / scale, (m[1] - y) / scale, m[2]] })
  drawHand(g, name, { x, y, scale, width, color, p, a, move: mv })
  if (dry < 1 && !move) for (let i = 0; i < 5; i++) { const z = p - .06 * i; if (z <= 0) break; drawHand(g, name, { x, y, scale, width: width * (1 + .10 * (1 - i / 5)), color: DEEP, a: .30 * (1 - i / 5) * (1 - dry), from: Math.max(0, z - .06), p: z }) }
}
/** A pen that slows down at the turns and hurries on the way: part of the way for a part of the time. */
export const pace = k => { const e = .72 * ease.inOut(k) + .28 * k; return clamp(e) }
/** His word in the gap, once it is whole (from the last blow on; before that lib/words.js writes it), and the second line. */
export const HX = 11                                                   // where his word begins in the gap
export function written(g, t, { move = null } = {}) {
  const b = beats(t), l = line1(t), y = base1(t)
  if (b >= 112) wetHand(g, 'thought', { x: l.gap + HX, y: y + 1 + shock(t, l.gap + 200, y), move, dry: prog(b, 111.9, 113) })
  if (b < 112.6) return
  const m = line2(t); PARTS.forEach((q, i) => { if (b > q[3]) wetHand(g, q[0], { x: m.at[i], y: m.y + shock(t, m.at[i] + 100, m.y), p: pace(prog(b, q[3], q[4])), move, dry: prog(b, q[4], q[4] + 1.1) }) })
}
/** The full stop: falls from near the eye (large, out of focus), lands on 115.5, spreads, settles. */
export function stop(g, t) {
  const s = t - beat(STOPB), [x, y] = stopAt(t)
  if (s < -.24) return
  if (s < 0) { // in the air: h = how near to the eye
    const k = 1 + s / .24, h = 1 - k * k, z = 1 / (1 - h * .86), px = X + (x - X) * z, py = H / 2 + (y - H / 2) * z, r = STOP * .92 * z, bl = 15 * h * z ** .6
    g.save(); g.globalAlpha *= .20 * k ** 2; g.filter = `blur(${(2 + 34 * h).toFixed(1)}px)`; g.fillStyle = '#2A2622'; g.beginPath(); g.arc(x + 150 * h, y + 120 * h, STOP * (1 + h * 1.6), 0, 7); g.fill(); g.restore()
    g.save(); g.globalAlpha *= clamp(1.25 - h * .75); if (bl > .4) g.filter = `blur(${bl.toFixed(1)}px)`; g.fillStyle = DEEP; g.beginPath(); g.arc(px, py, r, 0, 7); g.fill(); g.restore()
    return
  }
  dot(g, x, y, STOP * (1 + .55 * Math.exp(-s * 15) * Math.cos(s * 38)), Math.exp(-s * 2.6))
}
/** The drop lying on the paper: wet = how much it still shines. */
export function dot(g, x, y, r, wet = 0, color = DEEP) {
  g.save(); g.fillStyle = color; g.beginPath(); g.arc(x, y, r, 0, 7); g.fill()
  if (wet > .02) { g.globalAlpha *= wet * .8; g.globalCompositeOperation = 'source-over'; g.strokeStyle = '#DCE4F4'; g.lineCap = 'round'; g.lineWidth = r * .17; g.beginPath(); g.arc(x, y, r * .6, Math.PI * 1.08, Math.PI * 1.46); g.stroke() }
  g.restore()
}
