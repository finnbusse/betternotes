// SHAPE it. (beats 68-72)
// The page of the app fills the picture; on it, by the same pen, a rough triangle and the crooked letters S H A P E, all on one ground line. The pen rests - on 69.5 all of it snaps: the triangle in
// the app, and the letters, each with the fine circles and squares it is built on. On 70 the top corner of the triangle is pulled: the whole word leans with it. Then the letters fall flat into one
// level line, and that line runs into the ground side of the triangle: one line through the whole picture (y 565), which is the line `graph` begins with, at night.
// First picture: white squared page, "it.", the first crooked strokes. Last picture: one level black line from the left edge under "it." into the triangle.
import { beat, prog, ease, lerp, spring, wander, clamp } from '../lib/base.js'
import { device, daylight, drawIt, full, pin, IT } from '../lib/device.js'
import { appClip } from '../lib/appclip.js'
import { line, arc, chain, points, stroke } from '../lib/strokes.js'
import { smear } from '../lib/smear.js'
import { standInTriangle } from '../lib/standin.js'
let app, tip, KEYS
const B = IT.base, T = B - 208, INK = '#1B1A19', LW = 17, M = T + 104, GROUND = 565, LEFT = 1120
// the letters: strokes, and the fine construction under them
const L = {
  S: { x: 66, s: [chain(arc(50, T + 52, 52, -28, -180), arc(50, T + 52, 52, -180, -270)), arc(50, T + 156, 52, -90, 152)], fine: [['o', 50, T + 52, 52], ['o', 50, T + 156, 52]] },
  H: { x: 196, s: [line(0, T, 0, B), line(96, T, 96, B), line(0, M, 96, M)], fine: [['r', 0, T, 96, 208], ['l', 0, T, 96, B], ['l', 0, B, 96, T]] },
  A: { x: 316, s: [line(0, B, 104, T), line(104, T, 208, B), line(208, B, 0, B)], fine: [['l', 104, T, 104, B], ['o', 104, B - 78, 130]] },
  P: { x: 552, s: [line(0, B, 0, T), chain(line(0, T, 14, T), arc(14, T + 54, 54, -90, 90), line(14, T + 108, 0, T + 108))], fine: [['o', 14, T + 54, 54], ['l', 14, T + 54, 68, T + 54]] },
  E: { x: 652, s: [line(0, T, 0, B), line(0, T, 60, T), line(0, M, 50, M), line(0, B, 60, B)], fine: [['r', 0, T, 104, 104], ['r', 0, M, 104, 104]] },
}
// The triangle comes from the clip, px of 2560 x 1600; its ground side is put on the ground line of the word, on a larger sheet of the same squared paper (all of it the clip's own pixels)
const TL = [1388, 1294], TT = [1854, 486], TR = [2320, 1294], P = 42.509, K = .69, ZOOM = 1.12, SP = [1280 + (LEFT - 960) / (.75 * ZOOM), 800 + (GROUND - 540) / (.75 * ZOOM)]
let sheet, was
const paper = s => {
  if (!app.real) return s
  if (!sheet) { sheet = document.createElement('canvas'); sheet.width = 2560; sheet.height = 1600 }
  if (was !== s.key) { was = s.key; const c = sheet.getContext('2d'), im = s.image, q = im.width / 2560, put = (x, y, w, h, dx = 0, dy = 0) => c.drawImage(im, x * q, y * q, w * q, h * q, SP[0] + (x + dx - TL[0]) * K, SP[1] + (y + dy - TL[1]) * K, w * K, h * K)
    c.imageSmoothingQuality = 'high'; c.fillStyle = '#fff'; c.fillRect(0, 0, 2560, 1600)
    const x0 = 216.7, y0 = 209.4, nx = 24, ny = 28; for (let i = -3; i <= 3; i++) for (let j = -3; j <= 3; j++) put(x0, y0, nx * P, ny * P, i * nx * P, j * ny * P)
    put(x0 + 25 * P, y0 + 3 * P, 27 * P, 25 * P) }
  return { image: sheet, key: 'sheet' + s.key, slot: 'app' }
}
const frame = t => raw(Math.round(t * 60) / 60)
const raw = t => { const b = t / beat(1); for (let i = 1; i < KEYS.length; i++) if (b <= KEYS[i][0]) { const [x, f] = KEYS[i - 1], [y, h] = KEYS[i]; return lerp(f, h, clamp((b - x) / (y - x))) } return KEYS.at(-1)[1] }
export default {
  async load() {
    app = await appClip('hold', standInTriangle, { turns: true }); const m = app.clip?.marks || { touch: 18, rest: 76, pull: 138, pulled: 176 }
    tip = m.tip; KEYS = [[67.95, m.touch], [69.2, m.rest + 4], [69.46, 100], [69.5, 103], [69.62, 110], [69.9, m.pull - 2], [70.0, m.pull + 4], [70.5, m.pulled], [72, m.pulled + 40]]
  },
  prepare: t => app.need(frame(t)),
  draw(g, t, film) {
    film.look.fringe = .5; film.look.vignette = .08
    const b = t / beat(1), f = frame(t), n = prog(b, 68, 72), thump = .010 * Math.exp(-(b - 69.5) * 7) * (b >= 69.5 ? 1 : 0), q0 = spring(t - beat(69.5), 3.4, .42), out = ease.inOut(prog(b, 71.4, 71.95))
    const S = paper(app.at(f, [ease.inOut(prog(b, 67.9, 69)), q0, 140 * spring(t - beat(70), 1.5, .62), 0, prog(b, 69.55, 69.9)]))
    const p = pin({ ...full({ zoom: ZOOM * (1 + .035 * ease.out(n) + thump) }), rx: .05 }, app.aspect, [SP[0] / 2560, SP[1] / 1600], [LEFT, GROUND])
    device(g, S, p, { blur: 30, focus: [.6, .5], glass: .8 })
    daylight(g, { k: .86, t: t * 9, at: [40 + 26 * n, 60], shade: [.835, .87, .935] })
    // how far the top corner of the triangle has been pulled, in heights of the triangle; the word follows like something with weight
    const drag = u => { const i = clamp(raw(u), 0, tip.length - 1); if (i < 139) return 0; if (i > 176) return .426; const a = tip[Math.floor(i)][0], z = tip[Math.ceil(i)][0]; return .426 * clamp((lerp(a, z, i % 1) - tip[138][0]) / (tip[176][0] - tip[138][0])) }
    const letters = (g, dt) => {
      const u = t + dt, b = u / beat(1), q = spring(u - beat(69.5), 3.4, .42), fine = prog(b, 69.5, 69.62) * (1 - prog(b, 70.9, 71.25)), v = u - beat(70.55)
      const pull = tip ? .6 * drag(u - .02) + .4 * drag(u - .08) + (v > 0 ? .06 * Math.sin(v * 17) * Math.exp(-v * 5) : 0) : .42 * spring(u - beat(70), 1.5, .62)
      const lean = .84 * pull, tall = 1 + .084 * pull / .426, flat = 1 - ease.inOut(prog(b, 71.1, 71.75)), G = lerp(B, GROUND, 1 - flat)
      const mv = l => (x, y) => { const h = (B - y) * tall * flat; return [66 + (l.x + x - 66) * (1 - .036 * pull / .426) + (h - 104 * flat) * lean, G - h] }          // taller = a little narrower: the slanting E keeps its distance from "it."
      if (fine > 0) for (const l of Object.values(L)) { g.save(); g.strokeStyle = '#2F4FC0'; g.globalAlpha = .85 * fine; g.lineWidth = 2.2; const Q = mv(l), grow = ease.out(prog(b, 69.5, 70.0))
        const P = f => { g.beginPath(); for (let k = 0; k <= 60; k++) { const a = f(k / 60 * grow), z = Q(a[0], a[1]); k ? g.lineTo(...z) : g.moveTo(...z) } g.stroke() }
        for (const f of l.fine) f[0] === 'o' ? P(arc(f[1], f[2], f[3], -90, 270)) : f[0] === 'l' ? P(line(f[1], f[2], f[3], f[4])) : P(chain(line(f[1], f[2], f[1] + f[3], f[2]), line(f[1] + f[3], f[2], f[1] + f[3], f[2] + f[4]), line(f[1] + f[3], f[2] + f[4], f[1], f[2] + f[4]), line(f[1], f[2] + f[4], f[1], f[2])))
        g.restore() }
      let i = 0
      for (const l of Object.values(L)) for (const f of l.s) {
        i++; const from = 67.86 + i * .055, p = ease.out(prog(b, from, from + .5))
        if (p > 0) stroke(g, points(f, { p, q, seed: i * 3 + 2, wild: 11, off: [6 * wander(i, 3), 6 * wander(i, 4), .10 * wander(i, 5)], move: mv(l) }), lerp(LW, 9, 1 - flat), INK)
      }
    }
    smear(g, b > 69.5 && b < 69.66 || b > 70.03 && b < 70.62 || b > 71.12 && b < 71.75 ? 14 : 1, 1 / 80, letters)
    // the one line: to the left edge, and on under "it." along the ground side of the triangle out of the picture
    if (out > 0) { g.fillStyle = INK; const x0 = lerp(66, -20, out), x1 = lerp(712, 1950, ease.inOut(prog(b, 71.4, 71.97))); g.fillRect(x0, GROUND - 4.5, x1 - x0, 9) }
    drawIt(g, { color: '#171412', dot: '#0C1637' })
  },
}
