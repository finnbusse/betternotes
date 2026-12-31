// The words that stand in the gap of "Every ____ you have," (scenes/every.js). Each is {w, draw(g, o)}: o = {x: left edge of the gap, q: gap now / own width (the letters keep their distance from the
// edges while the gap breathes), y: baseline, b: the beat, from, to: when it comes and goes, t}. Colours: ink, his blue, and once a teacher's red.
import { W, H, beat, clamp, lerp, prog, smooth, ease, spring, wander, hash2 } from './base.js'
import { word, drawWord, bent } from './type.js'
import { ribbon, hand, cutHand } from './hand.js'
import * as gl from './gl.js'
import { S, INK, BLUE, DEEP, RED, XH, HW, HX, serif, come, beats, thought, ownAt } from './closing.js'
/** The size at which a typeface has the same small letters as the serif of the line. */
const eq = (xh, k = 1) => XH / xh * k
const spread = (l, q) => (l.x + l.w / 2) * (q - 1)
const quick = (o, d = .1) => 1 - smooth(prog(o.b, o.to - d, o.to - .01))
// ---- a letter between two weights of one typeface
export function between(text, fa, fb, k, size) {
  const a = word(text, { font: fa, size }), c = word(text, { font: fb, size }); if (k <= 0) return a; if (k >= 1) return c
  const letters = a.letters.map((l, i) => { const m = c.letters[i]; const cmds = l.cmds.map((p, j) => { const r = { type: p.type }, z = m.cmds[j]; for (const n in p) if (n !== 'type') r[n] = lerp(p[n], z[n], k); return r }); return { ch: l.ch, i, x: lerp(l.x, m.x, k), w: lerp(l.w, m.w, k), cmds, path: pathOf(cmds) } })
  return { text, letters, w: lerp(a.w, c.w, k), size, xh: a.xh }
}
export function pathOf(cmds) { const p = new Path2D(); for (const c of cmds) c.type === 'M' ? p.moveTo(c.x, c.y) : c.type === 'L' ? p.lineTo(c.x, c.y) : c.type === 'Q' ? p.quadraticCurveTo(c.x1, c.y1, c.x, c.y) : c.type === 'C' ? p.bezierCurveTo(c.x1, c.y1, c.x2, c.y2, c.x, c.y) : p.closePath(); return p }
const smoothLine = (P, per = 14, closed = false) => { // Catmull-Rom through points
  const r = [], n = P.length, at = i => P[clamp(i, 0, n - 1)]
  for (let i = 0; i < n - 1; i++) for (let j = 0; j < per; j++) { const u = j / per, a = at(i - 1), b = at(i), c = at(i + 1), d = at(i + 2), f = k => .5 * (2 * b[k] + (c[k] - a[k]) * u + (2 * a[k] - 5 * b[k] + 4 * c[k] - d[k]) * u * u + (3 * b[k] - a[k] - 3 * c[k] + d[k]) * u ** 3); r.push([f(0), f(1)]) }
  r.push(P[n - 1]); return r
}
const lengths = pts => { const l = [0]; for (let i = 1; i < pts.length; i++) l.push(l[i - 1] + Math.hypot(pts[i][0] - pts[i - 1][0], pts[i][1] - pts[i - 1][1])); return l }
/** A piece from..to (0..1 of its length) of a line with a pen's own width. */
export function trace(g, pts, from, to, width, color, w = null) {
  const L = pts.L ||= lengths(pts), all = L[L.length - 1], a = from * all, z = to * all, out = []; if (z <= a) return
  for (let i = 0; i < pts.length; i++) {
    if (L[i] < a) { if (i + 1 < pts.length && L[i + 1] > a) { const k = (a - L[i]) / (L[i + 1] - L[i]); out.push([lerp(pts[i][0], pts[i + 1][0], k), lerp(pts[i][1], pts[i + 1][1], k), w ? w(from) : 1]) } continue }
    if (L[i] > z) { const k = i ? (z - L[i - 1]) / (L[i] - L[i - 1]) : 0; if (i) out.push([lerp(pts[i - 1][0], pts[i][0], k), lerp(pts[i - 1][1], pts[i][1], k), w ? w(to) : 1]); break }
    out.push([pts[i][0], pts[i][1], w ? w(L[i] / all) : 1])
  }
  const p = new Path2D(); ribbon(p, out, width / 2); g.save(); g.fillStyle = color; g.fill(p); g.restore()
}
export const WORDS = {}
// ================================================================ thought: as quiet as the line itself, the whole sentence is read once
WORDS.thought = () => { const wd = serif('thought'); return { w: wd.w, draw(g, o) { drawWord(g, wd, o.x, o.y, { align: 'left', color: INK, letter: (i, n, l) => { const k = 1, v = prog(o.b, o.to - .14 + i * .008, o.to - .02 + i * .008); return { x: spread(l, o.q), a: smooth(clamp(k * 1.5)) * (1 - v), blur: 7 * (1 - ease.out(k)), y: 5 * (1 - ease.out(k)) } } }) } } }
// ================================================================ idea: the light in the room goes down, somebody presses the switch, and the dot of the i is the lamp. Everything on the sheet throws its shadow away from it
let shade = null
const SHADE = `uniform sampler2D mask; uniform vec2 lamp; uniform float on;
void main(){ float jit=hash(gl_FragCoord.xy+17.), sum=0.; const int N=40; for(int i=0;i<N;i++){ float k=(float(i)+jit)/float(N), s=1.+.85*pow(k,1.5); sum+=texture(mask,lamp+(uv-lamp)/s).a*pow(1.-k,1.3); }
  float a=1.-exp(-sum*(34./float(N))*.092*on); o=vec4(0.,0.,0.,a); }`
