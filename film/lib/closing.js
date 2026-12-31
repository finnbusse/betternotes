// The last sheet of the film (beats 100-127): the sentence "Every ____ you have, / written by hand." as one line that makes room for what stands in it. Used by scenes/every.js and scenes/sign.js.
// All places are functions of the time: `at(t)` gives where every part of the sentence is, `sentence(g, t, move)` draws it (move(x, y) -> [x, y, w?] may bend every point of it).
import { W, H, beat, clamp, lerp, prog, smooth, ease, spring, wander, hash2 } from './base.js'
import { word } from './type.js'
import { drawHand, cutHand, hand, tipOf } from './hand.js'
import * as gl from './gl.js'
export const S = 96, X = W / 2, BASE = 566, LEAD = 156, INK = '#191512', BLUE = '#1C327E', DEEP = '#0C1637', RED = '#B5372A', XH = S * .512
export const serif = t => word(t, { font: 'serif', size: S })
export const SP = S * .245                                             // the space between two words
/** A step of a value: goes over by `by` when the beat b comes. lead: how many beats earlier it lets go; f, d: how it swings. */
export const step = (t, b, by, f = 2.7, d = .74, lead = .14) => by * spring(t - beat(b - lead), f, d)
export const beats = t => t / beat(1)
/** Things a hair before the beat, there on the beat. */
export const come = (b, at, d = .16) => smooth(prog(b, at - d * .55, at + d * .45))
// ---------------------------------------------------------------- the paper: the colour of the icon's paper, light from the upper left; made once and kept
let sheet = null
// The same paper as in lib/look.js, but with the fibres worked out for every point and not taken from its tile: that tile has short straight seams in the middle of its edges, and here the eye rests on the sheet for seconds.
const PAPER = `uniform vec3 paper; uniform vec2 light, move; uniform float rough, zoom; uniform vec3 pool;
float sheet(vec2 q){ float f=0.; for(int i=0;i<4;i++){ float a=float(i)*.83+.3; mat2 m=mat2(cos(a),-sin(a),sin(a),cos(a)); vec2 z=m*q; f+=noise(vec2(z.x*.018,z.y*.33)+float(i)*31.)*.25; }
  float c=noise(q*.045)*.5+noise(q*.11)*.3+noise(q*.6)*.2; float v=.5+(f-.5)*.55+(c-.5)*.5, near=smoothstep(1.2,2.6,zoom);
  if(near>0.){ float h=0.; for(int i=0;i<3;i++){ float a=float(i)*1.21+.7; mat2 m=mat2(cos(a),-sin(a),sin(a),cos(a)); vec2 z=m*q; h+=noise(vec2(z.x*.06,z.y*1.1)+float(i)*17.)/3.; } v+=near*((h-.5)*.30+(noise(q*1.9)-.5)*.10); } return v; }   // near the eye: the single hairs of the paper
void main(){ vec2 q=(uv-.5)*res/zoom+move+4096.; float a=sheet(q), dx=sheet(q+vec2(1.3,0.))-a, dy=sheet(q+vec2(0.,1.3))-a;
  vec2 l=uv-light; float far=length(l*vec2(res.x/res.y,1.)); vec2 d=normalize(l+1e-4);
  float relief=dot(vec2(dx,dy),d)*rough*2.4; float fall=1.055-.13*smoothstep(0.,1.5,far); vec2 g=(uv-pool.xy)*vec2(res.x/res.y,1.); fall-=pool.z*(1.-exp(-dot(g,g)*1.9));
  vec3 c=paper*(fall+relief*.42+(a-.5)*rough*.07); c=mix(c,c*vec3(.972,.976,1.),smoothstep(.2,1.6,far)); o=vec4(c,1.); }`
