// Beats 40-48 (26.667-32 s). "What if distractions just vanished?"
// FIRST PICTURE: the light at the end of `lost` goes down to daylight on a calm sheet; a hand writes one line. "What if".
// 40.5-43.5 windows, badges and banners pile up over it, faster and faster; "distractions" (41) stands among them and is pushed about.
// 42, 43, 43.5 a pen scribbles over the mess, in between new ones come; the third stroke wins. 44: all of it bursts into ink dust, white silence, "just".
// 45 "vanished?": the letters go up like steam, one after another; only the dot of the question mark stays. It draws all the ink to itself, round and round,
// while the light goes out. LAST PICTURE: the first picture of `breath`: night (#040508), its drop, middle (960, 540), radius 128 (lib/drop.js).
import { W, H, BEAT, beat, prog, lerp, clamp, ease, spring, wander, hash2, noise2, smooth, C, rgb } from '../lib/base.js'
import { word, drawWord } from '../lib/type.js'
import { drawHand, hand, tipOf, ribbon } from '../lib/hand.js'
import { paper } from '../lib/look.js'
import { junk } from '../lib/junk.js'
import * as st from '../lib/stage.js'
import * as gl from '../lib/gl.js'
import { drop } from '../lib/drop.js'
// The clock of the film goes from 48 straight to 48.3 (the music): the last picture here is that of `breath` a little before that.
const AHEAD = .3 * BEAT - .001
const cx = W / 2, cy = H / 2, INK = '#1B3488', T44 = beat(44), T48 = beat(48)
let things, grains, breath, theirs, pens

// ---- the mess ------------------------------------------------------------------------------------------------------------------------------
// [beat, what, middle x, y, turn, size]. In time with the sixteenths, from 42 on twice as fast.
const PILE = [
  [40.5, 'toast', 1500, 172, 0, 1], [40.75, 'b1', 1742, 126, 0, 1], [41, 'ai', 372, 318, 0, 1], [41.25, 'rate', 1590, 838, 0, 1], [41.5, 'cookie', 960, 1005, 0, 1.05], [41.75, 'upgrade', 1330, 214, 0, 1],
  [42, 'stickers', 300, 806, 0, .92], [42.125, 'b99', 610, 100, 0, 1], [42.25, 'trial', 720, 64, 0, 1], [42.375, 'icons', 1846, 560, 0, 1], [42.5, 'tip', 1560, 640, 0, 1.05], [42.625, 'notify', 820, 846, 0, 1], [42.75, 'streak', 1530, 470, 0, 1], [42.8125, 'b7', 1040, 716, 0, 1], [42.875, 'chat', 1640, 960, 0, 1],
  [43, 'new', 610, 452, 0, .95], [43.0625, 'storage', 1190, 930, 0, 1], [43.125, 'sale', 1120, 330, -.18, 1.05], [43.1875, 'level', 420, 146, 0, 1], [43.25, 'ad', 1390, 700, 0, 1], [43.3125, 'b99', 1640, 250, 0, 1.2], [43.375, 'update', 320, 610, 0, 1], [43.4375, 'friends', 900, 640, 0, 1],
  [43.5, 'survey', 1460, 330, 0, 1.05], [43.5625, 'login', 190, 330, 0, .95], [43.625, 'shop', 820, 230, 0, .9], [43.6875, 'b99', 1180, 520, 0, 1.3], [43.75, 'toast', 560, 930, 0, 1.1],
]
// the strokes of the pen: [first beat, last beat, turning points …], he goes from point to point, slow in the turns, very fast between them
const STROKES = [
  [42, 42.94, [96, 640], [420, 150], [330, 950], [800, 120], [700, 985], [1190, 110], [1110, 1000], [1590, 120], [1500, 960], [1850, 300]],
  [43, 43.47, [1830, 880], [1430, 70], [1330, 1010], [900, 60], [790, 1020], [330, 90], [160, 900]],
  [43.5, 43.95, [120, 260], [1000, 60], [1830, 420], [1300, 1000], [260, 860], [180, 330], [1100, 190], [1760, 700], [900, 960], [330, 560], [1000, 400], [1640, 560], [1000, 760], [1010, 545]],
]
const strokes = STROKES.map(([a, z, ...p], n) => {
  const pts = [], N = p.length - 1
  for (let i = 0; i < N; i++) for (let k = 0; k < 40; k++) {
    const u = k / 40, e = u + .115 * Math.sin(2 * Math.PI * u) * -1, P = j => p[clamp(j, 0, N)], [q0, q1, q2, q3] = [P(i - 1), P(i), P(i + 1), P(i + 2)], bow = n === 2 ? 1 : .42
    const h = c => { const m1 = (q2[c] - q0[c]) * .5 * bow, m2 = (q3[c] - q1[c]) * .5 * bow, e2 = e * e, e3 = e2 * e; return (2 * e3 - 3 * e2 + 1) * q1[c] + (e3 - 2 * e2 + e) * m1 + (3 * e2 - 2 * e3) * q2[c] + (e3 - e2) * m2 }
    pts.push([h(0) + 5 * wander(i * 2.1 + u * 3, n), h(1) + 5 * wander(i * 1.7 + u * 3, n + 9), (i + u) / N])
  }
  pts.push([...p[N], 1])
  for (let i = 0; i < pts.length; i++) { const o = pts[Math.max(0, i - 1)], q = pts[Math.min(pts.length - 1, i + 1)]; pts[i].v = Math.hypot(q[0] - o[0], q[1] - o[1]) / 2 }
  const w = pts.map(q => clamp(1.62 - q.v * .030, .50, 1.6)); for (let r = 0; r < 4; r++) for (let i = 1; i < w.length - 1; i++) w[i] = (w[i - 1] + 2 * w[i] + w[i + 1]) / 4
  w.forEach((v, i) => { pts[i].w = v * (.92 + .16 * wander(i * .11, n + 4)) }); return { a: beat(a), z: beat(z), pts, turns: p }
})
const along = (s, t) => clamp((t - s.a) / (s.z - s.a))
function drawStroke(g, s, t, n) {
  const k = along(s, t); if (k <= 0) return
  const m = s.pts.filter(p => p[2] <= k), half = [17, 17, 20][n], path = new Path2D(); if (m.length < 2) return
  ribbon(path, m.map(p => [p[0], p[1], p.w]), half); g.fillStyle = INK; g.fill(path)
  // what the pen throws off where it turns
  s.turns.forEach(([x, y], i) => { if (!i || i / (s.turns.length - 1) > k - .01) return; const [px, py] = s.turns[i - 1], d = Math.hypot(x - px, y - py) || 1, ux = (x - px) / d, uy = (y - py) / d
    for (let j = 0; j < 9; j++) { const q = hash2(i * 17 + j, n + 60), far = 18 + 150 * q * q, sp = (hash2(i * 13 + j, n + 70) - .5) * .9, r = 1.2 + 6.5 * (1 - q) ** 2 * hash2(j, i + n); g.beginPath(); g.ellipse(x + (ux - uy * sp) * far, y + (uy + ux * sp) * far, r * (1 + q), r, Math.atan2(uy + ux * sp, ux - uy * sp), 0, 7); g.fill() } })
}
const penAt = t => { for (const s of strokes) if (t >= s.a - .10 && t < s.z + .12) { const k = along(s, t), i = Math.min(s.pts.length - 1, Math.floor(k * (s.pts.length - 1))), p = s.pts[i], up = t < s.a ? (s.a - t) / .10 : t > s.z ? (t - s.z) / .12 : 0; return { x: p[0], y: p[1], up } } return null }

