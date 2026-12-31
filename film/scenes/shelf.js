// KEEP it. (beats 90-96)   The notebook closes and stands among the others; the pages rise from the glass, one of them comes to us until it is all we see - and then
// the eye goes back, and it hangs in the light among all the pages there are, in rank and file, as far as one can see.
import { W, H, beat, prog, ease, lerp, clamp, smooth, hash, noise2, spring } from '../lib/base.js'
import { field, quat, qmul, qmix } from '../lib/field.js'
import { device, drawIt, matrix, IT } from '../lib/device.js'
import { appClip } from '../lib/appclip.js'
import { leaves, strong } from '../lib/leaves.js'
import { word } from '../lib/type.js'
import { standIn } from '../lib/standin.js'
let F, sheets, app, open, thumbs
const LAND = 92, ASP = 1.4156
// ---------------------------------------------------------------- the hall
const DX = 4.5, DY = 4.1, DZ = 5.4, Z0 = .736, ZEND = 24, U0 = .5, V0 = .5405, EY = (.5 - V0) * ASP
/** Pages that pass near the eye: [beat at which they come into the picture, side x, y, page, turned] */
const NEAR = [[92.55, 1.55, .55, 'mountain', -.28], [92.85, -1.75, -.35, 'philosophy', .30], [93.2, 1.15, -1.75, 'biology', -.1], [93.5, -2.35, 1.0, 'music', .32], [93.85, 2.5, .15, 'travel', -.30], [94.25, -2.2, -1.25, 'geometry', .22], [94.7, 1.9, 1.75, 'dream', -.2], [95.1, -2.7, .35, 'chemistry', .3], [95.32, -2.5, -1.25, 'english', .26], [95.5, 2.55, -1.2, 'waves', -.24], [95.72, 1.35, 1.6, 'light', -.16]]
/** How far the eye is from the first page. */
const away = b => { const u = prog(b, LAND, 96), k = u < .18 ? u * u / .36 : u - .09; return Z0 * Math.exp(Math.log(ZEND / Z0) * (1 - (1 - k / .91) ** 1.75)) }
/** The eye: it goes back and at the same time to the left and up, always looking at the full stop; so the rows slide past each other and the light stands beside the page. */
const YAW = .205, PITCH = .088
function eyeAt(b) {
  const z = away(b), s = smooth(prog(b, 92.5, 96)) * .55 + .45 * prog(b, 92.5, 96) ** 1.5, a = -(window.P?.yaw ?? YAW) * s, h = (window.P?.pitch ?? PITCH) * s, f = [-Math.sin(a) * Math.cos(h), -Math.sin(h), -Math.cos(a) * Math.cos(h)]
  const n = Math.hypot(f[0], f[2]), right = [-f[2] / n, 0, f[0] / n], up = [right[1] * f[2] - right[2] * f[1], right[2] * f[0] - right[0] * f[2], right[0] * f[1] - right[1] * f[0]]
  return { z, f, right, up, a, h, eye: [-f[0] * z, EY - f[1] * z, -f[2] * z] }
}
const seen = (c, x, y, z) => { const X = x - c.eye[0], Y = y - c.eye[1], Z = z - c.eye[2], d = v => X * v[0] + Y * v[1] + Z * v[2]; return [d(c.right), d(c.up), d(c.f)] }
function hall() {
  const r = [], light = F.names.map((n, i) => i).filter(i => F.names[i] !== 'astronomy')
  for (let k = 5; k > -9; k--) { const z = k * DZ, d = ZEND + 1 - z, nx = Math.ceil((.376 * 1.78 * d + 1) / DX), ny = Math.ceil((.376 * d + 1) / DY), ex = Math.ceil(Math.abs(z) * YAW / DX) + 1, ey = Math.ceil(Math.abs(z) * PITCH / DY) + 1
    for (let i = -nx - (z > 0 ? ex : 1); i <= nx + (z > 0 ? 1 : ex); i++) for (let j = -ny - (z > 0 ? 1 : ey); j <= ny + (z > 0 ? ey : 1); j++) { if (!i && !j) continue; const n = (k + 40) * 1e4 + (i + 50) * 100 + j + 50
      const tex = hash(n + 9e5) < .025 ? F.names.indexOf('astronomy') : light[(((k * 5 + i * 7 + j * 3) % light.length) + light.length) % light.length]
      r.push({ x: i * DX + (hash(n) - .5) * .55, y: EY + j * DY + (hash(n + 1e5) - .5) * .4, z: z + (hash(n + 2e5) - .5) * 1.2, tex, spine: F.spines[tex], h: hash(n + 4e5), h2: hash(n + 5e5), h3: hash(n + 6e5) }) } }
  // a page comes into the picture where its edge crosses the frame
  NEAR.forEach(([b, x, y, name, yaw], i) => { const tex = Math.max(0, F.names.indexOf(name)), d = Math.max((Math.abs(x) - .45) / .668, (Math.abs(y) - .6) / .376); const c = eyeAt(b), at = n => c.eye[n] + x * c.right[n] + y * c.up[n] + d * c.f[n]; r.push({ x: at(0), y: at(1), z: at(2), tex, spine: F.spines[tex], h: hash(i + 77), h2: hash(i + 78), h3: hash(i + 79), yaw }) })
  return r
}
function pages(b, cam) {
  const t = b * .667, ph = F.names.indexOf('physics'), out = [{ p: [0, 0, 0], q: [0, 0, 0, 1], s: 1, tex: -1, near: 2, spine: F.spines[ph] }]
  for (const o of sheets) {
    const [cx, cy, d] = seen(cam, o.x, o.y, o.z); if (d < .3 || Math.abs(cx) > .7 * d + 1.6 || Math.abs(cy) > .39 * d + 1.6) continue
    const flow = noise2(o.x * .05 + t * .13, o.z * .04 + o.y * .03, 5), yaw = (o.yaw ?? flow * .5 + (o.h - .5) * .3) + .05 * Math.sin(t * 1.1 + o.h2 * 8)
    const q = qmul(qmul(quat([0, 1, 0], yaw), quat([1, 0, 0], (o.h2 - .5) * .2 + .07 * Math.sin(t * 1.3 + o.h * 9))), quat([0, 0, 1], (o.h3 - .5) * .1 + .03 * Math.sin(t + o.h2 * 9)))
    out.push({ p: [o.x, o.y + .05 * Math.sin(t * .8 + o.h2 * 50), o.z], q, s: 1, bend: .7 * (o.h - .35), dir: 1.2 + o.h2 * .8, wave: .25 + .4 * o.h3, phase: t * 1.6 + o.h * 20, tex: o.tex, spine: o.spine, near: d < 12 ? 2 : d < 26 ? 1 : 0 })
  }
  return out.sort((a, b) => b.p[2] - a.p[2])
}
const DAY = { sunSize: 9, sunColor: [1.10, 1.06, .98], sunWide: 30, sunDeep: 70, deep: .92, sky: [.20, .28, .42], ground: [.12, .17, .28], key: [0, 0, 1], keyColor: [0, 0, 0], through: .3, airAt: [-.02, .03, -1], airPow: [9, 90], haze: [.42, .42, .38], farColor: [.34, .46, .64], nearColor: [.080, .145, .285], thick: .023, shaft: 0, disc: 0, expo: 1, glow: .05, contrast: .4 }
// ---------------------------------------------------------------- the tablet, and what rises from it
const quatOf = m => { const t = m[0] + m[4] + m[8]; if (t > 0) { const s = Math.sqrt(t + 1) * 2; return [(m[7] - m[5]) / s, (m[2] - m[6]) / s, (m[3] - m[1]) / s, s / 4] } if (m[0] > m[4] && m[0] > m[8]) { const s = Math.sqrt(1 + m[0] - m[4] - m[8]) * 2; return [s / 4, (m[1] + m[3]) / s, (m[2] + m[6]) / s, (m[7] - m[5]) / s] } if (m[4] > m[8]) { const s = Math.sqrt(1 + m[4] - m[0] - m[8]) * 2; return [(m[1] + m[3]) / s, s / 4, (m[5] + m[7]) / s, (m[2] - m[6]) / s] } const s = Math.sqrt(1 + m[8] - m[0] - m[4]) * 2; return [(m[2] + m[6]) / s, (m[5] + m[7]) / s, s / 4, (m[3] - m[1]) / s] }
// the pictures on the cards of the library, in parts of the screen; the clip says where they are (marks.start, px of 2560 x 1600); the lowest row looks over the edge
const CARDS = [], cards = () => { const row = (open.clip?.marks?.start || app.clip?.marks?.start || [['physics', 612, 460, 1022, 741], ['travel', 1086, 460, 1496, 741], ['biology', 1560, 460, 1970, 741], ['mountain', 2034, 460, 2444, 741], ['philosophy', 612, 1023, 1022, 1304], ['music', 1086, 1023, 1496, 1304], ['astronomy', 1560, 1023, 1970, 1304], ['dream', 2034, 1023, 2444, 1304]])
  .concat([['chemistry', 612, 1465, 1022, 1562], ['waves', 1086, 1465, 1496, 1562], ['geography', 1560, 1465, 1970, 1562], ['maths', 2034, 1465, 2444, 1562]]).sort((a, b) => (b[0] === 'physics') - (a[0] === 'physics'))
  CARDS.length = 0; for (const [name, x0, y0, x1, y1] of row) CARDS.push({ name, u: x0 / 2560, v: y0 / 1600, w: (x1 - x0) / 2560, asp: (y1 - y0) / (x1 - x0) }) }
