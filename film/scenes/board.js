// STRETCH it. (beats 80-84)   The answer to "What if paper never ended?". A word is written on a whiteboard, quite near: idea. On 81.5 two fingertips pinch; the board goes out and out, and with it the letters of
// "Stretch" are pulled wide to the left, stems as thick as before. All that has come of the idea lies round it, the word a dot in its middle. On 82.5 the paper runs out over the edge of the tablet, over the table,
// and on 83 it is the whole picture: more on every side, cut off by nothing but the picture itself. "it." never moves. Last picture: the board from above, still going out a little (hard cut to `pdf`).
import { W, H, beat, prog, ease, lerp, clamp, smooth, spring } from '../lib/base.js'
import { device, daylight, drawIt, matrix, project, mixPose, IT } from '../lib/device.js'
import { appClip } from '../lib/appclip.js'
import { image } from '../lib/footage.js'
import { standIn } from '../lib/standin.js'
import { TABLE } from './write.js'
let app, all, A
const INK = '#171412'
// beat -> frame of the clip: the word is being written on 80, the ring round it, the fingers on 81.5, everything there at 82.8
function frame(b) {
  const m = A, p = [[79.9, m.touch + 18], [80.75, m.ring], [81.28, m.lift], [81.5, m.pinch]]
  if (b < 81.5) { for (let i = 1; i < p.length; i++) if (b <= p[i][0]) return lerp(p[i - 1][1], p[i][1], clamp((b - p[i - 1][0]) / (p[i][0] - p[i - 1][0]))) ; return m.pinch }
  return lerp(m.pinch, m.far, out(b))
}
const out = b => { const x = prog(b, 81.5, 82.85); return .82 * smooth(x) + .18 * ease.out(x) }
// ---- the letters: a line of one thickness, drawn; only what lies between the stems grows -------------------------------------------------------------------
const T = 18, Y0 = -T / 2, YX = -(134 - T / 2), YA = -(192 - T / 2), K = .5523
/** From (x, y) round a corner to (u, v): a quarter of an ellipse, first along x (h) or first along y (v). */
const corner = (c, x, y, u, v, first) => first === 'h' ? c.bezierCurveTo(x + (u - x) * K, y, u, v - (v - y) * K, u, v) : c.bezierCurveTo(x, y + (v - y) * K, u - (u - x) * K, v, u, v)
function letter(c, ch, w) {
  const M = (YX + Y0) / 2, q = (Y0 - YX) / 2, r = Math.min(w / 2, 62), top = YX
  if (ch === 'S') { const m = (YA + Y0) / 2 - 3, a = (m - YA) / 2, d = (Y0 - m) / 2; c.moveTo(w, YA + a * .92); corner(c, w, YA + a * .92, w - r, YA, 'v'); c.lineTo(r, YA); corner(c, r, YA, 0, YA + a, 'h'); corner(c, 0, YA + a, r, m, 'v'); c.lineTo(w - r, m); corner(c, w - r, m, w, m + d, 'h'); corner(c, w, m + d, w - r, Y0, 'v'); c.lineTo(r, Y0); corner(c, r, Y0, 0, Y0 - d * .92, 'h') }
  if (ch === 't') { const s = Math.min(w * .34, 26), k = Math.min(w - s, 40); c.moveTo(s, YA + 22); c.lineTo(s, Y0 - k); corner(c, s, Y0 - k, s + k, Y0, 'v'); c.lineTo(w + 3, Y0); c.moveTo(-6, top); c.lineTo(w + 3, top) }
  if (ch === 'r') { const k = Math.min(w, 54); c.moveTo(0, top - T / 2); c.lineTo(0, 0); c.moveTo(0, top + k); corner(c, 0, top + k, k, top, 'v'); c.lineTo(w + 3, top) }
  if (ch === 'e') { c.moveTo(0, M); c.lineTo(w, M); corner(c, w, M, w - r, top, 'v'); c.lineTo(r, top); corner(c, r, top, 0, M, 'h'); corner(c, 0, M, r, Y0, 'v'); c.lineTo(w + 1, Y0) }
  if (ch === 'c') { c.moveTo(w + 2, top); c.lineTo(r, top); corner(c, r, top, 0, M, 'h'); corner(c, 0, M, r, Y0, 'v'); c.lineTo(w + 2, Y0) }
  if (ch === 'h') { c.moveTo(0, YA - T / 2); c.lineTo(0, 0); c.moveTo(0, top + q); corner(c, 0, top + q, r, top, 'v'); c.lineTo(w - r, top); corner(c, w - r, top, w, top + q, 'h'); c.lineTo(w, 0) }
}
//        narrow, how much of the pull each one takes
const WORD = [['S', 27, 1.2], ['t', 20, .8], ['r', 16, .72], ['e', 27, 1.16], ['t', 20, .8], ['c', 23, 1.1], ['h', 27, 1.22]], SUM = WORD.reduce((a, l) => a + l[2], 0), LONG = 286
/** How far letter i is pulled at beat b: the first one, which the hand holds, goes ahead; the others follow like links of a chain. */
const pull = (b, i) => { const s = b - 81.5 - .05 * i; if (s <= 0) return 0; return ease.inOut(clamp(s / 1.02)) * (1 + .10 * Math.sin(clamp((s - .62) / .9) * Math.PI) ** 2) + .035 * clamp((b - 82.9) / 1.1) }
export function stretch(g, b) {
  const take = smooth(prog(b, 81.3, 81.5)) * (1 - smooth(prog(b, 81.5, 81.62))), ks = WORD.map((l, i) => pull(b, i)), w = WORD.map((l, i) => l[1] - 1.8 * take + LONG * l[2] / SUM * ks[i]), gap = i => T + 9 + 4 * ks[i]
  let x = IT.right - T / 2; const xs = []; for (let i = 6; i >= 0; i--) { x -= w[i]; xs[i] = x; if (i) x -= gap(i) }
  g.save(); g.strokeStyle = INK; g.lineWidth = T; g.lineJoin = 'round'; g.lineCap = 'butt'
  for (let i = 0; i < 7; i++) { g.save(); g.translate(xs[i], IT.base); g.beginPath(); letter(g, WORD[i][0], w[i]); g.stroke(); g.restore() }
  g.restore()
}
// ---- the paper -----------------------------------------------------------------------------------------------------------------------------------------------
/** The pose of the big sheet: in the plane of the screen, so that its point pt(0, 0) lies on the middle of the screen and a pt is as large as on the screen. */
function sheetPose(p, scale) {
  const [l, t, r, d] = A.area, k = p.w / 1280 * scale, a = (l + r) / 2 * k, y = -(t + d) / 2 * k, m = matrix({ rx: 0, ry: 0, rz: 0, ...p }), at = project(p, app.aspect, .5 + a / p.w, .5 - y / p.w * app.aspect)
  return { ...p, w: (r - l) * k, x: at[0], y: at[1], z: (p.z || 0) + m[6] * a + m[7] * y }
}
/** The edge of the paper: the screen, grown by e on every side. */
function outline(p, e, round) {
  const hw = p.w / 2 + e, hh = p.w / app.aspect / 2 + e, path = new Path2D(), at = (x, y) => project(p, app.aspect, .5 + x / p.w, .5 - y / p.w * app.aspect), r = Math.min(round, hh)
  const pts = []; for (const [sx, sy, a0] of [[1, 1, 0], [-1, 1, 1], [-1, -1, 2], [1, -1, 3]]) for (let i = 0; i <= 8; i++) { const a = (a0 + i / 8) * Math.PI / 2; pts.push(at(sx * (hw - r) + r * Math.cos(a), sy * (hh - r) + r * Math.sin(a))) }
  pts.forEach((q, i) => i ? path.lineTo(q[0], q[1]) : path.moveTo(q[0], q[1])); path.closePath(); return path
}
/** A fingertip on the bright glass: the light of the screen shines through it, warm, and one sees its ridges. It darkens nothing but the paper under it. */
function tip(g, x, y, a, r, turn) {
  if (a <= .01) return
  g.save(); g.globalCompositeOperation = 'multiply'; g.globalAlpha = .74 * a; g.translate(x, y); g.rotate(turn); g.scale(1, 1.24)
  const q = g.createRadialGradient(0, -r * .1, 0, 0, 0, r * 1.22); q.addColorStop(0, 'rgb(255,226,208)'); q.addColorStop(.45, 'rgb(253,200,174)'); q.addColorStop(.70, 'rgb(243,160,128)'); q.addColorStop(.82, 'rgb(240,152,122)'); q.addColorStop(1, 'rgba(255,214,196,0)'); g.fillStyle = q; g.beginPath(); g.arc(0, 0, r * 1.22, 0, 7); g.fill()
  g.beginPath(); g.arc(0, 0, r * .84, 0, 7); g.clip(); g.strokeStyle = 'rgba(206,92,62,.34)'; g.lineWidth = r * .045
  for (let i = 1; i < 9; i++) { const k = i * r * .118; g.beginPath(); g.moveTo(-k * 1.05, r); g.bezierCurveTo(-k * 1.25, r * .1, -k * .95, -k * .98 + r * .08, r * .03, -k + r * .08); g.bezierCurveTo(k * .95, -k * .98 + r * .08, k * 1.2, r * .15, k * 1.3, r); g.stroke() }
  g.restore()
}
export default {
  async load() { app = await appClip('board', c => standIn(c, 9, 1)); A = app.clip.marks; all = await image('data/board_all.jpg') },
  prepare: t => app.need(frame(t / beat(1))),
  shutter: 1 / 90,
  blur: t => { const b = t / beat(1); return b > 81.5 && b < 83.05 ? 8 : 1 },
  draw(g, t, film) {
    const b = t / beat(1), n = prog(b, 80, 84), f = frame(b), i = clamp(Math.round(f), 0, app.clip.n - 1), scale = A.scale[i] || A.scale.at(-1), go = ease.inOut(prog(b, 81.6, 83.15))
    film.look = { ...film.look, vignette: .12, bloom: .12, fringe: .4, grain: .035 }
    let p = mixPose({ x: 1470, y: 545, w: 786 + 16 * n, rx: .24, rz: .055, ry: -.06 }, { x: 1500, y: 560, w: 640, rx: 0, rz: 0, ry: 0 }, go); p.w *= 1 - .045 * smooth(prog(b, 82.9, 84.4)) / smooth(1.1 / 1.5)
    const e = 1750 * ease.in(prog(b, 82.42, 83.0)), cover = smooth(prog(b, 82.40, 82.56))
    if (e < 1700) device(g, app.at(f, []), p, { blur: 40 * (1 - go), focus: [.5, .5], table: { ...TABLE, color: [.845, .85, .855], sun: 1.05 } })
    if (cover > 0) {
      const path = outline(p, e, 10 + e * .12); g.save(); g.globalAlpha = cover
      if (e > .5 && e < 1700) { g.save(); g.shadowColor = 'rgba(28,30,44,.42)'; g.shadowBlur = 46 * g.getTransform().a; g.shadowOffsetY = 14 * g.getTransform().a; g.fillStyle = '#F4F3EF'; g.fill(path); g.restore() }
      if (e < 1700) g.clip(path); device(g, { image: all, slot: 'board_all', key: 'board_all', still: true }, sheetPose(p, scale), { frame: false, glass: 0 }); g.restore()
      if (e > 0) { g.save(); if (e < 1700) g.clip(path); daylight(g, { k: .36 * cover, t: t * 1.2, at: [120, 60], size: 1.25 }); g.restore() }
    }
    const fi = A.fingers[i], on = smooth(prog(b, 81.18, 81.42)) * (1 - smooth(prog(b, 82.36, 82.62)))
    if (on > 0) { const h = Array.isArray(fi) ? fi : A.fingers.find(Array.isArray), lift = 1 - smooth(prog(b, 81.18, 81.46)); for (const [x, y, s] of [[h[0], h[1], -1], [h[2], h[3], 1]]) { const q = project(p, app.aspect, x / 2560, y / 1600); tip(g, q[0] + s * 46 * lift, q[1] - s * 26 * lift, on, 33 + 9 * lift, s < 0 ? .95 : -2.2) } }
    stretch(g, b); drawIt(g, { color: INK })
  },
}