// there on the first picture of its beat
const at = b => beat(b) - .004
function drawThing(g, [b, what, x, y, turn, size], t) {
  const s = t - at(b); if (s < 0) return; const c = things[what], k = Math.min(1, s / .055), pop = 1 + .10 * Math.exp(-s * 26) * Math.cos(s * 60) - .16 * (1 - k)
  let dy = 0, sc = pop; if (what === 'cookie') { dy = 160 * (1 - ease.out(Math.min(1, s / .09))); sc = 1 } if (what === 'trial') { dy = -140 * (1 - ease.out(Math.min(1, s / .09))); sc = 1 }
  g.save(); g.translate(x, y + dy); g.rotate(turn); g.scale(sc * size / 1.5, sc * size / 1.5); g.drawImage(c.c, -c.c.width / 2, -c.c.height / 2); g.restore()
}
const BIG = { font: 'anton', size: 372, track: .004 }
function drawBig(g, t) {
  const s = t - at(41); if (s < 0) return; const wd = word('distractions', BIG), left = cx - wd.w / 2, slam = 1 + .16 * Math.exp(-s * 24) * Math.cos(s * 38)
  g.save(); g.translate(cx, 540); g.scale(slam, slam); g.translate(-cx, -540)
  drawWord(g, wd, cx, 540 + 160, { color: '#14120F', letter: (i, n, l) => { let x = 0, y = 0, r = 0; const lx = left + l.x + l.w / 2; for (const [b, , px, py] of PILE) { const e = t - beat(b); if (e < 0 || b <= 41) continue; const dx = lx - px, dy = 540 - py, d2 = dx * dx + dy * dy, a = Math.exp(-d2 / (2 * 330 * 330)) * spring(e, 4.6, .34), d = Math.sqrt(d2) + 60; x += 44 * a * dx / d; y += 54 * a * dy / d; r += .085 * a * (hash2(i, b * 16 | 0) - .5) * 2 } return { x, y, r } } })
  g.restore()
}
/** Everything that lies on the sheet, in the order in which it came. */
function mess(g, t) {
  const line = 'line44', k = 3.45, x0 = cx - hand(line).w * k / 2
  if (t >= beat(40)) drawHand(g, line, { x: x0, y: 746, scale: k, width: 1.5, color: INK, p: t < beat(40.1) ? 0 : .012 + .70 * prog(t, beat(40.1), beat(41.9)) })
  const all = [...PILE.map(p => [p[0], () => drawThing(g, p, t)]), [41, () => drawBig(g, t)], ...strokes.map((s, n) => [s.a / BEAT + .001 * n, () => drawStroke(g, s, t, n), 1])].filter(e => t >= at(e[0]))
  // a stroke lies over what was there when it began, what comes later lies over it; the last one lies over everything
  all.sort((a, b) => (Math.abs(a[0] - 43.5) < .01 && a[2] ? 44 : a[0]) - (Math.abs(b[0] - 43.5) < .01 && b[2] ? 44 : b[0])).forEach(e => e[1]())
}