/** the sheet as it was drawn last (a canvas) */
export const paperNow = () => sheet.c
/** The light on the sheet. It is still until the full stop has fallen; while the sentence stands (115.5-115.8, there the clock runs slowly) it goes a hand's width over the paper, and again under the name (122 to the end). */
export const lightAt = t => { const b = beats(t), a = smooth(prog(b, 115.5, 115.8)), e = prog(b, 121.6, 126.4) ** 1.15; return { light: [.24 + .10 * a + .20 * e, 1.1], pool: [.30 + .24 * a + .26 * e, .74 - .06 * a - .16 * e, .075 * smooth(prog(b, 115.5, 115.66)) * (1 - .35 * smooth(prog(b, 116.4, 118)) ) + .055 * smooth(prog(b, 121.4, 123.5))] } }
export function ground(g, film, t) {
  const { light, pool } = lightAt(t)
  const w = g.canvas.width, k = w / W, q = cam(t).sheet, up = rise(t), move = [(q.x - X) * k, (H / 2 - q.y + up) * k], key = [w, q.z, ...move, ...light, ...pool].map(v => v.toFixed(4)).join()
  if (!sheet || sheet.key !== key) { const c = sheet?.c && sheet.c.width === w ? sheet.c : film.canvas(w, w * 9 / 16), o = c.getContext('2d'); o.setTransform(k, 0, 0, k, 0, 0); o.drawImage(gl.run(PAPER, { paper: [.957, .949, .921], light, pool, rough: .40, zoom: q.z, move }), 0, 0, W, H); sheet = { key, c } }
  g.drawImage(sheet.c, q.x - W / 2 / q.z, q.y - H / 2 / q.z, W / q.z, H / q.z)
}
// ---------------------------------------------------------------- the gap: [beat, width, swings a second, damping, beats earlier]
export const HW = 7.05                                                 // size of his writing against the data
let gap = null, E, Y
/** widths: {beat: width} in order, given by the scene that knows the words. */
export function setGap(list) { gap = list }
export function load() {
  E = serif('Every'); Y = serif('you have,')
  // his line in three words, so that they stand a little nearer to each other than he wrote them
  for (const q of PARTS) fine(cutHand(LINE2, q[1], q[2], q[0]))
  own = hand('thought').strokes.map((s, i) => { let m = 1e9; for (let j = 0; j < s.length; j += 2) m = Math.min(m, s[j]); fine(cutHand('thought', i, i, 'thought#' + i)); return m })
}
const G = t => { let w = gap[0][1]; for (let i = 1; i < gap.length; i++) w += step(t, gap[i][0], gap[i][1] - gap[i - 1][1], gap[i][2], gap[i][3], gap[i][4]); return w }
/** Everything about the first line at the time t: x of "Every", of the gap, of "you have,", the width of the gap; y of its parts. */
export function line1(t) {
  const w = G(t), all = E.w + SP + w + SP + Y.w, x = X - all / 2
  return { x, gap: x + E.w + SP, w, you: x + E.w + SP + w + SP }
}
// the blows of the brass: on 100 the sheet is slapped down, 101-107 a push of the horns, 108-111.5 the eight blows. Everything takes them: the picture stands a hair too near and falls back.
export const BLOWS = [[100, 1.15], ...[101, 102, 103, 104, 105, 106, 107].map(b => [b, .16]), ...[0, 1, 2, 3, 4, 5, 6, 7].map(i => [108 + i / 2, .74 + .065 * i])]
export const hit = t => { let v = 0; for (const [b, a] of BLOWS) { const s = t - beat(b); if (s >= 0 && s < .5) v += a * Math.exp(-s * 17) } return v }
const side = t => { const i = Math.floor((beats(t) - 108) * 2); return i < 0 || i > 7 ? .3 : i % 2 ? 1 : -1 }
// ---------------------------------------------------------------- the eye. 100-108 a slow way towards the sheet; every one of the eight blows cuts a step nearer to the word, until on 112 his "thought" alone fills the picture;
// it stands; then the eye goes back while he writes, and has the whole sentence before the full stop falls.
const Z0 = 1, Z1 = 1.030, Z2 = 1.034, NEAR = 2.9, BACK = 112.32
const RIM = [1, 1, .945, 1.05, 1, 1, 1, 1]                                // the third blow leaves the comma free, the fourth clearly cuts through the first letter
const push = b => lerp(Z0, Z1, 1 - (1 - prog(b, 100, 108)) ** 2)
const mid = () => X - (Y.w - E.w) / 2                                    // the middle of the word in the gap: always the same place, however wide it is
/** 0 -> 1: the way back; sets off softly, comes to rest softly. */
const back = b => { const u = Math.max(0, b - BACK) / .335; return 1 - (1 + u) * Math.exp(-u) }
export function cam(t) {
  const b = beats(t); let z, x = X, y = H / 2, s = null
  if (b < 108) { z = push(b); s = { z: 1, x: X, y: H / 2 } }
  else if (b < BACK) { const i = Math.min(7, Math.floor((b - 108) * 2 + 1e-6)), u = (i + 1) / 8, zi = Z1 * (NEAR / Z1) ** u * RIM[i]; z = zi * (1 + .010 * (prog(b, 108 + i / 2, 108.5 + i / 2) - 1)); x = mid() + (X - mid()) * (1 - u) / zi + (i === 2 ? 24 : 0); y = lerp(H / 2, EYE, u); s = { z: zi * .985, x, y } }
  else { const p = back(b), k = (z = Math.exp(lerp(Math.log(NEAR), Math.log(Z2), p)), (1 / z - 1 / NEAR) / (1 / Z2 - 1 / NEAR)); x = lerp(mid(), X, k); y = lerp(EYE, H / 2, k); if (b > 115.45) { x = X; y = H / 2; s = { z: Z2, x, y }; z = (Z2 + .012 * smooth(prog(b, 116.2, 120.5)) + .006 * smooth(prog(b, 115.5, 115.8))) * (1 + .018 * prog(b, 122, 126.67)) } }
  return { z, x, y, sheet: s || { z, x, y } }
}
const EYE = 548                                                        // the height of the middle of his "thought"
/** Puts the picture before the eye; the blows let it land a hair too near and fall back. */
export function view(g, t) {
  const h = hit(t), q = cam(t), k = 1 + .036 * h
  g.translate(X, H / 2); g.rotate(.0028 * h * side(t)); g.scale(k * q.z, k * q.z); g.translate(-q.x, -q.y)
}
// the verse: three steps down (poem)
export const stair = t => step(t, 103, 1, 2.5, .72, .1) - step(t, 104, 1, 2.9, .8, .16)
const LINE = 138
/** The sheet is pushed up to make room for the second line: paper and all. */
export const rise = t => -(LEAD / 2 + 4) * back(beats(t))
export const base1 = t => BASE + rise(t)
// ---------------------------------------------------------------- the second line: all of it by hand
const LINE2 = 'byhand1', PARTS = [['wr_', 0, 9, 112.72, 113.92, 0], ['by_', 10, 11, 114.12, 114.44, 35], ['hand_', 12, 15, 114.55, 115.30, 30]]
export const line2 = t => { const y = base1(t) + LEAD; let x = 0; const at = PARTS.map(q => { x += q[5]; const a = x; x += hand(q[0]).w * HW; return a }), all = x + 20, x0 = X - all / 2; return { at: at.map(v => v + x0), y, stop: x0 + all - 4 } }
export const STOP = 8.6, STOPB = 115.5
/** Seconds since the full stop has landed, as the eye counts them: from 115.5 to 115.8 the clock of the film runs about 6.5 times slower than the beats, and a blow must not become jelly. */
export const landed = t => { const s = t - beat(STOPB), slow = beat(.3); return s <= 0 ? s : s < slow ? s * 6.5 : slow * 6.5 + s - slow }
export const stopAt = t => { const l = line2(t); return [l.stop, l.y - STOP * .72] }
/** A gentle blow that runs through the lines when the drop lands . */
const shock = (t, x, y) => { const [sx, sy] = stopAt(t), d = Math.hypot(x - sx, y - sy), s = landed(t) - d / 5200; return s <= 0 ? 0 : 3.4 * Math.exp(-s * 13) * Math.sin(s * 62) * Math.exp(-d / 620) }
/** The outline of a letter with every point sent through move(x, y); lines and curves are cut into pieces of a few pixels, so that they can be bent and drawn out. */
export function flow(cmds, move, x0 = 0, y0 = 0, piece = 5) {
  const p = new Path2D(); let ax = 0, ay = 0, sx = 0, sy = 0
  const run = (n, f) => { for (let k = 1; k <= n; k++) { const [x, y] = f(k / n), q = move(x + x0, y + y0); p.lineTo(q[0], q[1]) } }, many = d => Math.max(2, Math.ceil(d / piece)), to = (x, y) => { const bx = ax, by = ay; run(many(Math.hypot(x - bx, y - by)), u => [lerp(bx, x, u), lerp(by, y, u)]); ax = x; ay = y }
  for (const c of cmds) {
    if (c.type === 'M') { const q = move(c.x + x0, c.y + y0); p.moveTo(q[0], q[1]); ax = sx = c.x; ay = sy = c.y } else if (c.type === 'L') to(c.x, c.y)
    else if (c.type === 'Q') { const bx = ax, by = ay; run(many(Math.hypot(c.x1 - bx, c.y1 - by) + Math.hypot(c.x - c.x1, c.y - c.y1)), u => { const v = 1 - u; return [v * v * bx + 2 * v * u * c.x1 + u * u * c.x, v * v * by + 2 * v * u * c.y1 + u * u * c.y] }); ax = c.x; ay = c.y }
    else if (c.type === 'C') { const bx = ax, by = ay; run(many(Math.hypot(c.x1 - bx, c.y1 - by) + Math.hypot(c.x2 - c.x1, c.y2 - c.y1) + Math.hypot(c.x - c.x2, c.y - c.y2)), u => { const v = 1 - u; return [v ** 3 * bx + 3 * v * v * u * c.x1 + 3 * v * u * u * c.x2 + u ** 3 * c.x, v ** 3 * by + 3 * v * v * u * c.y1 + 3 * v * u * u * c.y2 + u ** 3 * c.y] }); ax = c.x; ay = c.y }
    else { to(sx, sy); p.closePath() }
  }
  return p
}
/** printed letters: pressed a little into the paper, so their lower right edge catches the light */
export const EDGE = [1.15, 1.35]
const place = (g, wd, xOf, y, color, t, move, a = 1, edge = 1) => {
  for (const l of wd.letters) {
    if (l.ch === ' ') continue
    const x = xOf(l), dy = shock(t, x, y), p = move ? flow(l.cmds, move, x, y + dy) : l.path
    g.save(); g.globalAlpha *= a; if (!move) { g.translate(x, y + dy); if (edge > .01) { g.save(); g.globalCompositeOperation = 'source-over'; g.globalAlpha *= .75 * edge; g.fillStyle = '#fff'; g.translate(...EDGE); g.fill(p); g.restore() } } g.fillStyle = color; g.fill(p); g.restore()
  }
}
/** "Every" and "you have,": the letters nearest to the gap feel it first, the others are drawn after. */
export function line(g, t, { move = null, a = 1, color = INK, edge = 1 } = {}) {
  const st = stair(t), y = base1(t)
  place(g, E, l => line1(t - .0055 * (4 - l.i)).x + l.x, y - LINE * st, color, t, move, a, edge)
  place(g, Y, l => line1(t - .0045 * l.i).you + l.x, y + LINE * st, color, t, move, a, edge)
}
// ---------------------------------------------------------------- his ink. Seen from so near it has to be ink: the strokes round and without corners, darker where it has gathered at the edge and where two lines cross,
// drawn out a little by the hairs of the paper, uneven as it dries. The strokes are first drawn as a mask (red = ink, green = how many lines lie here, blue = still wet), then a shader makes ink of it.
let own = null                                                         // where each of the nine strokes of his "thought" begins (data units)
export const ownAt = i => own[i] * HW
/** Makes the strokes of a writing of our own finer: six points for one, soft corners, a width that swells instead of jumping. */
function fine(h) {
  if (h.fine) return h; h.fine = true; let before = 0, at = 0
  for (const q of h.parts) {
    const pt = i => { const j = clamp(i, 0, q.n - 1); return [q.s[2 * j], q.s[2 * j + 1], q.wid[j]] }; let P = [pt(0)]
    for (let i = 0; i < q.n - 1; i++) { const a = pt(i - 1), b = pt(i), c = pt(i + 1), d = pt(i + 2); for (let k = 1; k <= 6; k++) { const u = k / 6; P.push([0, 1, 2].map(m => m === 2 ? lerp(b[2], c[2], u) : .5 * (2 * b[m] + (c[m] - a[m]) * u + (2 * a[m] - 5 * b[m] + 4 * c[m] - d[m]) * u * u + (3 * b[m] - a[m] - 3 * c[m] + d[m]) * u ** 3))) } }
    const n = P.length, run = [0]; for (let i = 1; i < n; i++) run.push(run[i - 1] + Math.hypot(P[i][0] - P[i - 1][0], P[i][1] - P[i - 1][1]))
    const soft = (i, m, sg) => { const r = Math.min(sg, .02 + .5 * Math.min(run[i], run[n - 1] - run[i])); let v = 0, w = 0; for (const e of [-1, 1]) for (let j = i + (e < 0 ? 0 : 1); j >= 0 && j < n && Math.abs(run[j] - run[i]) < 3 * r; j += e) { const g = Math.exp(-(((run[j] - run[i]) / r) ** 2) / 2) * ((j ? run[j] - run[j - 1] : 0) + (j < n - 1 ? run[j + 1] - run[j] : 0) + 1e-6); v += g * P[j][m]; w += g } return v / w }
    const s = new Array(2 * n), wid = new Float32Array(n), len = new Float32Array(n); for (let i = 0; i < n; i++) { s[2 * i] = soft(i, 0, .42); s[2 * i + 1] = soft(i, 1, .42); wid[i] = soft(i, 2, 1.3); if (i) len[i] = len[i - 1] + Math.hypot(s[2 * i] - s[2 * i - 2], s[2 * i + 1] - s[2 * i - 1]) }
    const gap = q.from - before; before = q.from + q.l; Object.assign(q, { s, wid, len, n, l: Math.max(len[n - 1], .8), from: at + gap }); at = q.from + q.l
  }
  h.total = at; return h
}
const INKED = `uniform sampler2D mask; uniform vec2 move; uniform float zoom, k; uniform vec3 thick;
void main(){ float u=zoom*k; vec2 e=u/res; float any=0.; for(int i=0;i<6;i++){ float a=float(i)*1.0472; any+=texture(mask,uv+vec2(cos(a),sin(a))*e*3.4).r; } any+=texture(mask,uv).r; if(any<=0.){ o=vec4(0.); return; }
  vec2 q=((uv-.5)*res/zoom+move)/k+4096.;                                                                // a point of the paper, in units of the film
  vec2 d=vec2(noise(q*vec2(.5,1.3)),noise(q*vec2(1.3,.5)+37.))-.5; d=d*1.1+(vec2(noise(q*1.7+11.),noise(q*1.7+71.))-.5)*.5; float loose=noise(q*.13+3.); vec2 p=uv+d*e*mix(.16,1.35,loose*loose);
  vec4 c=texture(mask,p)*.4; for(int i=0;i<4;i++){ float a=float(i)*1.5708+.6; c+=texture(mask,p+vec2(cos(a),sin(a))*e*.34)*.15; } if(c.r<.004){ o=vec4(0.); return; }
  float s=0.; for(int i=0;i<12;i++){ float a=float(i)*2.39996, r=sqrt((float(i)+.5)/12.)*3.1; s+=texture(mask,p+vec2(cos(a),sin(a))*e*r).r; } s/=12.;
  float rim=1.-smoothstep(.62,.99,s), lay=clamp(c.g/max(c.r,.01)*2.-1.,0.,1.), wet=c.b/max(c.r,.01);
  float den=.88+.34*rim*rim+(noise(q*.035+5.)-.5)*.46+(noise(q*.12+9.)-.5)*.16+(noise(q*vec2(.35,1.9))-.5)*.16+(noise(q*2.6)-.5)*.14+lay*.55+wet*.55;
  vec3 col=exp(-thick*den); o=vec4(col*c.r,c.r); }`
