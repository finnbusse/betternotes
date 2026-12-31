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
const fr = v => v - Math.floor(v)
/** Large pages quite near the lens, out of focus, in the last beat: [beat, from x, y, to x, y (parts of the half picture), distance, page, turned, rolled] */
const CLOSE = [[94.7, -1.62, .95, -1.13, .60, 1.7, 'maths', .34, .10], [95.0, .36, -2.3, .18, -1.34, 1.9, 'travel', -.12, -.09]]
function hall() {
  const r = [], T = Array.from({ length: 34 }, (_, i) => eyeAt(92 + i * .1213)), all = F.names.map((n, i) => i), night = F.names.indexOf('astronomy')
  // near ones first, they are placed by hand: a page comes into the picture where its edge crosses the frame
  NEAR.forEach(([b, x, y, name, yaw], i) => { const tex = Math.max(0, F.names.indexOf(name)), d = Math.max((Math.abs(x) - .45) / .668, (Math.abs(y) - .6) / .376); const c = eyeAt(b), at = n => c.eye[n] + x * c.right[n] + y * c.up[n] + d * c.f[n]; r.push({ x: at(0), y: at(1), z: at(2), tex, spine: F.spines[tex], h: hash(i + 77), h2: hash(i + 78), h3: hash(i + 79), yaw, s: 1 }) })
  // every layer is shifted against the others and every page has nearly its whole cell to itself: no rows, no lanes; what comes too near to another page is left out
  for (let k = 5; k > -10; k--) { const z = k * DZ, d = ZEND + 1 - z, nx = Math.ceil((.376 * 1.78 * d + 1) / DX) + 1, ny = Math.ceil((.376 * d + 1) / DY) + 1, ex = Math.ceil(Math.abs(z) * YAW / DX) + 1, ey = Math.ceil(Math.abs(z) * PITCH / DY) + 1, ox = (fr(k * .618) - .5) * DX, oy = (fr(k * .382 + .2) - .5) * DY
    for (let i = -nx - (z > 0 ? ex : 1); i <= nx + (z > 0 ? 1 : ex); i++) for (let j = -ny - (z > 0 ? 1 : ey); j <= ny + (z > 0 ? ey : 1); j++) { const n = (k + 40) * 1e4 + (i + 50) * 100 + j + 50
      const o = { x: ox + (i + (hash(n) - .5) * .94) * DX, y: EY + oy + (j + (hash(n + 1e5) - .5) * .94) * DY, z: z + (hash(n + 2e5) - .5) * .9 * DZ, h: hash(n + 4e5), h2: hash(n + 5e5), h3: hash(n + 6e5), s: .86 + .36 * hash(n + 8e5) }
      if (noise2(o.x * .085 + 3 + k * .13, o.y * .11 + k * .31, 9) < .265 - .10 * o.h) continue        // they hang in banks, with light between them
      if (r.some(q => Math.hypot(q.x - o.x, (q.y - o.y) * .8, (q.z - o.z) * .8) < 1.75) || Math.hypot(o.x, (o.y - EY) * .8, o.z * .8) < 1.9) continue
      // the way of the eye and its look at the first page stay free
      if (T.some(c => { const [cx, cy, d] = seen(c, o.x, o.y, o.z); return d > -1.5 && d < 3.6 && Math.abs(cx) < .7 * d + 1.4 && Math.abs(cy) < .39 * d + 1.6 || d > 0 && d < c.z && Math.abs(cx) < 1.15 && Math.abs(cy) < 1.35 })) continue
      r.push(o) } }
  // which page: the one whose like is farthest away in the picture, looked at on three beats
  const L = [93.4, 94.6, 95.9].map(eyeAt), used = all.map(() => []); r.forEach(o => { o.at = L.map(c => { const [x, y, d] = seen(c, o.x, o.y, o.z); return d > .3 ? [x / d, y / d, d] : [9, 9, 9] }) })
  r.forEach((o, i) => { if (o.tex != null) used[o.tex].push(o) }); used[F.names.indexOf('physics')].push({ at: L.map(c => [0, 0, c.z]) })
  for (const o of r.filter(o => o.tex == null).sort((a, b) => a.at[2][2] - b.at[2][2])) { let best = -1, B = -1
    for (const x of all) { if (x === night && o.h3 > .22) continue; let m = 9; for (const q of used[x]) for (let v = 0; v < 3; v++) { const a = o.at[v], c = q.at[v], e = Math.hypot(a[0] - c[0], a[1] - c[1]) * (1 + .06 * Math.abs(a[2] - c[2])); if (e < m) m = e } m *= .8 + .4 * hash(o.h * 977 + x * 13); if (m > B) { B = m; best = x } }
    o.tex = best; o.spine = F.spines[best]; used[best].push(o) }
  return r
}
/** In the very last picture all pages turn a little towards the light, one after the other from the depth on. */
const greet = (b, d) => ease.inOut(clamp((b - 95.05 - .35 * clamp(1 - d / 60)) / .62))
function pages(b, cam) {
  const t = b * .667, ph = F.names.indexOf('physics'), out = [{ p: [0, 0, 0], q: [0, 0, 0, 1], s: 1, tex: -1, near: 2, spine: F.spines[ph] }]
  for (const o of sheets) {
    const [cx, cy, d] = seen(cam, o.x, o.y, o.z); if (d < .3 || Math.abs(cx) > .7 * d + 1.6 || Math.abs(cy) > .39 * d + 1.6) continue
    const flow = noise2(o.x * .05 + t * .13, o.z * .04 + o.y * .03, 5), turn = greet(b, d), yaw = lerp(o.yaw ?? flow * .6 + (o.h - .5) * .7, -.42, turn * .75) + .05 * Math.sin(t * 1.1 + o.h2 * 8)
    const q = qmul(qmul(quat([0, 1, 0], yaw), quat([1, 0, 0], (o.h2 - .5) * .3 - .16 * turn + .07 * Math.sin(t * 1.3 + o.h * 9))), quat([0, 0, 1], (o.h3 - .5) * .24 + .03 * Math.sin(t + o.h2 * 9)))
    out.push({ p: [o.x, o.y + .05 * Math.sin(t * .8 + o.h2 * 50), o.z], q, s: o.s, bend: .7 * (o.h - .35), dir: 1.2 + o.h2 * .8, wave: .25 + .4 * o.h3, phase: t * 1.6 + o.h * 20, tex: o.tex, spine: o.spine, lit: 1 + .30 * turn, near: d < 12 ? 2 : d < 26 ? 1 : 0 })
  }
  return out.sort((a, b) => b.p[2] - a.p[2])
}
function close(b, c) { return CLOSE.filter(q => b > q[0]).map(([b0, x0, y0, x1, y1, d, name, yaw, roll], i) => { const k = 1 - Math.exp(-1.9 * (b - b0)), X = lerp(x0, x1, k) * .668 * d, Y = lerp(y0, y1, k) * .376 * d, at = n => c.eye[n] + X * c.right[n] + Y * c.up[n] + d * c.f[n], tex = F.names.indexOf(name)
  return { p: [at(0), at(1), at(2)], q: qmul(quat([0, 1, 0], yaw - c.a - .2 * greet(b, 1)), quat([0, 0, 1], roll + .05 * k)), s: 1, bend: .5, dir: 1.3, wave: .3, phase: b + i, tex, spine: F.spines[tex], near: 2, lit: .95 } }) }
