// Beats 116-127. FIRST picture: exactly the last one of `every` (the sentence with its full stop). LAST picture: the round of the app's icon with the "b" across it, "BetterNotes", small below it "For Android."
// The ink of the whole sentence runs back into the full stop; it grows heavy, rolls to the middle and on its way turns its other side up: clay. There it lies down flat, a round cut out of paper; the b is drawn
// across it in one stroke of a pen (data/end_icon.json, from the icon of the app itself). 120-121.75, eight tones: with each the name is drawn out a notch from under the round, the last letters first: "Notes" is
// there on 121, "Better" comes before it; the round makes room and the whole stays in the middle. 122: the last drop is the full stop behind "For Android". Then the eye goes nearer very slowly and the light goes over the
// paper; 125.32-126.3 the light goes, the full stop is the last thing one sees.
import { W, H, beat, clamp, lerp, prog, smooth, ease, spring, wander } from '../lib/base.js'
import * as c from '../lib/closing.js'
import * as gl from '../lib/gl.js'
import { word, drawWord } from '../lib/type.js'
import { ribbon } from '../lib/hand.js'
import { setUp } from './every.js'
const CX = W / 2, CY = H / 2, CLAY = '#D3734F', U = 5.35, R = 25.35 * U, MID = [53.28, 54.35]          // U = pixels to one of the 108 units of the icon; MID = middle of its round
let icon, bPath, times
/** The outline of the round: 0 = an exact circle, 1 = as in the icon, cut by hand. */
function roundAt(k) { const p = new Path2D(), o = icon.round; for (let i = 0; i < o.length; i += 2) { const x = o[i] - MID[0], y = o[i + 1] - MID[1], f = lerp(R / U / Math.hypot(x, y), 1, k); p[i ? 'lineTo' : 'moveTo'](x * f, y * f) } p.closePath(); return p }
// ---------------------------------------------------------------- the way of the full stop
const GO = 116.10, THERE = 118.0, k_ = b => prog(b, GO, THERE)
const area = b => 470000 * k_(b) ** 2.1                                    // how much of the sheet has run into it
const radius = b => { const k = k_(b); return lerp(c.STOP, R * .66, k ** 1.25) }
let from0
const ball = b => { const k = k_(b), e = lerp(k * k * (3 - 2 * k), 1 - (1 - k) ** 2.4, k), over = 0; from0 ||= c.stopAt(beat(116.1)); return [lerp(from0[0], CX, e) + over, lerp(from0[1], CY, e) - 26 * Math.sin(Math.PI * e)] }
let steps = null
const STEP = 1 / 150
function way() { if (steps) return; steps = []; let turn = 0, last = ball(GO); for (let t = beat(GO); t < beat(THERE) + STEP; t += STEP) { const b = c.beats(t), p = ball(b), r = radius(b); turn += Math.hypot(p[0] - last[0], p[1] - last[1]) / r; steps.push({ p, turn, q: (area(b) - area(c.beats(t - STEP))), r }); last = p } }
/** Where the ink of the sheet has gone that was at x, y: it runs towards the full stop as water runs to a drain. */
const run = t => { const f = Math.min(steps.length, (t - beat(GO)) / STEP), n = Math.ceil(f); return (x, y) => {
  for (let i = 0; i < n; i++) { const s = steps[i], dx = s.p[0] - x, dy = s.p[1] - y, r2 = dx * dx + dy * dy, m = .5 * s.q / r2 * Math.min(1, f - i); if (m > .5 || r2 < s.r * s.r * .3) { x = s.p[0]; y = s.p[1]; const z = steps[n - 1].p; return [z[0], z[1], .3] } x += dx * m - dy * m * .22; y += dy * m + dx * m * .22 }
  const z = steps[Math.max(0, n - 1)].p, d = Math.hypot(z[0] - x, z[1] - y); return [x, y, clamp(d / 220, .25, 1)] } }