let layer = null
/** paint(q) writes with wetHand on a layer of its own; then the ink is laid on the paper. */
export function ink(g, film, t, paint) {
  const w = g.canvas.width, h = g.canvas.height, k = w / W, q = cam(t), hot = hit(t), z = q.z * (1 + .036 * hot); if (!layer || layer.canvas.width !== w) layer = film.canvas(w, h).getContext('2d')
  layer.setTransform(1, 0, 0, 1, 0, 0); layer.clearRect(0, 0, w, h); layer.setTransform(g.getTransform()); layer.globalCompositeOperation = 'lighter'; paint(layer)
  const T = [[28, 50, 126]].map(c => c.map(v => -Math.log(v / 255)))[0], got = gl.run(INKED, { mask: { image: layer.canvas, slot: 'end-ink' }, move: [(q.x - X) * k, (H / 2 - q.y + rise(t)) * k], zoom: z, k, thick: T }, w, h)
  g.save(); g.setTransform(1, 0, 0, 1, 0, 0); g.globalCompositeOperation = 'multiply'; g.drawImage(got, 0, 0); g.restore()
}
/** Written on the layer of ink(): every stroke for itself, wet where the pen has just been (dry 0..1). */
export function wetHand(g, name, { x, y, scale = HW, p = 1, move = null, dry = 0, width = 1.42 }) {
  if (p <= 0) return
  const h = hand(name), mv = move && ((px, py) => { const m = move(x + px * scale, y + py * scale); return [(m[0] - x) / scale, (m[1] - y) / scale, m[2]] })
  for (const q of h.parts) {
    const from = q.from / h.total, to = Math.min(p, (q.from + q.l) / h.total); if (to <= from) break
    drawHand(g, name, { x, y, scale, width, color: 'rgb(255,128,0)', from, p: to, move: mv })
    if (dry < 1 && !move) for (let i = 0; i < 5; i++) { const z = p - .06 * i, a = Math.max(from, z - .06), b = Math.min(to, z); if (b > a) drawHand(g, name, { x, y, scale, width, color: `rgb(0,0,${Math.round(150 * (1 - i / 5) * (1 - dry))})`, from: a, p: b }) }
  }
}
/** His "thought", stroke by stroke as the blows bring it; p(k) = how much of stroke k is there. */
const BROUGHT = [108, 108, 108.5, 109, 109.5, 110, 110.5, 111, 111.5]
export function thought(g, x, y, b, { p = () => 1, move = null, upTo = 8 } = {}) { for (let k = 0; k <= upTo; k++) wetHand(g, 'thought#' + k, { x: x + ownAt(k), y: y + 1, p: p(k), move, dry: prog(b, BROUGHT[k] + .1, BROUGHT[k] + 1.3) }) }
/** A pen that slows down at the turns and hurries on the way: part of the way for a part of the time. */
export const pace = k => { const e = .72 * ease.inOut(k) + .28 * k; return clamp(e) }
/** His word in the gap, once it is whole (from the last blow on; before that lib/words.js writes it), and the second line. */
export const HX = 11                                                   // where his word begins in the gap
export function written(g, t, { move = null } = {}) {
  const b = beats(t), l = line1(t), y = base1(t), full = HX + hand('thought').w * HW + 7
  if (b >= 112) thought(g, l.gap + (l.w - full) / 2 + HX, y + shock(t, l.gap + 200, y), b, { move })
  if (b < 112.7) return
  const m = line2(t); PARTS.forEach((q, i) => { if (b > q[3]) wetHand(g, q[0], { x: m.at[i], y: m.y + shock(t, m.at[i] + 100, m.y), p: pace(prog(b, q[3], q[4])), move, dry: prog(b, q[4], q[4] + 1.1) }) })
}
/** The full stop: falls from near the eye (large, out of focus), lands on 115.5, spreads, settles. */
export function stop(g, t) {
  const s = landed(t), [x, y] = stopAt(t)
  if (s < -.24) return
  if (s < 0) { // in the air: h = how near to the eye
    const k = 1 + s / .24, h = 1 - k * k, z = 1 / (1 - h * .86), px = X + (x - X) * z, py = H / 2 + (y - H / 2) * z, r = STOP * .92 * z, bl = 15 * h * z ** .6
    g.save(); g.globalAlpha *= .20 * k ** 2; g.filter = `blur(${(2 + 34 * h).toFixed(1)}px)`; g.fillStyle = '#2A2622'; g.beginPath(); g.arc(x + 150 * h, y + 120 * h, STOP * (1 + h * 1.6), 0, 7); g.fill(); g.restore()
    g.save(); g.globalAlpha *= clamp(1.25 - h * .75); if (bl > .4) g.filter = `blur(${bl.toFixed(1)}px)`; g.fillStyle = DEEP; g.beginPath(); g.arc(px, py, r, 0, 7); g.fill(); g.restore()
    return
  }
  dot(g, x, y, STOP * (1 + .55 * Math.exp(-s * 15) * Math.cos(s * 38)), Math.exp(-s * 2.6))
}
/** The drop lying on the paper: wet = how much it still shines. */
export function dot(g, x, y, r, wet = 0, color = DEEP) {
  g.save(); g.fillStyle = color; g.beginPath(); g.arc(x, y, r, 0, 7); g.fill()
  if (wet > .02) { g.globalAlpha *= wet * .8; g.globalCompositeOperation = 'source-over'; g.strokeStyle = '#DCE4F4'; g.lineCap = 'round'; g.lineWidth = r * .17; g.beginPath(); g.arc(x, y, r * .6, Math.PI * 1.08, Math.PI * 1.46); g.stroke() }
  g.restore()
}