WORDS.idea = () => {
  const text = 'ıdea', size = eq(.51), full = word(text, { font: 'sans-medium', size }), pad = 3, iW = word('i', { font: 'sans-medium', size }).letters[0]
  let top = 0; for (const c of iW.cmds) if (c.type !== 'Z') top = Math.min(top, c.y)
  const lampY = top * .5 + (-XH) * .5 - XH * .22
  const self = {
    w: full.w + 2 * pad,
    /** how dark the room is, how bright the lamp */
    room: b => smooth(prog(b, -.07, .07)) * (1 - smooth(prog(b, .94, 1.06))),
    lamp: b => b < .30 ? 0 : b < .36 ? .62 : b < .44 ? .04 : b < .47 ? .5 : (1 + .22 * Math.exp(-(b - .47) * 11)) * (1 - smooth(prog(b, .93, .99))),
    at: (o) => [o.x + pad + (full.letters[0].x + full.letters[0].w / 2) * o.q, o.y + lampY],
    light(g, o, all) {
      const d = self.room(o.b - o.from), on = self.lamp(o.b - o.from); if (d <= 0) return
      const [x, y] = self.at(o), dusk = [lerp(1, .235, d), lerp(1, .245, d), lerp(1, .305, d)]
      g.save(); g.globalCompositeOperation = 'multiply'
      const c = r => { const f = on * .84 / (1 + (r / 235) ** 2) ** .95, w = [1.0, .90, .72].map((v, i) => { const s = dusk[i] + f * v * d * 1.0; return s < .82 ? s : .82 + .18 * (1 - Math.exp(-(s - .82) / .18)) }); return `rgb(${w.map(v => Math.round(v * 255)).join(',')})` }
      const m = g.createRadialGradient(x, y, 0, x, y, 1500); for (let i = 0; i <= 40; i++) { const k = (i / 40) ** 2; m.addColorStop(k, c(k * 1500)) }
      g.fillStyle = m; g.fillRect(-60, -60, W + 120, H + 120)
      // shadows: the letters stand a little above the paper; from every point of it a way is gone towards the lamp, and what stands in it takes light away, the farther the less
      if (on > .01) {
        const w = g.canvas.width, h = g.canvas.height, m4 = g.getTransform(); if (!shade || shade.canvas.width !== w) { const c = document.createElement('canvas'); c.width = w; c.height = h; shade = c.getContext('2d') }
        shade.setTransform(1, 0, 0, 1, 0, 0); shade.clearRect(0, 0, w, h); shade.setTransform(m4); all(shade)
        const l = [(m4.a * x + m4.c * y + m4.e) / w, 1 - (m4.b * x + m4.d * y + m4.f) / h]; g.setTransform(1, 0, 0, 1, 0, 0); g.drawImage(gl.run(SHADE, { mask: { image: shade.canvas, slot: 'end-shade' }, lamp: l, on }, w, h), 0, 0); g.setTransform(m4)
      }
      g.restore()
      if (on > .01) { g.save(); g.globalCompositeOperation = 'lighter'; const z = g.createRadialGradient(x, y, 0, x, y, 210); for (let i = 0; i <= 16; i++) { const k = i / 16; z.addColorStop(k, `rgba(255,206,120,${(.20 * on * Math.exp(-k * 5) * (1 - k)).toFixed(4)})`) } g.fillStyle = z; g.fillRect(x - 210, y - 210, 420, 420); g.restore() }
    },
    letters(g, o, color = INK) { const on = self.lamp(o.b - o.from), k = clamp(on), wd = between(text, 'thin', 'sans-medium', o.b < o.from + .30 ? .06 : .06 + .94 * smooth(clamp(k)), size); drawWord(g, wd, o.x + pad + (full.w - wd.w) * .5 * o.q, o.y, { align: 'left', color, letter: (i, n, l) => ({ x: spread(l, o.q), a: come(o.b, o.from + i * .02, .12) * quick(o, .07) }) }) },
    draw(g, o) {
      self.letters(g, o); const [x, y] = self.at(o), on = self.lamp(o.b - o.from), a = come(o.b, o.from, .12) * quick(o, .07), r = S * .072
      g.save(); g.globalAlpha *= a; g.lineWidth = 1.5; g.strokeStyle = INK; g.beginPath(); g.arc(x, y, r, 0, 7); g.stroke(); if (on > 0) { g.globalAlpha *= clamp(on); g.globalCompositeOperation = 'source-over'; g.fillStyle = '#FFF3C9'; g.save(); g.filter = 'blur(7px)'; g.beginPath(); g.arc(x, y, r * 2.1, 0, 7); g.fill(); g.restore(); g.fillStyle = '#FFFFFF'; g.beginPath(); g.arc(x, y, r * 1.2, 0, 7); g.fill() } g.restore()
    },
  }
  return self
}
// ================================================================ formula: a function, f(ormula); then it is simplified, m u = mu
WORDS.formula = () => {
  const size = eq(.479), it = t => word(t, { font: 'math-italic', size }), up = t => word(t, { font: 'math', size: size * 1.04 }), f = it('f'), o_ = it('or'), m = it('m'), u = it('u'), mu = it('μ'), la = it('la'), L = up('('), R = up(')')
  const inner = o_.w + m.w + u.w + la.w, cut = m.w + u.w - mu.w, g1 = size * .03, g2 = size * .012, w = f.w + g1 + L.w + inner + R.w + 2 * g2 + 6
  return {
    w, less: cut,
    draw(g, o) {
      const s = spring(o.t - beat(o.from + .44), 3.2, .7), open = spring(o.t - beat(o.from - .14), 3.4, .68), shut = ease.in(prog(o.b, o.to - .17, o.to - .01)), k = clamp(s, 0, 1.2), a = come(o.b, o.from, .14)
      const now = inner - cut * k, room = now * open * (1 - shut), W_ = o.w, x0 = o.x + 6 + (W_ - 6 - (f.w + g1 + L.w + R.w + room + 2 * g2)) / 2, al = a * (1 - prog(o.b, o.to - .05, o.to))
      const put = (wd, x, y = o.y, e = {}) => drawWord(g, wd, x, y, { align: 'left', color: INK, a: al, ...e })
      put(f, x0, o.y + 14 * (1 - a)); const xl = x0 + f.w + g1, x1 = xl + L.w + g2, xr = x1 + room; put(L, xl, o.y); put(R, xr + g2, o.y)
      const r = room / now, tone = i => { const q = prog(o.b, o.from - .10 + i * .03, o.from + .14 + i * .03); return { a: smooth(q) * (1 - shut), y: 26 * (1 - ease.outBack(q, 2)) } }
      const inside = (wd, x, i) => drawWord(g, wd, x1 + x * r, o.y, { align: 'left', color: INK, a: al, letter: j => ({ sx: lerp(.3, 1, clamp(r)), ...tone(i + j) }) })
      inside(o_, 0, 0); const xm = o_.w
      const h = smooth(prog(o.b, o.from + .42, o.from + .56))                      // the m goes into the u, and the u gets its tail
      if (h < 1) { drawWord(g, m, x1 + (xm + 0) * r, o.y, { align: 'left', color: INK, a: al * (1 - h), letter: () => ({ ...tone(2), sx: lerp(1, .25, h), x: h * m.w * .18 }) }); drawWord(g, u, x1 + (xm + m.w - m.w * h * .9) * r, o.y, { align: 'left', color: INK, a: al * (1 - h), letter: () => tone(3) }) }
      if (h > 0) drawWord(g, mu, x1 + (xm + (1 - h) * m.w * .5) * r, o.y, { align: 'left', color: INK, a: al * h })
      inside(la, xm + m.w + u.w - cut * k, 4)
    },
  }
}
// ================================================================ poem: a fine italic, and the line breaks (the whole sentence, lib/closing.js stair)
WORDS.poem = () => { const wd = word('poem', { font: 'playfair-italic', size: eq(.529, 1.06) }), pad = 6; return { w: wd.w + 2 * pad, draw(g, o) { drawWord(g, wd, o.x + pad, o.y, { align: 'left', color: INK, letter: (i, n, l) => { const k = prog(o.b, o.from - .15 + i * .045, o.from + .26 + i * .045), v = prog(o.b, o.to - .13, o.to - .01); return { x: spread(l, o.q) - 16 * (1 - ease.out(k)) + 10 * v * v, y: -10 * Math.sin(Math.PI * clamp(k)) * (1 - k), r: -.10 * (1 - ease.out(k)), a: smooth(clamp(k * 1.6)) * (1 - v), blur: 4 * (1 - ease.out(clamp(k * 1.3))) } } }) } } }
// ================================================================ typo: typed as "tpyo"; the red sign for "change places", and the two letters hop past each other
WORDS.typo = () => {
  const wd = word('tpyo', { font: 'typewriter', size: eq(.481, .96) }), pad = 2
  return {
    w: wd.w + 2 * pad,
    draw(g, o) {
      const x = o.x + pad, q = o.q, cx = i => x + (wd.letters[i].x + wd.letters[i].w / 2) * q, go = ease.inOut(prog(o.b, o.from + .5, o.from + .74)), after = o.t - beat(o.from + .74), hop = Math.sin(Math.PI * go), out = quick(o, .08)
      drawWord(g, wd, x, o.y, { align: 'left', color: INK, letter: (i, n, l) => {
        const s = o.b - (o.from - .10 + i * .045), hit = s > 0 ? 1 : 0, press = Math.exp(-Math.max(0, s) * 26), m = { a: hit * out * (.86 + .14 * hash2(i, 3)), s: 1 + .10 * press, x: spread(l, q) + (hash2(i, 5) - .5) * 1.6, y: (hash2(i, 7) - .5) * 3.4, r: (hash2(i, 9) - .5) * .022 }
        if (i === 1) { m.x += (cx(2) - cx(1)) * go; m.y += 30 * hop; m.r += .16 * hop }
        if (i === 2) { m.x -= (cx(2) - cx(1)) * go; m.y -= 50 * hop; m.r -= .28 * hop }
        if (after > 0 && (i === 1 || i === 2)) m.y -= 5 * Math.exp(-after * 16) * Math.sin(after * 34)
        return m } })
      // the sign for "change places": over the one, between them, under the other
      const mid = (cx(1) + cx(2)) / 2, hw = (cx(2) - cx(1)) * 1.02, y1 = o.y - XH - 30, y2 = o.y + 45
      const P = smoothLine([[mid - hw - 5, y1 + 34], [mid - hw * .93, y1 + 12], [mid - hw * .48, y1 - 3], [mid - hw * .10, y1 + 12], [mid + 1, y1 + 36], [mid + 1, o.y - XH * .5], [mid + 1, y2 - 30], [mid + hw * .16, y2 - 5], [mid + hw * .55, y2 + 6], [mid + hw * .95, y2 - 8], [mid + hw + 6, y2 - 32]], 12)
      const p = ease.inOut(prog(o.b, o.from + .18, o.from + .45)); if (p > 0) { g.save(); g.globalAlpha *= .86 * out; trace(g, P, 0, p, 6.4, RED, u => .82 + .3 * wander(u * 7, 5) + .12 * wander(u * 60, 6)); g.restore() }
    },
  }
}
// ================================================================ doodle: one line without lifting the pen: the word, and back underneath it a smile; then the two o's open their eyes
const ring = (cx, cy, rx, ry, a, z, n) => Array.from({ length: n + 1 }, (_, i) => { const w = lerp(a, z, i / n) * Math.PI / 180; return [cx + rx * Math.cos(w), cy + ry * Math.sin(w)] })
WORDS.doodle = () => {
  const P = smoothLine([[50, -37], ...ring(28, -26, 25, 26, -48, -352, 9), [54, -40], [57, -78], [58, -110], [54, -84], [55, -34], [62, -5], [76, -8], [86, -36], ...ring(112, -26, 25, 26, -150, -500, 11), [128, -55], [148, -44],
    ...ring(176, -26, 25, 26, -165, -500, 11), [196, -55], [213, -47], [234, -53], [262, -44], ...ring(242, -26, 25, 26, -62, -352, 9), [268, -40], [271, -78], [272, -110], [268, -84], [269, -34], [277, -4], [292, -14], [306, -60], [310, -102], [300, -112], [291, -86], [291, -34], [300, -4], [316, -8], [336, -30], [342, -47], [328, -53], [316, -34], [322, -8], [344, -1], [366, -14], [376, 10], [352, 38], [300, 40], [246, 22], [214, 20], [192, 40], [144, 58], [98, 42], [80, 18]], 12)
  const w = 372, eyes = [112, 176]
  return {
    w: w + 4,
    draw(g, o) {
      const p = clamp(.55 * ease.inOut(prog(o.b, o.from - .10, o.from + .50)) + .45 * prog(o.b, o.from - .10, o.from + .50)), z = ease.in(prog(o.b, o.from + .78, o.from + 1.0))
      g.save(); g.translate(o.x + (o.w - w) / 2 + 4, o.y); trace(g, P, z, p, 7.6, INK, u => .94 + .14 * wander(u * 26, 8))
      const open = smooth(prog(o.b, o.from + .44, o.from + .52)) * (1 - prog(o.b, o.from + .80, o.from + .88)), look = lerp(-8, 8, ease.inOut(prog(o.b, o.from + .63, o.from + .71))), up = -2
      if (open > 0) for (const x of eyes) { g.fillStyle = INK; g.beginPath(); g.ellipse(x + look, -26 + up, 7.6, 7.6 * open, 0, 0, 7); g.fill() }
      g.restore()
    },
  }
}
// ================================================================ secret: pressed into the paper without ink. One sees it only while the light comes from the side
const RELIEF = `uniform sampler2D m, soft; uniform vec2 l; uniform float k, deep;
void main(){ vec2 e=1.35/res; float a=texture(m,uv).a; vec2 d=vec2(texture(m,uv+vec2(e.x,0.)).a-texture(m,uv-vec2(e.x,0.)).a, texture(m,uv+vec2(0.,e.y)).a-texture(m,uv-vec2(0.,e.y)).a);
  vec2 f=3.6/res; vec2 s=vec2(texture(soft,uv+vec2(f.x,0.)).a-texture(soft,uv-vec2(f.x,0.)).a, texture(soft,uv+vec2(0.,f.y)).a-texture(soft,uv-vec2(0.,f.y)).a);
  float v=(dot(d,l)*1.05+dot(s,l)*.42)*k - a*deep*k*.075; v+= (noise(uv*res*.35)-.5)*.05*k*a; float q=clamp(abs(v),0.,.85); o=v>0.?vec4(vec3(1.,.985,.95)*q,q):vec4(vec3(.12,.11,.13)*q,q); }`
