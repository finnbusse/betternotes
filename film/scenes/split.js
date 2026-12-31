// SPLIT it. (beats 80-84)   One word, black, before a page out of focus. The second notebook comes in from the right, stops at the l and cuts it lengthwise; what lies
// on the dark sheet turns white, what lies on the light one is pushed along by the edge. The full stop is a star among the stars.
import { W, H, beat, prog, ease, lerp, clamp, smooth, spring } from '../lib/base.js'
import { drawIt, full, pin, IT } from '../lib/device.js'
import { appClip } from '../lib/appclip.js'
import { word } from '../lib/type.js'
import { standIn } from '../lib/standin.js'
let app, X
const INK = '#171412', WHITE = '#F4F2EC', wd = () => word('Split', { font: 'anton', size: 292 })
/** Where the edges are at frame f (at 60 a second): [middle of the divider, edge of the light page, edge of the dark page]; before the split far to the right. */
function edges(f) { const k = X.fps / 60, i = clamp(f * k, 0, X.n - 1.001), a = Math.floor(i), u = i - a, v = (n, j) => X[n][j] ?? 1.12 + (n === 'l' ? -.014 : n === 'r' ? .014 : 0); return ['d', 'l', 'r'].map(n => lerp(v(n, a), v(n, a + 1), u)) }
/** The frame of the clip for a moment: the split comes in, its edge goes through the l on 81.5 and springs back; at 82 the divider is taken, goes to the left and comes back. */
function frame(b) {
  const m = X, k = 60 / X.fps
  if (b < 82) return clamp(m.in1 * k - (81.5 - b) * 40, 0, m.rest * k)
  if (m.far == null) return m.rest * k
  const go = ease.inOut(prog(b, 82, 82.62)) - ease.inOut(prog(b, 82.85, 83.55)); if (go <= 0) return m.rest * k
  const want = lerp(X.d[m.rest], Math.max(X.d[m.rest] - .042, X.d[m.far]), go); let i = m.rest; while (i < m.far && X.d[i + 1] > want) i++
  return (i + clamp((X.d[i] - want) / Math.max(1e-5, X.d[i] - (X.d[i + 1] ?? 0)))) * k
}
export default {
  async load() {
    X = await (await fetch('data/split_x.json')).json(); app = await appClip('split', c => standIn(c, 9, 1))        // split_x.json: made by tools/teiler.py out of the frames of the clip
    const still = (n, e) => X.d.findIndex((d, i) => d != null && Array.from({ length: n }, (_, k) => X.d[i + k + 1] ?? 9).every(v => Math.abs(v - d) < e))
    X.in1 = still(6, .0025); X.rest = still(12, .0006); const low = Math.min(...X.d.filter(d => d != null)); if (low < X.d[X.rest] - .03) X.far = X.d.indexOf(low)
  },
  prepare: t => app.need(frame(t / beat(1))),
  blur: t => { const b = t / beat(1); return b > 80.95 && b < 81.5 || b > 82.05 && b < 82.6 || b > 82.9 && b < 83.5 ? 8 : 1 },
  draw(g, t, film) {
    const b = t / beat(1), f = frame(b), [, l, r] = edges(f), S = wd(), L = S.letters[2], left = IT.right - S.w, cut = left + L.x + L.w / 2, a = b - 81.5
    film.look = { ...film.look, vignette: .10, bloom: .1, fringe: .4, grain: .035 }
    const kick = a > 0 ? 9 * Math.exp(-7 * a) * Math.cos(20 * a) : 0, w = lerp(3330, 3210, prog(b, 80, 84))
    const p = { ...pin(full({ zoom: w / W }), app.aspect, [X.r[X.rest], .664], [cut - 14, 500]) }; p.x -= kick; p.y -= 2150 * Math.max(0, X.r[X.rest] - r) * prog(b, 81.95, 82.05)        // the dark page grows while it is given more room: the eye goes down with its stars
    const seen = u => p.x + (u - .5) * p.w, R = seen(r), E = seen(l)
    // a page far out of focus, until the edge of the second one comes: then the lens finds it. Between two pictures of the clip the dark sheet is moved on with the divider, so that nothing jumps
    const soft = 1 - smooth(prog(b, 81.12, 81.5)), n = Math.round(f), im = app.at(n, []).image, ih = p.w / app.aspect, dx = r < 1 ? (r - edges(n)[2]) * p.w : 0; g.imageSmoothingQuality = 'high'
    g.save(); if (soft > .02) g.filter = `blur(${(34 * soft ** 1.4 * g.getTransform().a).toFixed(1)}px)`
    const rn = edges(n)[2], z = (1 - r) / Math.max(.01, 1 - rn), top = p.y - .3875 * ih
    const page = (x, y, k, from, to) => { g.save(); if (to > from) { g.beginPath(); g.rect(from, -200, to - from, H + 400); g.clip() } g.drawImage(im, x, y, p.w * k, ih * k)
      if (r < .86 && k !== 0) { g.fillStyle = 'rgb(23,24,28)'; g.fillRect(x + .868 * p.w * k, y + .921 * ih * k, .1215 * p.w * k, .062 * ih * k) } g.restore() }        // the little label with the number of the page is left out
    const x0 = p.x - p.w / 2, y0 = p.y - ih / 2
    if (Math.abs(dx) < .2 || soft > .35) page(x0, y0, 1); else { page(x0, y0, 1, -200, E); page(x0 + dx, y0, 1, E, R + 1); page(R + (x0 - seen(rn)) * z, top + (y0 - top) * z, z, R, W + 200) }
    g.restore()
    if (soft > 0) { g.globalAlpha = .34 * soft; g.fillStyle = '#F6F4EE'; g.fillRect(0, 0, W, H); g.globalAlpha = 1 }
    const push = Math.min(0, E - 14 - cut), v = (edges(frame(b + .02))[1] - edges(frame(b - .02))[1]) * w / .04 / 1000        // the edge carries the left part with it
    const press = clamp((cut + push - 52) / (cut - left), .5, 1)        // and presses it together against the rim of the picture
    const part = (from, to, color, side) => { g.save(); g.beginPath(); g.rect(from, 0, to - from, H); g.clip(); g.fillStyle = color
      if (side < 0) { g.save(); g.translate(cut + push, 0); g.scale(press, 1); g.translate(-cut, 0); g.beginPath(); g.rect(-900, 0, cut + 900, H); g.clip(); for (const q of S.letters) if (q.i <= 2) { const lag = q.i < 2 ? clamp(-v * .010, -.10, .10) : 0; g.save(); g.translate(left + q.x + q.w / 2, IT.base); g.transform(1, 0, lag, 1, 0, 0); g.translate(-q.w / 2, 0); g.fill(q.path); g.restore() } g.restore() }
      else { g.save(); g.beginPath(); g.rect(cut, 0, W, H); g.clip(); for (const q of S.letters) if (q.i >= 2) { const j = q.i - 2, z = a - .02 * j, hit = z > 0 && j ? 16 / j * Math.exp(-8 * z) * Math.sin(22 * z) : 0; g.save(); g.translate(left + q.x + hit, IT.base); g.fill(q.path); g.restore() } g.restore(); drawIt(g, { color }) }
      g.restore() }
    const e = Math.max(R, 0)
    part(-100, Math.min(e, W + 100), INK, -1); part(-100, Math.min(e, W + 100), INK, 1); if (e < W) part(e, W + 100, WHITE, 1)
  },
}
