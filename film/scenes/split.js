// SPLIT it. (beats 80-84)   One word on a page of a notebook. The second notebook comes in from the right and its edge cuts the word lengthwise through the l; what lies
// on the dark sheet turns white, what lies on the light one is pushed along by the edge. Then the eye goes back, and it was the tablet with two notebooks side by side.
import { W, H, beat, prog, ease, lerp, clamp, smooth, spring } from '../lib/base.js'
import { device, drawIt, full, pin, IT } from '../lib/device.js'
import { appClip } from '../lib/appclip.js'
import { word } from '../lib/type.js'
import { standIn } from '../lib/standin.js'
let app, X, veil
const INK = '#171412', WHITE = '#F4F2EC', wd = () => word('Split', { font: 'anton', size: 292 }), COME = 80.6, CUT = 81.5, BACK = 82.75
/** Where the edges are at frame f (at 60 a second): [middle of the divider, edge of the light page, edge of the dark page]; before the split far to the right. */
function edges(f) { const k = X.fps / 60, i = clamp(f * k, 0, X.n - 1.001), a = Math.floor(i), u = i - a, v = (n, j) => X[n][j] ?? 1.12 + (n === 'l' ? -.014 : n === 'r' ? .014 : 0); return ['d', 'l', 'r'].map(n => lerp(v(n, a), v(n, a + 1), u)) }
/** The frame of the clip for a moment: the split comes in, its edge goes through the l on 81.5 and springs back; at 82 the divider is taken, goes to the left and comes back. */
function frame(b) {
  const m = X, k = 60 / X.fps
  if (b < 81.8 || m.far == null) return m.rest * k
  const go = ease.inOut(prog(b, 81.85, 82.27)) - ease.inOut(prog(b, 82.32, 82.78)); if (go <= 0) return m.rest * k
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
  blur: t => { const b = t / beat(1); return b > COME + .1 && b < CUT ? 14 : b > 81.9 && b < 82.25 || b > 82.35 && b < BACK + .1 ? 6 : b >= BACK + .1 && b < 83.6 ? 10 : 1 },
  draw(g, t, film) {
    const b = t / beat(1), f = frame(b), [, l, r] = edges(f), S = wd(), L = S.letters[2], left = IT.right - S.w, cut = left + L.x + L.w / 2, a = b - CUT, dpr = g.getTransform().a
    film.look = { ...film.look, vignette: lerp(.10, .16, prog(b, BACK, 84)), bloom: .1, fringe: .4, grain: .035 }
    const kick = a > 0 ? 9 * Math.exp(-7 * a) * Math.cos(20 * a) : 0, w = 3330, rest = X.r[X.rest]
    const p = { ...pin(full({ zoom: w / W }), app.aspect, [rest, .6906], [cut - 14, 557]) }; p.x -= kick; p.y -= 2150 * Math.max(0, rest - r) * prog(b, 81.8, 81.9)        // the dark page grows while it is given more room: the eye goes down with its stars
    // the second notebook: it starts beyond the right rim, comes faster and faster and stands on the blow
    const come = prog(b, COME, CUT), k = come * come * (1.6 - .6 * come), dark = (1 - k) * (W + 130 - (cut - 14))
    const seen = u => p.x + (u - .5) * p.w, R = seen(r) + dark, E = seen(l) + dark, n = Math.round(f), im = app.at(n, []).image, ih = p.w / app.aspect, y0 = p.y - ih / 2
    // everything together goes back at the end, letters and pages as one
    const back = ease.inOut(prog(b, BACK, 83.7)), s = Math.exp(Math.log(1420 / w) * back), s1 = 1420 / w, F = [(960 - s1 * p.x) / (1 - s1), (536 - s1 * p.y) / (1 - s1)]
    const go = c => { c.translate(F[0], F[1]); c.scale(s, s); c.translate(-F[0], -F[1]) }
    if (back > 0) device(g, app.at(n, []), { x: F[0] + s * (p.x - F[0]), y: F[1] + s * (p.y - F[1]), w: w * s }, { table: { lift: 0, color: [.80, .795, .785], sun: 1.1 }, glass: .5 })
    const near = 1 - smooth(prog(b, BACK, BACK + .4)); g.imageSmoothingQuality = 'high'
    if (near > 0) { g.save(); g.globalAlpha *= near; go(g)
      const cutTo = (from, to, fn) => { if (to <= from) return; g.save(); g.beginPath(); g.rect(from, -400, to - from, H + 900); g.clip(); fn(); g.restore() }
      // the end of a formula would stand cut off in the corner: empty lines of the same page over it
      const clean = (x, y, pw, ph, al) => { if (al <= 0) return; g.save(); g.globalAlpha *= al; g.beginPath(); g.rect(-300, -300, 600 + 300, 470); g.clip(); g.drawImage(im, 0, 0, im.width, im.height, x, y - 8 * .02875 * ph, pw, ph); g.restore() }
      if (b < CUT) { // the light page: first large and whole, then it makes room as in the app
        const q = ease.inOut(prog(b, COME, CUT)), wa = lerp(4030, 4000, prog(b, 80, COME)), wq = Math.exp(lerp(Math.log(wa), Math.log(w), q)), hq = wq / app.aspect, xa = 38 - .0655 * wa, xq = lerp(xa, p.x - p.w / 2, q), yq = lerp(557 - .6619 * wa / app.aspect, y0, q), rim = xq + X.l[X.rest] * wq
        g.fillStyle = 'rgb(240,239,234)'; g.fillRect(0, 0, W, H); cutTo(-200, rim - 1, () => { g.drawImage(im, xq, yq, wq, hq); clean(xq, yq, wq, hq, smooth(prog(b, 81.2, 81.45))) })
        cutTo(E, W + 200, () => { g.drawImage(im, p.x - p.w / 2 + dark, y0, p.w, ih) })
        if (dark > 1) { const sh = g.createLinearGradient(E - 90, 0, E, 0); sh.addColorStop(0, 'rgba(20,22,30,0)'); sh.addColorStop(1, 'rgba(20,22,30,.16)'); g.fillStyle = sh; g.fillRect(E - 90, 0, 90, H) }
      } else { // between two pictures of the clip the dark sheet is moved on with the divider, so that nothing jumps
        const x0 = p.x - p.w / 2, rn = edges(n)[2], dx = (r - rn) * p.w, z = (1 - r) / Math.max(.01, 1 - rn), top = p.y - .3875 * ih
        const page = (x, y, m, from, to) => cutTo(from, to, () => { g.drawImage(im, x, y, p.w * m, ih * m); if (from > E) { g.globalAlpha = 1; g.fillStyle = 'rgb(23,24,28)'; g.fillRect(x + .868 * p.w * m, y + .921 * ih * m, .1215 * p.w * m, .062 * ih * m) } })        // the little label with the number of the page is left out
        const left_ = (x, to) => { page(x, y0, 1, -200, to); cutTo(-200, E, () => clean(x, y0, p.w, ih, 1)) }
        if (Math.abs(dx) < .2) { left_(x0, R); page(x0, y0, 1, R, W + 900) } else { left_(x0, E); page(x0 + dx, y0, 1, E, R + 1); page(R + (x0 - seen(rn)) * z, top + (y0 - top) * z, z, R, W + 900) }
      }
      g.restore() }
    // ---- the word
    const push = Math.min(0, E - 14 - cut), v = b < CUT ? 0 : (edges(frame(b + .02))[1] - edges(frame(b - .02))[1]) * w / .04 / 1000        // the edge carries the left part with it
    const press = clamp((cut + push - 52) / (cut - left), .5, 1)        // and presses it together against the rim of the picture
    const letters = (c, color, from) => { c.fillStyle = color; for (const q of S.letters) if (q.i >= from) { const j = q.i - 2, z = a - .02 * j, hit = z > 0 && j > 0 ? 16 / j * Math.exp(-8 * z) * Math.sin(22 * z) : 0; c.save(); c.translate(left + q.x + hit, IT.base); c.fill(q.path); c.restore() } drawIt(c, { color }) }
    g.save(); go(g)
    if (push < 0) { // the edge has reached the l: from here on there are two parts
      g.save(); g.beginPath(); g.rect(-100, 0, E + 100, H); g.clip(); g.translate(cut + push, 0); g.scale(press, 1); g.translate(-cut, 0); g.beginPath(); g.rect(-900, 0, cut + 900, H); g.clip(); g.fillStyle = INK
      for (const q of S.letters) if (q.i <= 2) { const lag = q.i < 2 ? clamp(-v * .010, -.10, .10) : 0; g.save(); g.translate(left + q.x + q.w / 2, IT.base); g.transform(1, 0, lag, 1, 0, 0); g.translate(-q.w / 2, 0); g.fill(q.path); g.restore() } g.restore()
      g.save(); g.beginPath(); g.rect(cut, 0, W, H); g.clip() } else g.save()
    // black, and over it once more white, seen through one soft edge that travels with the edge of the dark sheet
    if (R > cut) letters(g, INK, push < 0 ? 2 : 0)
    if (R < W) { veil ||= film.canvas(16, 16); const pw = g.canvas.width, ph = g.canvas.height; if (veil.width !== pw) { veil.width = pw; veil.height = ph } const c = veil.getContext('2d'), soft = lerp(1, 46, clamp(dark / 160)); c.setTransform(1, 0, 0, 1, 0, 0); c.globalCompositeOperation = 'source-over'; c.clearRect(0, 0, pw, ph); c.setTransform(dpr, 0, 0, dpr, 0, 0); go(c); letters(c, WHITE, push < 0 ? 2 : 0)
      const m = c.createLinearGradient(R - soft, 0, R + soft, 0); m.addColorStop(0, 'rgba(0,0,0,0)'); m.addColorStop(1, '#000'); c.globalCompositeOperation = 'destination-in'; c.fillStyle = m; c.fillRect(-3000, -3000, 9000, 9000)
      if (push < 0) { g.save(); g.setTransform(1, 0, 0, 1, 0, 0); g.drawImage(veil, 0, 0); g.restore() } else { g.save(); g.setTransform(1, 0, 0, 1, 0, 0); g.drawImage(veil, 0, 0); g.restore() } }
    g.restore(); g.restore()
  },
}