// ---- the dust ------------------------------------------------------------------------------------------------------------------------------
const N1 = 84000, N2 = 15000, N = N1 + N2, STEP = 1 / 60, EACH = 2, KEYS = Math.ceil((T48 + .35 - T44) / STEP / EACH) + 2, SAY = { font: 'serif', size: 84 }
const wordAt = { x: cx, y: 566 }
function wind() {   // the air: slow big whirls and small ones, without sources: x and y of the speed on a grid of 40 units, every tenth of a second
  const nx = 84, ny = 58, nt = 46, f = new Float32Array(nx * ny * nt * 2), h = .5
  const pot = (x, y, t) => 330 * noise2(x / 520 + t * .35, y / 520 - t * .1, 11) + 130 * noise2(x / 190 - t * .3, y / 190 + t * .55, 12) + 46 * noise2(x / 78 + t * .7, y / 78 + t * .9, 13)
  for (let k = 0; k < nt; k++) { const p = new Float32Array((nx + 1) * (ny + 1)); for (let j = 0; j <= ny; j++) for (let i = 0; i <= nx; i++) p[j * (nx + 1) + i] = pot(i * 40 - 720, j * 40 - 620, k * .1); for (let j = 0; j < ny; j++) for (let i = 0; i < nx; i++) { const o = (k * ny * nx + j * nx + i) * 2, a = p[j * (nx + 1) + i]; f[o] = (p[(j + 1) * (nx + 1) + i] - a) / 40 * 130 * h; f[o + 1] = -(p[j * (nx + 1) + i + 1] - a) / 40 * 130 * h } }
  return (x, y, t, o) => { let i = (x + 720) / 40, j = (y + 620) / 40, k = t * 10; i = i < 0 ? 0 : i > nx - 2 ? nx - 2 : i; j = j < 0 ? 0 : j > ny - 2 ? ny - 2 : j; k = (k > nt - 1 ? nt - 1 : k) | 0; const a = i | 0, b = j | 0, u = i - a, v = j - b, q = (k * ny * nx + b * nx + a) * 2, r = q + nx * 2, w0 = (1 - u) * (1 - v), w1 = u * (1 - v), w2 = (1 - u) * v, w3 = u * v; o[0] = f[q] * w0 + f[q + 2] * w1 + f[r] * w2 + f[r + 2] * w3; o[1] = f[q + 1] * w0 + f[q + 3] * w1 + f[r + 1] * w2 + f[r + 3] * w3 }
}
function makeDust(film) {
  const at = new Float32Array(N * 3), v = new Float32Array(N * 3), look = new Float32Array(N * 4), tint = new Uint8Array(N * 4), go = new Float32Array(N), end = new Float32Array(N), keys = new Int16Array(N * 3 * KEYS)
  const c = film.canvas(W, H), g = c.getContext('2d', { willReadFrequently: true }); mess(g, T44 - .004); let px = g.getImageData(0, 0, W, H).data, n = 0
  for (let i = 0; n < N1 && i < N1 * 5; i++) { const x = hash2(i, 1) * W, y = hash2(i, 2) * H, o = ((y | 0) * W + (x | 0)) * 4; if (px[o + 3] < 235) continue
    at[3 * n] = x; at[3 * n + 1] = y; const q = hash2(i, 3), r = .62 + 1.05 * hash2(i, 4) + 4.6 * q ** 9 + (hash2(i, 9) > .988 ? 2.6 : 0); look.set([r, hash2(i, 5), hash2(i, 6), 0], 4 * n); tint.set([px[o], px[o + 1], px[o + 2], 255], 4 * n)
    // the blow comes from the end of the third stroke, in the middle
    const dx = x - cx, dy = y - cy, d = Math.hypot(dx, dy) + 1, push = (2300 + 6200 * hash2(i, 7) ** 1.5) * (.6 + 1.0 * Math.exp(-d / 500)), a = Math.atan2(dy, dx) + (hash2(i, 8) - .5) * .9; v[3 * n] = Math.cos(a) * push; v[3 * n + 1] = Math.sin(a) * push; v[3 * n + 2] = 260 + 1500 * hash2(i, 9) ** 5; go[n] = T44 + d / 24000 + .035 * (noise2(x / 90, y / 90, 5) * .5 + .5); n++ }
  const n1 = n
  // the letters of "vanished?" but for the dot: they start later, one after another, from the top of a letter downwards
  g.clearRect(0, 0, W, H); const wd = word('vanished?', SAY), left = wordAt.x - wd.w / 2; drawWord(g, wd, wordAt.x, wordAt.y, { color: '#000' }); px = g.getImageData(0, 0, W, H).data
  const q = wd.letters[8], m = dotOf(q); grains = { dot: [left + q.x + m.x, wordAt.y + m.y, m.r] }
  for (let i = 0; n < n1 + N2 && i < N2 * 60; i++) { const x = left - 6 + hash2(i, 21) * (wd.w + 12), y = wordAt.y - 70 + hash2(i, 22) * 92, o = ((y | 0) * W + (x | 0)) * 4; if (px[o + 3] < 90 || Math.hypot(x - grains.dot[0], y - grains.dot[1]) < m.r + 2) continue
    const li = wd.letters.findLastIndex(l => left + l.x - 1 <= x); at[3 * n] = x; at[3 * n + 1] = y; look.set([.42 + .5 * hash2(i, 23), hash2(i, 24), hash2(i, 25), 1], 4 * n); tint.set([24, 22, 30, 255], 4 * n); go[n] = letterGoes(li) + (y - wordAt.y + 62) / 62 * .16 + .12 * hash2(i, 26); n++ }
  const count = n, air = wind(), o = [0, 0]
  for (let i = 0; i < count; i++) end[i] = beat(47.95) - .30 * hash2(i, 31) ** 1.7
  for (let k = 0; k < KEYS; k++) {
    for (let i = 0; i < count * 3; i++) { const f = at[i] * 6; keys[k * N * 3 + i] = f > 32000 ? 32000 : f < -32000 ? -32000 : f }
    for (let e = 0; e < EACH; e++) {
      const s = (k * EACH + e) * STEP, t = T44 + s, b = t / BEAT, curl = 1 + 2.6 * Math.exp(-s * 1.6), blow = 700 * Math.exp(-(((s - .30) / .30) ** 2)) * Math.min(1, s / .1), suck1 = smooth(prog(b, 45.7, 46.35)), suck2 = smooth(prog(b, 46.35, 47.2)), calm = 1 - .75 * suck1
      for (let i = 0; i < count; i++) {
        if (t < go[i]) continue; const j = 3 * i, late = i >= n1, suck = late ? suck2 : suck1, tau = late ? .10 : .055 + .16 * look[4 * i + 1]; let ux, uy, uz = 0
        if (late) { const age = t - go[i]; air((at[j] - cx) * 4.6 + cx, (at[j + 1] - cy) * 3.4 + cy + age * 300, s * 1.3, o); const w = Math.min(1, age * 4); ux = (o[0] * 1.5 + 120 * (look[4 * i + 1] - .5) + 60) * w; uy = (o[1] * 1.0 - 130 - 330 * look[4 * i + 2] * look[4 * i + 2]) * (.12 + .88 * w) }
        else { // out of the picture with all of it; what stays are a few grains at the rim
          air(at[j], at[j + 1], s, o); const dx = at[j] - cx, dy = at[j + 1] - cy, d = Math.sqrt(dx * dx + dy * dy) + 1, stays = look[4 * i + 1] > .994, goal = stays ? 800 + 500 * look[4 * i + 2] : 1330 + 620 * look[4 * i + 2], top = stays ? 1500 : 2100 + 3600 * look[4 * i + 1], out = clamp((goal - d) / .13, -300, top) * (1 - suck) / d
          ux = o[0] * calm * curl + dx * out + blow * (.4 + look[4 * i + 2]); uy = o[1] * calm * curl + dy * out - blow * .2 }
        if (suck > 0) { const dx = at[j] - cx, dy = at[j + 1] - cy, left_ = Math.max(end[i] - t, .012), r = Math.sqrt(dx * dx + dy * dy) + 1, near = 150 + 260 * hash2(i, 34) ** 2, vr = -(1.5 + 1.3 * look[4 * i + 1]) * (1 - near / Math.max(r, near + .01)) / left_ - (left_ < .1 && r > 92 ? 30 * (1 - left_ / .1) : 0), w = Math.min(11, 1.5 + 2.1 / (left_ + .16)) * (.8 + .4 * look[4 * i + 2]); const sx = dx * vr - dy * w, sy = dy * vr + dx * w, cap = 5200 / Math.max(5200, Math.hypot(sx, sy)); ux = ux * (1 - suck) + sx * suck * cap; uy = uy * (1 - suck) + sy * suck * cap; uz = -at[j + 2] * 2.5 / left_ * suck }
        const f = 1 - Math.exp(-STEP / (tau * (1 - .72 * suck) * (suck > .9 ? clamp((end[i] - t) / .22, .10, 1) : 1))); v[j] += (ux - v[j]) * f; v[j + 1] += (uy - v[j + 1]) * f; v[j + 2] += (uz - v[j + 2]) * f * .6
        at[j] += v[j] * STEP; at[j + 1] += v[j + 1] * STEP; at[j + 2] += v[j + 2] * STEP
      }
    }
  }
  const { gl: G } = st.stage(16, 16), vao = G.createVertexArray(); G.bindVertexArray(vao)
  const stat = (d, loc, size, type, norm) => { G.bindBuffer(G.ARRAY_BUFFER, G.createBuffer()); G.bufferData(G.ARRAY_BUFFER, d, G.STATIC_DRAW); G.enableVertexAttribArray(loc); G.vertexAttribPointer(loc, size, type, norm, 0, 0); G.vertexAttribDivisor(loc, 1) }
  stat(look, 1, 4, G.FLOAT, false); stat(tint, 2, 4, G.UNSIGNED_BYTE, true); stat(go, 3, 1, G.FLOAT, false); const pos = G.createBuffer(); G.bindBuffer(G.ARRAY_BUFFER, pos); G.bufferData(G.ARRAY_BUFFER, N * 24, G.DYNAMIC_DRAW); for (const loc of [0, 4]) { G.enableVertexAttribArray(loc); G.vertexAttribPointer(loc, 3, G.FLOAT, false, 0, loc ? N * 12 : 0); G.vertexAttribDivisor(loc, 1) } G.bindVertexArray(null)
  Object.assign(grains, { vao, pos, keys, count, now: new Float32Array(N * 6), n1 })
}
const letterGoes = i => beat(45.36) + i * .05
function dotOf(l) { const parts = []; let cur; for (const c of l.cmds) { if (c.type === 'M') parts.push(cur = []); if (c.x != null) cur.push([c.x, c.y]) } const box = p => { const xs = p.map(q => q[0]), ys = p.map(q => q[1]); return { x: (Math.min(...xs) + Math.max(...xs)) / 2, y: (Math.min(...ys) + Math.max(...ys)) / 2, r: (Math.max(...xs) - Math.min(...xs)) / 2 } }; return parts.map(box).sort((a, b) => a.r - b.r)[0] }
// a grain is as long as the way it goes while the shutter is open: at0 = where it is when it opens, at1 = when it closes
const DUST_V = `layout(location=0) in vec3 at0; layout(location=4) in vec3 at1; layout(location=1) in vec4 look; layout(location=2) in vec4 tint; layout(location=3) in float go;
uniform float t, px, night, shade; uniform vec3 drop; out vec4 col; out float hard, way; out vec2 q;
vec2 see(vec3 a){ float k=1./max(1.-a.z/1500.,.12); return vec2(960.,540.)+(a.xy-vec2(960.,540.))*mix(1.,k,.5); }
void main(){ float s=t-go, z=(at0.z+at1.z)*.5, k=1./max(1.-z/1500.,.12); vec2 p0=see(at0), p1=see(at1), p=(p0+p1)*.5, u=p1-p0; float L=length(u); u=L>.05?u/L:vec2(1.,0.); L=max(L-.4,0.);
  float r=look.x*k*(1.+2.1*exp(-max(s,0.)*17.)*(1.-look.w)); r*=mix(1.,.70,smoothstep(8.,60.,L)*(1.-look.w)); float blur=max(0.,k-1.12)*7.; if(shade>0.){ p+=vec2(.30,.42)*(z+6.)*.55; blur=2.+z*.05; }
  float R=r+blur, thin=min(1.,2.*R*px/1.3); hard=clamp(r/R,.12,1.); float a=r*r/(R*R)*mix(1.,1.25,step(1.2,R))*thin*thin*pow(1./(1.+.64*L/R),.50); R=max(R,.65/px);
  vec3 own=tint.rgb; vec3 ink=mix(vec3(.082,.140,.40),vec3(.035,.05,.13),look.y*look.y); vec3 c=mix(own,ink,smoothstep(.02,.26,max(s,0.)+look.z*.08*step(0.,s))); if(look.w>.5) c=mix(own,ink,smoothstep(.1,.6,s));
  vec2 d=p-drop.xy; float l=length(d); float lit=pow(clamp(dot(normalize(vec2(.8,-.6)),d/max(l,1.))*.5+.5,0.,1.),1.5); vec3 cold=vec3(.42,.55,.86)*(.12+.95*lit)*(.35+.9*look.y)*exp(-l/900.); c=mix(c,cold*mix(1.,1.35,clamp(L/20.,0.,1.)),night);
  if(shade>0.) { c=vec3(.10,.12,.20); a*=shade*.5*smoothstep(.0,.14,s); }
  if(look.w>.5) a*=step(0.,s)*(1.-smoothstep(.18,.85,s)); a*=smoothstep(drop.z*.86,drop.z*1.02,l+step(drop.z,1.)*9.); col=vec4(c*a,a);
  vec2 e=vec2(float(gl_VertexID&1)*2.-1.,float(gl_VertexID>>1)*2.-1.); way=L*.5/R; q=vec2(e.x*(way+1.),e.y); p+=(u*q.x+vec2(-u.y,u.x)*q.y)*R; gl_Position=a<=.001?vec4(9.):vec4(p.x/960.-1.,1.-p.y/540.,0.,1.); }`