WORDS.secret = () => {
  const wd = word('secret', { font: 'serif-black', size: S }), pad = 8; let one, two
  return {
    w: wd.w + 2 * pad,
    draw(g, o, film) {
      const k = smooth(prog(o.b, o.from - .10, o.from - .01)) * (1 - .8 * smooth(prog(o.b, o.to - .22, o.to))); if (k <= .01) return   // the light from the side is there at once; just before the blows it leaves
      const z = g.getTransform().a, bw = Math.ceil((wd.w + 160) * z), bh = Math.ceil(220 * z); one ||= film.canvas(16, 16); two ||= film.canvas(16, 16)
      const make = (c, blur) => { if (c.width !== bw || c.height !== bh) { c.width = bw; c.height = bh } const q = c.getContext('2d'); q.setTransform(1, 0, 0, 1, 0, 0); q.clearRect(0, 0, bw, bh); q.filter = `blur(${blur * z}px)`; q.setTransform(z, 0, 0, z, 0, 0); drawWord(q, wd, 80, 140, { align: 'left', color: '#000', letter: (i, n, l) => ({ x: spread(l, o.q) }) }); q.filter = 'none' }
      make(one, .55); make(two, 2.8)
      const w = lerp(2.75, 1.75, prog(o.b, o.from - .04, o.to)), c = gl.run(RELIEF, { m: { image: one, slot: 'end-m' }, soft: { image: two, slot: 'end-s' }, l: [Math.cos(w), Math.sin(w)], k: k * 1.32, deep: 1 }, bw, bh)
      g.drawImage(c, o.x + pad - 80, o.y - 140, bw / z, bh / z)
    },
  }
}
// ================================================================ plan: circles and straight lines, drawn with the compass; its four lines run through the whole picture
export const RULES = [-82, -XH, 0, 36]                                   // where the lines of the plan lie against the baseline
WORDS.plan = () => {
  const r = XH / 2, x = [4.5, 78, 78 + 24 + r, 78 + 24 + 2 * r + 26], aEnd = x[2] + r, nx = aEnd + 30, nr = 22, w = nx + 2 * nr + 5, LW = 9.2
  return {
    w: w + 6,
    draw(g, o) {
      const t0 = o.from, d = (a, z) => ease.out(prog(o.b, t0 + a * .66 - .06, t0 + z * .66 - .06)), out = 1 - smooth(prog(o.b, o.to - .05, o.to + .01)); g.save(); g.translate(o.x + 3 + (o.w - this.w) / 2, o.y)
      g.lineCap = 'butt'; g.strokeStyle = BLUE; g.lineWidth = 1.15; g.globalAlpha *= .8 * out
      const circ = (cx, cy, rad, a, z) => { const k = d(a, z); if (k > 0) { g.beginPath(); g.arc(cx, cy, rad, -1.2, -1.2 + 6.2832 * k); g.stroke(); g.beginPath(); g.moveTo(cx - 7 * k, cy); g.lineTo(cx + 7 * k, cy); g.moveTo(cx, cy - 7 * k); g.lineTo(cx, cy + 7 * k); g.stroke() } }
      const pc = x[0] + r, h = LW / 2; circ(pc, -r, r + h, -.12, .14); circ(pc, -r, r - h, -.10, .16); circ(x[2], -r, r + h, -.06, .2); circ(x[2], -r, r - h, -.04, .22); circ(nx + nr, -XH + nr, nr + h, 0, .24); circ(nx + nr, -XH + nr, nr - h, .02, .26)
      for (const [i, v] of [x[0], x[1], aEnd, nx, nx + 2 * nr].entries()) { const k = d(-.10 + i * .03, .12 + i * .03); g.beginPath(); for (const e of [-h, h]) { g.moveTo(v + e, 70); g.lineTo(v + e, 70 - 190 * k) } g.stroke() }
      g.globalAlpha /= .8; g.strokeStyle = INK; g.lineWidth = LW; const ln = (x0, y0, x1, y1, k) => { if (k > 0) { g.beginPath(); g.moveTo(x0, y0); g.lineTo(lerp(x0, x1, k), lerp(y0, y1, k)); g.stroke() } }, ar = (cx, cy, rad, a, z, k) => { if (k > 0) { g.beginPath(); g.arc(cx, cy, rad, a, a + (z - a) * k, z < a); g.stroke() } }
      ln(x[0], -XH - h, x[0], RULES[3], d(.02, .16)); ar(pc, -r, r, Math.PI, 3 * Math.PI, d(.03, .24)); ln(x[1], RULES[0], x[1], 0, d(.08, .22)); ar(x[2], -r, r, 0, -2 * Math.PI, d(.08, .29)); ln(aEnd, -XH - h, aEnd, 0, d(.14, .27)); ln(nx, -XH - h, nx, 0, d(.17, .28)); ar(nx + nr, -XH + nr, nr, Math.PI, 2 * Math.PI, d(.2, .32)); ln(nx + 2 * nr, -XH + nr, nx + 2 * nr, 0, d(.27, .35))
      g.restore()
    },
  }
}
// ================================================================ melody: the lines of the plan become the five of the staff; the letters sit on the notes one hears here: G, B flat, E flat, D, F, D
const GAP = 23, MID = -27, NOTES = [2, 0, -3, -2, -4, -2]                 // half steps of the staff from the middle line, down = +
WORDS.melody = () => {
  const wd = word('melody', { font: 'bodoni', size: eq(.46, .86), track: .045 }), pad = 10
  return { w: wd.w + 2 * pad, draw(g, o) { drawWord(g, wd, o.x + pad, o.y, { align: 'left', color: INK, letter: (i, n, l) => { const s = o.t - beat(o.from - .07 + i * .022), k = spring(s, 5, .55), v = quick(o, .06); return { x: spread(l, o.q), y: MID + NOTES[i] * GAP / 2 + XH * .43 + 30 * (1 - k), a: clamp(s * 22) * v } } }) } }
}
/** The fine blue lines from the plan (beat P) to the end of the melody (P + 1): four of the plan, then five of the staff, then they fly out of the picture. */
export function rules(g, t, y, P) {
  const b = beats(t) - P; if (b < -.14 || b > 1.12) return
  const k = spring(t - beat(P + .43), 3.4, .62), out = ease.in(prog(b, .90, 1.10)), staff = [-2, -1, 1, 2, 0].map(n => MID + n * GAP); g.save(); g.fillStyle = BLUE
  for (let i = 0; i < 5; i++) {
    const p = i < 4 ? ease.out(prog(b, -.12 + i * .03, .12 + i * .03)) : ease.out(prog(b, .43, .58)), y0 = i < 4 ? lerp(RULES[i], staff[i], k) : staff[4], fly = out * (i < 2 ? -1 : i < 4 ? 1 : 0) * 640
    g.globalAlpha = .62 * p * (i === 4 ? 1 - smooth(prog(b, .84, .97)) : 1 - .5 * out); const L = W + 80, a = i % 2 ? W + 40 - L * p : -40; g.fillRect(a, y + y0 + fly - .6, L * p, 1.2 + out * 3)
  }
  g.restore()
}
// ================================================================ bedtime story: blackletter with a red initial; towards its end it falls asleep
WORDS.bedtime = () => {
  const wd = word('bedtime story', { font: 'fraktur', size: eq(.52, 1.12), track: .012 }), pad = 4
  return { w: wd.w + 2 * pad, draw(g, o) { drawWord(g, wd, o.x + pad, o.y, { align: 'left', color: INK, letter: (i, n, l) => { const k = prog(o.b, o.from - .13 + i * .012, o.from + .05 + i * .012), v = quick(o, .07), z = ease.in(prog(o.b, o.from + .14, o.to)) * Math.max(0, i - 8) / 4; return { x: spread(l, o.q), y: 14 * (1 - ease.out(k)) + 9 * z * z, r: .20 * z * z, a: smooth(k) * v, color: i === 0 ? RED : null } } }) } }
}
// ================================================================ the eight blows (108-111.5): "thought" in every coat there is, and with each blow one more letter of it is his own. The last blow is the stroke through the t
const COATS = [['anton', .733, 1.36], ['fraktur', .52, 1.14], ['bodoni', .46, 1.04], ['typewriter', .481, 1], ['round-heavy', .539, 1.06], ['wide', .526, .92]]
const UPTO = [1, 2, 3, 4, 5, 6, 7, 8]                                    // the last of his strokes that is written with each blow (stroke 1 and 8 are the lines through the two t)
export function blows() {
  const h = hand('thought'), first = i => i === 0 ? 0 : UPTO[i - 1] + 1, full = h.w * HW
  return UPTO.map((last, i) => {
    const rest = i < 6 ? word('thought'.slice(i + 1), { font: COATS[i][0], size: eq(COATS[i][1], COATS[i][2]) }) : null, at = i < 6 ? ownAt(last + 1) - (i === 0 ? 4 : 0) : full
    return { id: 'blow' + i, from: 108 + i / 2, w: HX + (rest ? at + rest.w + 6 : full + 7), draw(g, o) {
      const X0 = o.x + HX, hits = o.t - beat(o.from), jolt = Math.exp(-Math.max(0, hits) * 15)
      if (rest) { g.save(); g.translate(X0 + at, o.y); drawWord(g, rest, 0, 0, { align: 'left', color: INK, letter: (n, m, l) => ({ y: -9 * jolt * (hash2(i, n) - .2), r: (hash2(n, i + 9) - .5) * .12 * jolt, s: 1 + .13 * jolt }) }); g.restore() }
    }, hand(q, o) { const f = first(i); thought(q, o.x + HX, o.y, o.b, { upTo: last, p: k => k < f ? 1 : ease.out(prog(o.b, o.from - .06 + (k - f) * .10, o.from + .11 + (k - f) * .10)) }) }
    }
  })
}
