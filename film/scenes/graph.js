// PLOT it. (beats 72-76)
// The light goes out on the cut: the same table at night, the tablet the only lamp. The level line under the word becomes the graph: the wave runs out of the tablet over the table to the left
// edge, one curve with the one in the app (white on the night, blue on the glass); P, l, o, t stand on it, "it." stands on the one point that never moves, a zero of the sine. When the slider
// in the app is moved, the letters ride. First picture: a level line under "it." (y 565). Last picture: the wave swings up and throws the letters out of the picture, upwards.
import { W, H, beat, prog, ease, lerp, spring, clamp, smooth, wander } from '../lib/base.js'
import { word } from '../lib/type.js'
import { device, drawIt, full, mixPose, pin, IT, project } from '../lib/device.js'
import { appClip } from '../lib/appclip.js'
import { smear } from '../lib/smear.js'
import { ribbon } from '../lib/hand.js'
import { standInGraph } from '../lib/standin.js'
let app
const FOOT = 565, PAPER = '#F3F2ED'                                              // the curve goes through (960, FOOT)
const G = { ox: 1327.6, oy: 878.9, u: 97.49, from: 434 }                            // the graph in the clip, px of 2560 x 1600
/** Where the tablet lies at the moment t (hold ends in this pose). */
export const SEAT = t => { const n = prog(t, beat(71), beat(76)); return { x: 1712 + 25 * n, y: 645, w: 1290 + 50 * n, rx: .46, rz: -.075 + .02 * n, ry: 0 } }
// beat -> frame of the clip, and the a of each frame as the slider is pulled there
const KEYS = [[72, 8], [72.45, 22], [73.5, 86], [73.95, 92], [74.85, 155], [75.05, 162], [75.7, 203], [76, 209]]
const frame = b => { b = Math.round(b * beat(1) * 60) / 60 / beat(1); return at60(b) }
const at60 = b => { for (let i = 1; i < KEYS.length; i++) if (b <= KEYS[i][0]) { const [x, f] = KEYS[i - 1], [y, h] = KEYS[i]; return lerp(f, h, clamp((b - x) / (y - x))) } return 209 }
const pull = (f, a, z) => { const u = clamp((f - a) / (z - a)); return u ** 3 * (u * (6 * u - 15) + 10) }
const A = f => { const a = app.clip?.marks?.a; if (a) { const i = clamp(f, 0, a.length - 1.001), k = Math.floor(i); return lerp(a[k], a[k + 1], i - k) } return 1 + 1.5 * pull(f, 22, 85) - 2 * pull(f, 91, 154) + 1.5 * pull(f, 162, 202) }
export default {
  async load() { app = await appClip('graph', standInGraph, { turns: true }) },
  prepare: t => app.need(frame(t / beat(1))),
  shutter: 1 / 80,
  blur: t => { const b = t / beat(1); return b > 75.72 ? 1 : b > 72.6 && b < 73.4 || b > 74.1 && b < 74.75 ? 5 : 1 },
  draw(g, t, film) {
    film.look.fringe = .5; film.look.vignette = .3; const b = t / beat(1), f = frame(b), p = SEAT(t), asp = app.aspect, k = p.w / 2560
    device(g, { ...app.at(f, [A(f), 1, 1]), t: t * 6 }, p, { blur: 50, focus: [.3, .5], glass: .5, table: { lift: 0, color: [.105, .115, .15], sun: 1, tint: [1.62, 1.72, 1.98], spill: 1 } })
    // the wave: in the app as it is drawn there; to the left of it the same curve, longer and higher, as a wave that comes towards us. The change runs along it: far letters move later
    const at = (px, y) => project(p, asp, px / 2560, y / 1600), ph0 = (G.from - G.ox) / G.u, e0 = at(G.from, G.oy), e1 = at(G.from + 60, G.oy), slope = 60 / G.u / (e1[0] - e0[0]), tilt = (e1[1] - e0[1]) / (e1[0] - e0[0])
    const k1 = 2 * Math.PI / 1210, X0 = 960, len = e0[0] - X0, turns = -2, need = (ph0 - 2 * Math.PI * turns) / len, n = clamp((slope - k1) / Math.max(1e-6, need - k1) - 1, .05, 30)
    const start = b < 72 ? 0 : 1, front = (b - 72) * beat(1) * 2600                                            // the first swing runs out of the tablet
    const swing = X => { const far = e0[0] - X, late = far / 2600, a = A(at60((t - late) / beat(1))), on = smooth(clamp((front - far + 330) / 330)); return a * on * start }
    const throwUp = (X, dt = 0) => { const s = Math.max(0, (t + dt - beat(75.45)) - (e0[0] - X) / 6000); return s <= 0 ? 0 : 9500 * s * s }
    const phase = s => 2 * Math.PI * turns + len * (k1 * s + (slope - k1) * s ** (n + 1) / (n + 1))
    // seen flat, in the picture (left of the full stop, where the letters stand) ...
    const curve = X => { const s = clamp((X - X0) / len), ph = X >= X0 ? phase(s) : 2 * Math.PI * turns + (X - X0) * k1; return lerp(FOOT, e0[1], smooth(s)) - lerp(92, G.u * k * e0[2], smooth(clamp((X - 420) / (e0[0] - 420)))) * swing(X) * Math.sin(ph) }
    // ... and lying in the plane of the glass (where it meets the graph): from one to the other between full stop and graph
    let D = [-60, 700]; for (let i = 0; i < 12; i++) { const q = at(...D); D = [D[0] + (X0 - q[0]) / k, D[1] + (FOOT - q[1]) / k] }
    const lying = s => { const X = lerp(X0, e0[0], s), q = lerp(D[0], G.from, s); return at(q, lerp(D[1], G.oy, smooth(s)) - lerp(1.35, 1, smooth(s)) * G.u * swing(X) * Math.sin(phase(s))) }
    const pts = [], half = X => lerp(1.55, .85, smooth(clamp((X - 200) / (e0[0] - 200)))); for (let X = -30; X < X0; X += 5) pts.push([X, curve(X), half(X)])
    for (let i = 0; i <= 90; i++) { const s = i / 90, X = lerp(X0, e0[0], s), q = lying(s), m = smooth(clamp(s * 1.6)); pts.push([lerp(X, q[0], m), lerp(curve(X), q[1], m), half(X)]) }
    const path = new Path2D(); ribbon(path, pts, 2.6)
    { const c = [[0, 0], [2560, 0], [2560, 1600], [0, 1600]].map(q => at(...q)); const glass = new Path2D(); c.forEach(q => glass.lineTo(q[0], q[1])); glass.closePath()
      // the bar of tools floats above the page, the line goes on beneath it
      const bar = new Path2D(), r = 53, x = 34, y = 296, w = 107, h = 1020; for (const [cx, cy, a] of [[x + r, y + r, Math.PI], [x + w - r, y + r, 1.5 * Math.PI], [x + w - r, y + h - r, 0], [x + r, y + h - r, .5 * Math.PI]]) for (let i = 0; i <= 8; i++) bar.lineTo(...at(cx + r * Math.cos(a + i * Math.PI / 16), cy + r * Math.sin(a + i * Math.PI / 16)).slice(0, 2)); bar.closePath()
      const all = new Path2D(bar); all.rect(-100, -100, W + 200, H + 200); g.save(); g.clip(all, 'evenodd'); g.fillStyle = PAPER; g.fill(path); g.clip(glass); g.fillStyle = '#1E3A8F'; g.fill(path); g.restore(); g.save(); g.clip(bar); g.fillStyle = '#1E3A8F'; g.globalAlpha = .13; g.fill(path); g.restore() }
    // the letters stand on it
    const wd = word('Plot', { font: 'math-italic', size: 250 }), LEAN = .74, spot = []
    // from right to left along the line: in the hollow the heads come together, so the feet go apart
    { let X = IT.right - 6 - wd.letters[3].w / 2, last = null; X -= 95 * Math.max(0, LEAN * Math.atan2(curve(X + 22) - curve(X - 22), 44))          // where it tips towards "it." it keeps its distance
      for (let i = 3; i >= 0; i--) { const l = wd.letters[i]
        if (last) { const want = last.l.x + last.l.w / 2 - l.x - l.w / 2; let gone = 0, x = last.X; const r0 = last.r; for (let q = 0; q < 400; q++) { const r = LEAN * Math.atan2(curve(x + 20) - curve(x - 20), 40); if (gone >= want + 105 * Math.max(0, r - r0)) break; const y = curve(x), z = curve(x - 2); gone += Math.hypot(2, z - y); x -= 2 } X = x }
        const r = LEAN * Math.atan2(curve(X + 22) - curve(X - 22), 44); last = { l, X, r }; spot.push(last) } }
    const flying = b > 75.5
    smear(g, flying ? 26 : 1, 1 / 75, (c, dt) => { for (const { l, X, r } of spot) { const y = curve(X), up = throwUp(X, dt)
      c.save(); c.translate(X + up * .06, y - 10 - up); c.rotate(r + up * .0004 * (l.i - 1.2)); c.translate(-l.w / 2, 0); c.fillStyle = PAPER; c.fill(l.path); c.restore() } })
    drawIt(g, { color: PAPER })
  },
}