const DUST_F = `in vec4 col; in float hard, way; in vec2 q; out vec4 o; void main(){ float d=length(vec2(max(abs(q.x)-way,0.),q.y)); float a=1.-smoothstep(max(hard-.35,0.),1.,d); if(a<=0.) discard; o=col*a; }`
function drawDust(g, t, night, drop, shade) {
  const w = shade ? Math.round(g.canvas.width / 4) : g.canvas.width, { gl: G, canvas } = st.stage(w, Math.round(w * H / W)), K = grains.keys, now = grains.now
  if (grains.at !== t) for (const e of [0, 1]) { const f = clamp((t + (e - .5) / 60 - T44) / STEP / EACH, 0, KEYS - 1.001), a = f | 0, u = f - a, A = a * N * 3, B = A + N * 3, O = e * N * 3; for (let i = 0; i < grains.count * 3; i++) now[O + i] = (K[A + i] * (1 - u) + K[B + i] * u) / 6 }
  grains.at = t; G.clearColor(0, 0, 0, 0); G.clear(G.COLOR_BUFFER_BIT); G.enable(G.BLEND); G.blendFunc(G.ONE, G.ONE_MINUS_SRC_ALPHA); G.bindBuffer(G.ARRAY_BUFFER, grains.pos); G.bufferSubData(G.ARRAY_BUFFER, 0, now)
  st.uniforms(st.program(DUST_V, DUST_F), { t, px: w / W, night, shade: shade || 0, drop }); G.bindVertexArray(grains.vao); G.drawArraysInstanced(G.TRIANGLE_STRIP, 0, 4, grains.count); G.bindVertexArray(null); G.disable(G.BLEND); g.drawImage(canvas, 0, 0, W, H)
}