const DAY = { sunSize: 9, sunColor: [1.10, 1.06, .98], sunWide: 30, sunDeep: 70, deep: .92, sky: [.23, .28, .37], ground: [.13, .165, .24], key: [0, 0, 1], keyColor: [0, 0, 0], through: .3, airAt: [-.02, .03, -1], airPow: [16, 90], haze: [.50, .47, .40], farColor: [.45, .52, .62], nearColor: [.085, .116, .170], thick: .0225, shaft: 0, disc: 0, expo: 1, glow: .05, contrast: .4 }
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
  // the page of physics comes to us; three others only lift themselves off their cards behind it, small, and stay where they are
  const go = (c, i, from, to) => {
    const k = clamp((b - from) / (to - from)); if (k <= 0) return
    const hero = i === 0, u = c.u + c.w / 2, v = c.v + c.w * c.asp * aspect / 2, a = (u - .5) * w, h = (.5 - v) * w / aspect, P = [(pose.x - 960 + m[0] * a + m[1] * h) / 1000, (540 - pose.y + m[3] * a + m[4] * h) / 1000, (m[6] * a + m[7] * h) / 1000]
    const D0 = EYE - P[2], sx = 960 + P[0] * 1000 * EYE / D0, sy = 540 - P[1] * 1000 * EYE / D0, s = c.w * w / 1000, tex = F.names.indexOf(c.name)
    const e = hero ? ease.in(k) * .35 + ease.inOut(k) * .65 : ease.out(k), D1 = hero ? s * EYE / 1.95 : D0 * .80, D = D0 * Math.exp(Math.log(D1 / D0) * e)
    const ex = hero ? 960 - (U0 - .5) * 1950 : sx - 34 + 26 * i, ey = hero ? 540 - (V0 - .5) * ASP * 1950 : sy - 58 - 12 * i, asp = lerp(c.asp, ASP, smooth(clamp(k * 2.2)))
    const mx = lerp(sx, ex, e), my = lerp(sy, ey, e), p = at3(mx, my, D), un = smooth(clamp(k * 1.5)) * (hero ? 1 : .55), q = qmix(q0, hero ? [0, 0, 0, 1] : quat([0, 0, 1], .16 * (i - 2)), un)
    out.push({ p, q, s, bend: (hero ? .7 : .9) * Math.sin(Math.PI * clamp(k * 1.1)) * (hero ? 1 - k : .6), dir: 1.45, wave: hero ? .35 * Math.sin(Math.PI * k) : .4, phase: b * 5 + i, tex: hero ? -1 : tex, spine: F.spines[tex], near: 2, asp })
    const px = s * 1000 * EYE / D, up = clamp(1 - D / D0) * 2.2; shades.push([mx + px * (.03 + .16 * up), my + px * (.05 + .30 * up), px, px * asp, lerp(pose.rz, 0, un), clamp(k * 6) * (hero ? .46 : .34) / (1 + 1.2 * up), 5 + 60 * up])
  }
  ;[['physics', 91.02, LAND], ['travel', 91.22, 91.95], ['biology', 91.32, 92], ['music', 91.40, 92]].forEach(([n, from, to], i) => { const c = CARDS.find(c => c.name === n); if (c) go(c, i, from, to) })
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
    const b = t / beat(1), w = g.canvas.width, h = g.canvas.height, n = film.fast ? 4 : b > 91.45 && b < LAND ? 13 : 9
    film.look = { ...film.look, vignette: .14, bloom: .12, fringe: .5, grain: .035 }
    if (b < LAND) {
      const p = poseAt(b), asp = app.aspect, R = rising(b, p, asp)
      device(g, open.at(frame(t), []), p, { blur: 30, table: { lift: 0, color: [.80, .795, .785], sun: 1.1 }, focus: [.5, .4] })
      for (const [x, y, sw, sh, rot, al, soft] of R.shades) { g.save(); g.globalAlpha = al; g.filter = `blur(${(soft * g.getTransform().a).toFixed(1)}px)`; g.fillStyle = '#141824'; g.translate(x, y); g.rotate(rot); g.fillRect(-sw / 2, -sh / 2, sw, sh); g.restore() }
      if (R.list.length) g.drawImage(F.shoot(w, h, { n, cam: k => ({ eye: [0, 0, EYE], at: [0, 0, -9], fov: 2 * Math.atan(.54 / EYE), focus: Math.max(.1, EYE - (R.list.find(q => q.tex === -1)?.p[2] ?? 0)), lens: .0009, near: .05, far: 30 }), sheets: k => (b < 91 ? R : rising(b + (k - .5) * .0035, p, asp)).list, ...DAY, sun: [-3, 4.2, 6], sunSize: .6, sunAt: [.3, 0, .6], sunWide: 2.4, sunDeep: 4, thick: 0, clear: true, expo: 1.075, heroInk: lerp(2.4, 1, prog(b, 91.3, 91.95)) }), 0, 0, W, H)
      keep(g, b, '#171412'); drawIt(g, { color: '#171412' }); return
    }
    const c = eyeAt(b), z = c.z, list = pages(b, c), c0 = eyeAt(b - .0055), c1 = eyeAt(b + .0055), mix = (u, n) => lerp(c0.eye[n], c1.eye[n], u), k1 = prog(b, 93.4, 96)
    g.drawImage(F.shoot(w, h, { n, cam: u => ({ eye: [mix(u, 0), mix(u, 1), mix(u, 2)], at: [0, EY, 0], fov: .72, focus: Math.min(z, 9), lens: lerp(.002, .012, prog(b, 92, 93)), near: .15, far: 700 }), sheets: () => list, ...DAY, sun: [-70, 80, 110], sunAt: [0, 0, z - 20], expo: lerp(1.075, 1, prog(b, 92.2, 93.4)), heroInk: lerp(1, 2.2, prog(b, 92.2, 94)), airPow: [lerp(16, 11, k1), lerp(90, 60, k1)], haze: [lerp(.50, .72, k1), lerp(.47, .66, k1), lerp(.40, .55, k1)], ...window.P }), 0, 0, W, H)
    const near = close(b, c); if (near.length) { const px = F.shoot(w, h, { n: 2, cam: () => ({ eye: c.eye, at: [0, EY, 0], fov: .72, focus: 9, lens: 0, near: .05, far: 60 }), sheets: () => near, ...DAY, sun: [-70, 80, 110], sunAt: [0, 0, z - 4], sunWide: 8, clear: true, expo: 1, heroInk: 1 }); g.save(); g.filter = `blur(${(19 * w / W).toFixed(1)}px)`; g.drawImage(px, 0, 0, W, H); g.restore() }
    const k = Z0 / z, f = Math.exp(-((z * DAY.thick) ** 1.35)); g.save(); g.translate(IT.x, IT.y); g.scale(k * Math.cos(c.a), k * Math.cos(c.h)); g.translate(-IT.x, -IT.y); g.globalAlpha = f; keep(g, b, '#171412'); drawIt(g, { color: '#171412' }); g.restore()
  },
}
/** Frame of the clip `open` (60 a second), played backwards: the page goes back into its card. */
const frame = t => { const m = open?.clip?.marks || {}, there = m.there ?? 83, card = m.touch ?? 18; return Math.max(card - 2, there - Math.max(0, t - beat(90.1)) * 165) }