// ---------------------------------------------------------------- the ball: matt, ink on one side, clay on the other
const BALL = `uniform float turn, cap, flat_, r; uniform vec2 dir; uniform vec3 clay, ink;
void main(){ vec2 p=(uv*2.-1.)*1.02; float d=length(p), px=1.02*2./res.x; float a=1.-smoothstep(1.-px,1.+px,d); if(a<=0.){ o=vec4(0.); return; }
  float z=sqrt(max(0.,1.-min(d,1.)*min(d,1.))); vec3 n=vec3(p,z); vec3 ax=vec3(-dir.y,dir.x,0.); float c=cos(turn), s=sin(turn); vec3 q=n*c+cross(ax,n)*s+ax*dot(ax,n)*(1.-c);
  float e=(fbm3(q*3.2+4.)-.5)*.34+(noise3(q*11.)-.5)*.05; float w=fwidth(q.z+e)+1e-4; float k=smoothstep(-w,w,-(q.z+e)-cap);
  vec3 col=mix(clay,ink,k); vec3 l=normalize(vec3(-.52,.62,.62)); float li=max(0.,dot(n,l)); float sh=mix(.40+.74*li+.08*z, 1., flat_); sh*=mix(1.-.30*pow(1.-z,2.6),1.,flat_);
  col*=sh; col+=(1.-flat_)*mix(.035,.10,k)*pow(max(0.,dot(reflect(-l,n),vec3(0.,0.,1.))),14.); o=vec4(col*a,a); }`
// ---------------------------------------------------------------- the last lines
const NAME = 170, SUB = 58
let name, sub, L
function lay() { const as = word('BetterNotes', { font: 'serif', size: NAME }), air = .035 * NAME   // the ball of the r and the serif of the N need air between them (the same in title.js)
  name = { ...as, w: as.w + air, letters: as.letters.map(l => l.i < 6 ? l : { ...l, x: l.x + air }) }; sub = word('For Android', { font: 'serif-text', size: SUB, track: .012 })
  const left = (MID[0] - 22.2) * U, right = (84.8 - MID[0]) * U, gap = 50, all = left + right + gap + name.w, x0 = (W - all) / 2; L = { disc: x0 + left, name: x0 + left + right + gap, base: 552, sub: 552 + 84 }; END[1] = L.name - L.disc + name.w }