export default {
  shutter: 1 / 60,
  blur: t => 1,                // the windows are sharp and exact; the pen (drawPen) and the dust carry their own open shutter
  async load(film, scene) {
    things = junk(film); makeDust(film); pens = [film.canvas(PEN, PEN)]
    try { breath = (await import('./breath.js')).default; theirs = film.canvas(film.w || W, H) } catch (e) { breath = null }
  },
  draw(g, t, film) {
    const b = t / BEAT, L = film.look; L.bloom = .12; L.vignette = .20; L.grain = .04; L.fringe = .3; if (t >= T44) { L.vignette = lerp(.20, .08, prog(t, T44, T44 + .3)); L.bloom = .05 }
    // ---- the shake: every thing that lands, every turn of the pen
    let jx = 0, jy = 0; for (const [q, , x, y] of PILE) { const s = t - beat(q); if (s >= -.004 && s < .0293) { const a = (s < .0127 ? 12 : -5) * (q >= 43 ? .7 : 1), d = Math.hypot(x - cx, y - cy) || 1; jx = a * (x - cx) / d; jy = a * (y - cy) / d } }
    const pen = penAt(t); if (pen) { const w = smooth(1 - pen.up); jx += w * (pen.x - cx) * .012; jy += w * (pen.y - cy) * .014 }
    const hit = t - T44, kick = hit > 0 ? 1 + .035 * Math.exp(-hit * 9) : 1 + .02 * ease.in(prog(b, 43.5, 44))
    const dark = ease.inOut(prog(b, 46, 47.75)), night = smooth(prog(b, 46.7, 47.7)), full = smooth(prog(b, 47.35, 47.94))
    g.save(); g.translate(cx + jx, cy + jy); g.scale(kick, kick); g.translate(-cx, -cy); g.save(); g.scale(1.06, 1.06); g.translate(-54, -31)
    paper(g, { color: [.965, .962, .945], light: [.2 + .3 * dark, 1.12 - .5 * dark], rough: .55, zoom: 1.2, dim: 0 }); g.restore()
    // the rules of the sheet, hardly there
    g.fillStyle = 'rgba(30,58,143,.13)'; for (let y = 26; y < H; y += 90) g.fillRect(-60, y, W + 120, 1.4)
    // the light from `lost` goes down to daylight; what is written is ink from the first picture on
    const flash = 1 - ease.out(prog(t, beat(40), beat(40) + .22)); if (flash > 0) { g.fillStyle = `rgba(255,253,247,${flash})`; g.fillRect(-90, -90, W + 180, H + 180) }
    if (t < T44) mess(g, t)
    g.restore()
    if (t < beat(41)) drawWord(g, word('What if', { size: 60 }), cx + jx, 557 + jy, { color: C.ink })
    if (t < T44) { drawPen(g, t); return }
    // ---- silence
    const R = lerp(0, 128, Math.cbrt(smooth(prog(b, 46.55, 47.9)))), way = ease.inOut(prog(b, 46.25, 47.1)), D = grains.dot, dr = Math.max(D[2] * smooth(prog(b, 45, 45.12)), R), ang = 2.2 * way, dx = (D[0] - cx) * (1 - way), dy = (D[1] - cy) * (1 - way), X = cx + dx * Math.cos(ang) - dy * Math.sin(ang), Y = cy + dx * Math.sin(ang) + dy * Math.cos(ang), hole = [X, Y, R > D[2] ? R : 0]
    const white = Math.exp(-hit * 11); if (white > .01) { g.fillStyle = `rgba(255,254,250,${.8 * white})`; g.fillRect(0, 0, W, H) }
    if (dark < .98) { g.save(); g.globalCompositeOperation = 'multiply'; g.filter = 'blur(6px)'; drawDust(g, t, 0, hole, 1 - dark); g.restore() }
    // the light goes out from the edges, the last of it lies round the drop
    if (dark > 0) { const r = lerp(1900, 330, dark), q = g.createRadialGradient(cx, cy, 0, cx, cy, r); q.addColorStop(0, `rgba(5,6,10,${.99 * dark ** 3.6})`); q.addColorStop(.35, `rgba(5,6,10,${lerp(dark ** 1.9, 1, dark ** 4) * .98})`); q.addColorStop(1, `rgba(4,5,8,${Math.min(1, dark * 1.12)})`); g.fillStyle = q; g.fillRect(0, 0, W, H) }
    // the night of `breath`, as it stands in its first picture: ground, haze, dust and drop
    if (full > 0) {
      const mine = { ...L }; let its = { grain: .06, vignette: .1, bloom: 0, fringe: .6 }
      if (breath) { const q = theirs.getContext('2d'); q.setTransform(1, 0, 0, 1, 0, 0); q.globalAlpha = 1; q.globalCompositeOperation = 'source-over'; q.filter = 'none'; q.fillStyle = '#000'; q.fillRect(0, 0, W, H); q.save(); breath.draw(q, Math.min(t + AHEAD, beat(48.3) - .001), film); q.restore(); its = { ...film.look }; g.globalAlpha = full; g.drawImage(theirs, 0, 0, W, H); g.globalAlpha = 1 }
      for (const k of ['grain', 'vignette', 'bloom', 'fringe']) L[k] = lerp(mine[k], its[k], full)
    }
    if (b < 45) drawWord(g, word('just', { size: 60 }), cx, 557, { color: C.ink, a: smooth(prog(hit, .05, .16)) * (1 - smooth(prog(b, 44.86, 45))) })
    else if (b < 47.2) { // the letters that are still there; each goes from the top
      const wd = word('vanished?', SAY), left = wordAt.x - wd.w / 2, up = smooth(prog(b, 45, 45.2))
      for (const l of wd.letters) { const k = clamp((t - letterGoes(l.i)) / .28); if (k >= 1) continue; g.save(); g.globalAlpha = up * (1 - smooth(prog(k, .55, 1))); g.translate(left + l.x, wordAt.y); g.beginPath(); if (l.i === 8) { g.rect(-20, -90, l.w + 40, 90 + D[1] - wordAt.y - D[2] - 2) } else g.rect(-20, -90, l.w + 40, 130); g.clip()
        g.beginPath(); const y = lerp(-72, 24, k); g.moveTo(-20, 40); g.lineTo(-20, y); for (let x = -20; x <= l.w + 20; x += 4) g.lineTo(x, y + 9 * wander(x * .09 + l.i * 7, 5) * (k > 0 ? 1 : 0)); g.lineTo(l.w + 20, 40); g.clip(); g.fillStyle = C.ink; g.fill(l.path); g.restore() }
    }
    if (b < 47.96) drawDust(g, t, night, hole)
    // ---- the drop: at first the dot of the question mark
    if (dr > 0 && b >= 45) {
      if (dark < .9 && dr > 13) { const q = g.createRadialGradient(X + dr * .35, Y + dr * .55, dr * .5, X + dr * .35, Y + dr * .55, dr * 1.7 + 6); q.addColorStop(0, `rgba(10,14,36,${.5 * (1 - dark)})`); q.addColorStop(1, 'rgba(10,14,36,0)'); g.fillStyle = q; g.fillRect(X - 400, Y - 400, 800, 800) }
      const close = smooth(prog(b + .3, 48, 52.4)); if (dr > 12 && (b < 47.96 || !breath)) drop(g, t + AHEAD, { x: X, y: Y - 34 * close, r: dr * (1 + .84 * close), a: 1, light: smooth(prog(b, 46.6, 47.2)) })
      if (dr <= 26) { g.globalAlpha = 1 - smooth(prog(dr, 12, 26)); g.fillStyle = '#0d1120'; g.beginPath(); g.arc(X, Y, dr, 0, 7); g.fill(); g.globalAlpha = 1 }
    }
  },
}
/** The pen: its shadow and its dark barrel, out of focus towards the eye. It is painted once a picture and laid along its way while the shutter is open. */
const PEN = 1500, TIP = 60, SHUT = 1 / 90
const SWEEP = `uniform sampler2D pen; uniform float way[34]; uniform float seed;
void main(){ vec2 p=vec2(uv.x*1920.,(1.-uv.y)*1080.); vec4 c=vec4(0.); float j=hash(gl_FragCoord.xy+seed*vec2(17.,31.));
  for(int i=0;i<40;i++){ float q=(float(i)+j)/40.*16.; int k=min(int(q),15); vec2 a=mix(vec2(way[2*k],way[2*k+1]),vec2(way[2*k+2],way[2*k+3]),q-float(k)), m=((p-a)*.75+60.)/1500.; if(m.x>0.&&m.y>0.&&m.x<1.&&m.y<1.) c+=texture(pen,vec2(m.x,1.-m.y)); }
  o=c/40.; }`