const poseAt = b => { const k = prog(b, 90, 92); return { x: 1562 + 4 * k, y: 752 - 14 * k, w: 960 + 50 * ease.in(k), rx: .68 - .04 * k, rz: -.17 + .025 * k, ry: 0 } }
const EYE = 2.6
/** Seen place and distance of a point -> space. */
const at3 = (sx, sy, D) => [(sx - 960) / 1000 * D / EYE, (540 - sy) / 1000 * D / EYE, EYE - D]
function rising(b, pose, aspect) {
  const m = matrix({ rx: 0, ry: 0, rz: 0, ...pose }), q0 = quatOf(m), w = pose.w, out = [], shades = []
  const go = (c, i, from, to, n) => {
    const k = clamp((b - from) / (to - from)); if (k <= 0 || k >= 1 && n > 0) return
    const u = c.u + c.w / 2, v = c.v + c.w * c.asp * aspect / 2, a = (u - .5) * w, h = (.5 - v) * w / aspect, P = [(pose.x - 960 + m[0] * a + m[1] * h) / 1000, (540 - pose.y + m[3] * a + m[4] * h) / 1000, (m[6] * a + m[7] * h) / 1000]
    const D0 = EYE - P[2], sx = 960 + P[0] * 1000 * EYE / D0, sy = 540 - P[1] * 1000 * EYE / D0, s = c.w * w / 1000, tex = F.names.indexOf(c.name), hero = i === 0 && n === 0
    const e = hero ? ease.in(k) * .35 + ease.inOut(k) * .65 : k ** 1.7, D1 = hero ? s * EYE / 1.95 : .30 + .2 * hash(i * 7 + n), D = D0 * Math.exp(Math.log(D1 / D0) * e)
    const ang = -2.05 + 3.3 * ((i * .618 + n * .37) % 1), ex = hero ? 960 - (U0 - .5) * 1950 : 1200 + 1900 * Math.cos(ang), ey = hero ? 540 - (V0 - .5) * ASP * 1950 : 560 + 1500 * Math.sin(ang), asp = lerp(c.asp, ASP, smooth(clamp(k * 2.2)))
    const mx = lerp(sx, ex, e), my = lerp(sy, ey, e), p = at3(mx, my, D), un = smooth(clamp(k * 1.7))
    const q1 = hero ? [0, 0, 0, 1] : qmul(quat([0, 1, 0], .9 * (hash(i * 3 + n) - .5)), quat([0, 0, 1], .7 * (hash(i * 5 + n) - .5))), q = qmix(q0, q1, un)
    out.push({ p, q, s, bend: (hero ? 1.6 : 2.2) * Math.sin(Math.PI * clamp(k * 1.15)) * (hero ? 1 - k : 1), dir: 1.35 + .4 * hash(i + n * 9), wave: Math.sin(Math.PI * k) * .8, phase: b * 5 + i, tex: hero ? -1 : tex, spine: F.spines[tex], near: 2, asp })
    if (k < .5) shades.push([sx + 30 * k, sy + 420 * k * k, s * 1000, k])
  }
  CARDS.forEach((c, i) => { if (i === 0) go(c, 0, 91.26, LAND, 0); else for (let n = 0; n < 2; n++) { const f = 91.0 + .034 * ((i * 5) % 14) + n * .34; go(c, i, f, f + .78, n) } })
  return { list: out.sort((a, b) => b.p[2] - a.p[2]), shades }
}
// ---------------------------------------------------------------- the word: letters like books that have just been put on the shelf
function keep(g, b, color) {
  const w = word('Keep', { font: 'serif-bold', size: 246 }); g.fillStyle = color
  for (const l of w.letters) { const a = b - 90 - .05 * l.i, lean = (l.i === 0 ? -.03 : .20) * Math.exp(-4.2 * a) * Math.cos(9 * a); g.save(); g.translate(IT.right - w.w + l.x + (lean > 0 ? l.w : 0), IT.base); g.rotate(a > 0 ? lean : l.i ? .20 : -.03); g.translate(lean > 0 ? -l.w : 0, 0); g.fill(l.path); g.restore() }
}
export default {
  async load() { F = await field(); sheets = hall(); const ph = (await leaves()).find(l => l.name === 'physics'); F.hero(strong(ph.image, 1200, 1699, 0), 'physics'); app = await appClip('shelf', c => standIn(c, 9, 1)); open = await appClip('open', c => standIn(c, 9, 1)); cards() },
  async prepare(t) { await app.need(0); await open.need(frame(t)) },
  blur: () => 1,
  draw(g, t, film) {
    const b = t / beat(1), w = g.canvas.width, h = g.canvas.height, n = film.fast ? 4 : b > 91.45 && b < LAND ? 15 : 9
    film.look = { ...film.look, vignette: .14, bloom: .12, fringe: .5, grain: .035 }
    if (b < LAND) {
      const p = poseAt(b), asp = app.aspect, R = rising(b, p, asp)
      device(g, open.at(frame(t), []), p, { blur: 30, table: { lift: 0, color: [.80, .795, .785], sun: 1.1 }, focus: [.5, .4] })
      for (const [x, y, s, k] of R.shades) { g.save(); g.globalAlpha = .22 * Math.sin(Math.PI * Math.min(1, k * 2)); g.filter = `blur(${8 + 90 * k}px)`; g.fillStyle = '#10131c'; g.beginPath(); g.ellipse(x, y, s * .5, s * .42, p.rz, 0, 7); g.fill(); g.restore() }
      if (R.list.length) g.drawImage(F.shoot(w, h, { n, cam: k => ({ eye: [0, 0, EYE], at: [0, 0, -9], fov: 2 * Math.atan(.54 / EYE), focus: Math.max(.1, EYE - (R.list.find(q => q.tex === -1)?.p[2] ?? 0)), lens: .0035, near: .05, far: 30 }), sheets: k => (b < 91 ? R : rising(b + (k - .5) * .011, p, asp)).list, ...DAY, sun: [-3, 4.2, 6], sunSize: .6, sunAt: [.3, 0, .6], sunWide: 2.4, sunDeep: 4, thick: 0, clear: true, expo: 1.075, heroInk: lerp(2.6, 1, prog(b, 91.3, 91.95)) }), 0, 0, W, H)
      keep(g, b, '#171412'); drawIt(g, { color: '#171412' }); return
    }
    const c = eyeAt(b), z = c.z, list = pages(b, c), c0 = eyeAt(b - .0055), c1 = eyeAt(b + .0055), mix = (u, n) => lerp(c0.eye[n], c1.eye[n], u), k1 = prog(b, 93.4, 96)
    g.drawImage(F.shoot(w, h, { n, cam: u => ({ eye: [mix(u, 0), mix(u, 1), mix(u, 2)], at: [0, EY, 0], fov: .72, focus: Math.min(z, 9), lens: lerp(.002, .012, prog(b, 92, 93)), near: .15, far: 700 }), sheets: () => list, ...DAY, sun: [-70, 80, 110], sunAt: [0, 0, z - 20], expo: lerp(1.075, 1, prog(b, 92.2, 93.4)), heroInk: lerp(1, 2.2, prog(b, 92.2, 94)), airPow: [lerp(9, 5.5, k1), lerp(90, 60, k1)], haze: [lerp(.42, .56, k1), lerp(.42, .53, k1), lerp(.38, .45, k1)], ...window.P }), 0, 0, W, H)
    const k = Z0 / z, f = Math.exp(-((z * DAY.thick) ** 1.35)); g.save(); g.translate(IT.x, IT.y); g.scale(k * Math.cos(c.a), k * Math.cos(c.h)); g.translate(-IT.x, -IT.y); g.globalAlpha = f; keep(g, b, '#171412'); drawIt(g, { color: '#171412' }); g.restore()
  },
}
/** Frame of the clip `open` (60 a second), played backwards: the page goes back into its card. */
const frame = t => { const m = open?.clip?.marks || {}, there = m.there ?? 83, card = m.touch ?? 18; return Math.max(card - 2, there - Math.max(0, t - beat(90.1)) * 165) }