// the notches: with each of the eight tones so many letters more, counted from the end
const TONES = [[120, 1], [120.25, 2], [120.5, 3], [120.75, 4], [121, 5], [121.25, 7], [121.5, 9], [121.75, 11]]
/** Where the right end of the name is, counted from the middle of the round: at first hidden under it, at the end the whole name is out. */
const END = [R * .55, 0]
const end = t => { let v = END[0], was = v; for (const [b, n] of TONES) { const e = n === 11 ? END[1] : (n === 5 ? L.name - L.disc : R + 36) + name.w - name.letters[11 - n].x; v += (e - was) * spring(t - beat(b - .10), 2.7, .84); was = e } return v }
const discX = t => CX + (L.disc - CX) * (end(t) - END[0]) / (END[1] - END[0])
export default {
  async load(film) {
    setUp(film); lay(); icon = await (await fetch('data/end_icon.json')).json(); way()
    bPath = new Path2D(); for (const s of icon.b) { for (let i = 0; i < s.length; i += 2) bPath[i ? 'lineTo' : 'moveTo'](s[i] - MID[0], s[i + 1] - MID[1]); bPath.closePath() }
    // the time the pen needs: slow where it turns, quick on the straight, it sets off and stops gently
    const w = icon.way; let sum = 0; times = [0]; for (let i = 1; i < w.length; i++) { const a = w[Math.max(0, i - 3)], m = w[i], z = w[Math.min(w.length - 1, i + 3)], t1 = Math.atan2(m[1] - a[1], m[0] - a[0]), t2 = Math.atan2(z[1] - m[1], z[0] - m[0]); let bend = Math.abs(t2 - t1); if (bend > Math.PI) bend = 2 * Math.PI - bend; const u = i / w.length; sum += Math.hypot(m[0] - w[i - 1][0], m[1] - w[i - 1][1]) * (1 + bend * 1.5 + 1.6 * Math.max(0, 1 - u * 16) + .5 * Math.max(0, u * 14 - 13)); times.push(sum) }
    times = times.map(v => v / sum)
  },
  shutter: 1 / 90,
  blur: t => { const b = c.beats(t); return b > 116.6 && b < 118.0 ? 6 : b > 119.95 && b < 122 ? 3 : 1 },
  draw(g, t, film) {
    const b = c.beats(t); film.look = { ...film.look, grain: .04, vignette: .05, bloom: .10, fringe: .35 }
    c.view(g, t); c.ground(g, film, t)
    // ---- the ink of the sentence
    if (b < THERE) { g.save(); g.globalCompositeOperation = 'multiply'; const mv = b > GO ? run(t) : null; c.line(g, t, { move: mv }); g.restore(); c.ink(g, film, t, q => c.written(q, t, { move: mv })) }
    if (b < GO) { c.stop(g, t); return }
    const flat = smooth(prog(b, 117.80, 118.06)), lie = spring(t - beat(117.82), 2.4, .60), [bx, by] = ball(b), r = radius(b) + (R - radius(118)) * lie
    if (b < 118.14) { // ---- it rolls
      const i = Math.min(steps.length - 1, Math.floor((t - beat(GO)) / STEP)), rest = steps[steps.length - 1].turn - steps[Math.max(0, i)].turn, dir = [-1, .24], n = Math.hypot(...dir), z = g.getTransform().a, px = Math.max(24, Math.ceil(r * 2.04 * z))
      const lift = 1 - flat; g.save(); g.fillStyle = '#1d1712'
      for (const [far, bl, a] of [[.55, .42, .16], [.30, .18, .22], [.12, .07, .25]]) { g.save(); g.globalAlpha = a * lift * smooth(prog(r, 9, 24)); g.filter = `blur(${(r * bl).toFixed(2)}px)`; g.beginPath(); g.ellipse(bx + r * far * .75, by + r * far * .8, r * (1 + far * .1), r * (1 + far * .1), 0, 0, 7); g.fill(); g.restore() }
      g.restore()
      const cap = lerp(-1.5, .72, prog(b, 116.45, 117.85)), sq = 1 + .34 * 0
      g.drawImage(gl.run(BALL, { turn: -rest, cap, flat_: flat, r, dir: [dir[0] / n, dir[1] / n], clay: [.769, .412, .290], ink: [.047, .086, .216] }, px, px), bx - r * 1.02 * sq, by - r * 1.02 * sq, r * 2.04 * sq, r * 2.04 * sq)
    }
    if (b < 117.82) return
    // ---- and lies down: a round of coloured paper
    const size = r / R, dx = b < 119.8 ? CX : discX(t), show = smooth(prog(b, 117.98, 118.10)), shape = roundAt(smooth(prog(b, 117.95, 118.4)))
    if (b > 119.8) { // the name comes out from under the round
      g.save(); g.beginPath(); g.rect(dx, 0, W, H); g.clip(); g.globalCompositeOperation = 'multiply'
      const x = dx + end(t) - name.w; for (const q of [0, 1]) { g.save(); if (!q) { g.globalCompositeOperation = 'source-over'; g.globalAlpha = .75; g.translate(1.3, 1.6) } drawWord(g, name, x, L.base, { align: 'left', color: q ? c.INK : '#fff', a: 1 - smooth(prog(b, ...SINK)) }); g.restore() } g.restore()
    }
    g.save(); g.translate(dx, CY); g.scale(U * size, U * size)
    g.save(); g.globalAlpha = .26 * show; g.filter = `blur(${(3.2).toFixed(1)}px)`; g.translate(.55, .75); g.fillStyle = '#3a2a20'; g.fill(shape); g.restore()
    g.save(); g.globalAlpha = show; g.fillStyle = CLAY; g.fill(shape); g.clip(shape); g.globalCompositeOperation = 'multiply'; g.globalAlpha *= .9; g.scale(1 / U / size, 1 / U / size); g.drawImage(c.paperNow(), -W * .36, -H * .42, W, H); g.restore()
    // ---- the b
    const p = prog(b, 118.35, 119.62)
    if (p > 0) { let i = 1; while (i < times.length - 1 && times[i] < p) i++; const w = icon.way, k = clamp((p - times[i - 1]) / (times[i] - times[i - 1])), tip = [0, 1, 2].map(j => lerp(w[i - 1][j], w[i][j], k)), pts = [...w.slice(0, i), tip].map(q => [q[0] - MID[0], q[1] - MID[1], q[2]])
      const out = new Path2D(); ribbon(out, pts.map(q => [q[0], q[1], q[2] + (p < 1 ? .16 : .6)]), 1)
      g.save(); g.clip(out); g.fillStyle = '#171412'; g.fill(bPath, 'evenodd'); const dry = 1 - prog(b, 119.6, 120.6), m = pts.length; if (dry > 0) { g.filter = 'blur(1.6px)'; for (let j = 0; j < 4; j++) { const a = Math.max(0, m - 14 * (j + 1)), z = m - 14 * j; if (z - a < 2) break; const sh = new Path2D(); ribbon(sh, pts.slice(a, z).map(q => [q[0] - q[2] * .34, q[1] - q[2] * .36, .22]), 1); g.globalAlpha = .34 * (1 - j / 4) * dry; g.fillStyle = '#E9E4DA'; g.fill(sh) } } g.restore() }
    g.restore()
    if (b > 121.6 && b < SINK[1]) drawWord(g, sub, L.name + 6, L.sub, { a: 1 - smooth(prog(b, ...SINK)), align: 'left', color: '#4A443E', letter: i => { const q = ease.out(prog(b, 121.62 + i * .018, 121.84 + i * .018)); return { a: smooth(clamp(q * 1.3)), blur: 5 * (1 - q), y: 4 * (1 - q) } } })
    drop(g, t); out(g, t)
  },
}
// ---------------------------------------------------------------- the light goes (the last 0.9 s of the music, the film ends at 126.67): it closes around the full stop like an iris, the name sinks into the dark with it; at last there is
// only the point in a little light, alone for some pictures; then it is dark.
const DIM = [125.28, 126.30], SINK = [125.98, 126.24], OUT = [126.44, 126.56]
function out(g, t) {
  const b = c.beats(t); if (b <= DIM[0]) return
  const p = prog(b, ...DIM), x = L.name + 6 + sub.w + SUB * .115, y = L.sub - SUB * .057, R = 2300 * Math.pow(74 / 2300, smooth(p) * .55 + p * .45) * (1 - .12 * prog(b, DIM[1], OUT[1])), on = 1 - smooth(prog(b, ...OUT)), m = g.createRadialGradient(x, y, 0, x, y, 2000), pw = lerp(2.2, 4.4, p)
  const soft = smooth(prog(b, DIM[0], DIM[0] + .30)), at = r => on * lerp(1, 1 / (1 + (r / R) ** pw) ** 1.6, soft), deep = lerp(.12, 0, p) * (1 - p)
  for (let i = 0; i <= 48; i++) { const k = (i / 48) ** 3, v = at(k * 2000); m.addColorStop(k, `rgb(${[1, .985, .95].map((w, j) => Math.round(255 * clamp(v * lerp(1, w, p) + deep * p * j * .1))).join(',')})`) }
  g.save(); g.globalCompositeOperation = 'multiply'; g.fillStyle = m; g.fillRect(-60, -60, W + 120, H + 120); g.restore()
}
/** The last thing: a drop falls and is the full stop. */
function drop(g, t) {
  const s = t - beat(122), x = L.name + 6 + sub.w + SUB * .115, r = SUB * .076, y = L.sub - r * .75; if (s < -.3) return
  if (s < 0) { const k = 1 + s / .3, h = 1 - k * k, z = 1 / (1 - h * .9), px = CX + (x - CX) * z, py = CY + (y - CY) * z
    g.save(); g.globalAlpha = .2 * k * k; g.filter = `blur(${(1.5 + 30 * h).toFixed(1)}px)`; g.fillStyle = '#2A2622'; g.beginPath(); g.arc(x + 130 * h, y + 105 * h, r * (1 + h * 2), 0, 7); g.fill(); g.restore()
    g.save(); g.globalAlpha = clamp(1.25 - h * .8); if (h > .02) g.filter = `blur(${(13 * h * z ** .6).toFixed(1)}px)`; g.fillStyle = c.DEEP; g.beginPath(); g.arc(px, py, r * .95 * z, 0, 7); g.fill(); g.restore(); return }
  c.dot(g, x, y, r * (1 + .7 * Math.exp(-s * 13) * Math.cos(s * 34)), Math.exp(-s * 2.2), c.DEEP)
}