function paintPen(up, a) {
  const g = pens[0].getContext('2d'); g.setTransform(1, 0, 0, 1, 0, 0); g.clearRect(0, 0, PEN, PEN); g.translate(TIP, TIP); g.scale(.75, .75)
  const h = up * 60, x = h * .4, y = -h, ux = Math.cos(a), uy = Math.sin(a), nx = -uy, ny = ux
  g.save(); g.globalAlpha = .26 * (1 - .6 * up); g.filter = 'blur(12px)'; g.fillStyle = '#0a0e1e'; g.beginPath(); g.moveTo(6 + h, 8 + h); g.lineTo(900, 760); g.lineTo(820, 860); g.fill(); g.restore()
  const seg = [[0, 3, 0], [46, 15, 1.2], [150, 30, 3], [420, 46, 7], [900, 74, 13], [1700, 120, 20], [2300, 150, 24]]
  for (let i = seg.length - 2; i >= 0; i--) { const [l0, w0, b0] = seg[i], [l1, w1, b1] = seg[i + 1]; g.save(); g.filter = `blur(${(b0 + b1) * .375}px)`; const q = g.createLinearGradient(x + ux * l0 + nx * w1, y + uy * l0 + ny * w1, x + ux * l0 - nx * w1, y + uy * l0 - ny * w1); q.addColorStop(0, '#07080c'); q.addColorStop(.55, '#15171f'); q.addColorStop(.8, '#4d5263'); q.addColorStop(1, '#15171f'); g.fillStyle = q; g.beginPath(); g.moveTo(x + ux * l0 + nx * w0, y + uy * l0 + ny * w0); g.lineTo(x + ux * (l1 + 4) + nx * w1, y + uy * (l1 + 4) + ny * w1); g.lineTo(x + ux * (l1 + 4) - nx * w1, y + uy * (l1 + 4) - ny * w1); g.lineTo(x + ux * l0 - nx * w0, y + uy * l0 - ny * w0); g.fill(); g.restore() }
}
function drawPen(g, t) {
  const now = penAt(t) || penAt(t - SHUT / 2) || penAt(t + SHUT / 2); if (!now) return; paintPen(now.up, .62 + .10 * wander(t * 7, 3))
  // where the pen goes while the shutter is open; every point of the picture looks along this way beginning somewhere else, so that no copies are seen
  const way = new Float32Array(34); let last = now; for (let i = 0; i < 17; i++) { last = penAt(t + SHUT * (i / 16 - .5)) || last; way[2 * i] = last.x; way[2 * i + 1] = last.y }
  g.drawImage(gl.run(SWEEP, { pen: pens[0], way, seed: Math.floor(t * 60) % 97 }, g.canvas.width, g.canvas.height), 0, 0, W, H)
}
