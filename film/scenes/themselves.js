// What if you could touch math?   beats 24-32: 24 What, 25 if, 26 you, 27 could, 28 touch, 29-32 math?
// ONE line, seen from three sides. FIRST PICTURE (beat 24): the lower rim of the eclipse has become a straight line of light, y = 552, black above, the last
// light below it. Its light runs together into one bead, the line is still and tight as a string, and above it he writes y = 0.0 sin(x), which is just that: a
// straight line. The words stand on it and leave a gap. In the gap a finger comes from the other side of the glass, lays itself on the bead (one sees its
// print, and the light shining through the flesh) and pulls: the string gives way, the number in the formula, in his hand, goes with it. On beat 28 it lets
// go: "touch" stands where it was, the string swings, the bead flies up and is the moon. The eye rises out of the plane of the line: it was a sea seen
// edge-on. It goes on rising until it looks straight down: the lines of the sea are lines of handwriting. LAST PICTURE (beat 32): the wall of lib/wall.js,
// from which `lost` starts.
import { W, H, C, beat, prog, lerp, ease, smooth, clamp, wander, rgb, mixc } from '../lib/base.js'
import { word, bent } from '../lib/type.js'
import { drawHand, hand, cutHand } from '../lib/hand.js'
import * as gl from '../lib/gl.js'
import * as st from '../lib/stage.js'
import { VERT, FRAG } from '../lib/script.js'
import { notes, row, ROW, K } from '../lib/wall.js'
import { rim, LINE } from './perfect.js'
const SEG = 200, FAR = 1500, TAU = 2 * Math.PI, NIGHT = rgb(C.night), LET = beat(28), D = Math.PI / 180
// ---- the water: [height, length, direction, runs per second] ----------------------------------------------------------------------------------
const LONG = 1240, PERIOD = beat(2), MAIN = TAU / LONG, SIDE = .00105     // the swell the letters ride on; SIDE leans its crests into the depth
const WAVES = [[46, 2300, 1.25, .22], [20, 760, -1.9, .42], [11, 410, 1.0, .60], [5.5, 210, 2.35, .85], [2.6, 104, .55, 1.25]].map(([a, l, d, w], i) => [a, TAU / l * Math.cos(d), TAU / l * Math.sin(d), w * TAU, l, i * 1.7])
// ---- the string: where the finger lies (world units = pixels while the eye is level), how far it is pulled, how it swings when it is let go ----------
const TOUCH = 316, LONGEST = 2600, MODES = 24, UNIT = 62.5          // a pull of UNIT is 1.0 in the formula
const PLUCK = (() => { const u = TOUCH / LONGEST + .5, c = Array.from({ length: MODES }, (_, i) => { const n = i + 1, k = n / (MODES + 1); return Math.sin(n * Math.PI * u) / (n * n) * Math.sin(Math.PI * k) / (Math.PI * k) }), top = c.reduce((a, v, i) => a + v * Math.sin((i + 1) * Math.PI * u), 0); return c.map(v => v / top) })()
const pulled = t => { const down = 9 * ease.out(prog(t, beat(27.06), beat(27.2))), far = 141 * ease.inOut(prog(t, beat(27.2), beat(27.9))) ** 1.15, k = prog(t, beat(27.6), beat(27.95)); return down + far + k * 1.3 * Math.sin(t * 71) + k * .8 * Math.sin(t * 113) }
const swing = t => { const s = t - LET; if (s < 0) { const p = pulled(t); return PLUCK.map(c => c * p) } const p = pulled(LET); return PLUCK.map((c, i) => p * c * Math.cos((i + 1) * TAU * s / .62) * Math.exp(-s * (3 + .42 * i))) }
const swell = t => ease.inOut(prog(t, LET, beat(29.05)))
/** The number in the formula: how high the line goes. */
const height = t => t < LET ? pulled(t) / UNIT : (pulled(LET) * Math.exp(-(t - LET) * 5) + 74 * swell(t)) / UNIT
const at = t => {                                        // everything the water needs at the moment t
  const sea = smooth(prog(t, beat(28.1), beat(29.4))), calm = smooth(prog(t, beat(30.5), beat(31.9)))
  return { ph: TAU * (t - beat(24.5)) / PERIOD, amp: 74 * swell(t), front: 1e5, more: sea * lerp(.75, 1.35, prog(t, beat(28.4), beat(30.6))), calm, T: t - beat(24), pl: t > beat(26.9) && t < beat(29.6) ? swing(t) : null }
}
const env = (x, s) => smooth(clamp((s.front - x) / 1100))
/** Height and slope of the line z = 0 at x. */
function water(x, s) {
  const e = env(x, s) * s.amp, q = MAIN * x - s.ph; let h = e * Math.cos(q), d = -e * MAIN * Math.sin(q)
  for (const [a, kx, , w, , p] of WAVES) { const u = kx * x - w * s.T + p; h += s.more * a * Math.sin(u); d += s.more * a * kx * Math.cos(u) }
  if (s.pl) for (let n = 0; n < MODES; n++) { const k = (n + 1) * Math.PI / LONGEST, u = k * (x + LONGEST / 2); h -= s.pl[n] * Math.sin(u); d -= s.pl[n] * k * Math.cos(u) }
  return [lerp(h, 40 * Math.sin(.004 * x), s.calm), lerp(d, .16 * Math.cos(.004 * x), s.calm)]
}
const SEA_V = `layout(location=0) in vec2 corner; layout(location=1) in vec4 a; layout(location=2) in vec4 b;
// a = kind (0 water below a line, 1 the line, 2 handwriting lying on the water), middle x, depth z, half length;  b = number of the writing, light, rank, length in units
uniform vec3 eye, right, up, fwd; uniform vec4 lens; uniform vec4 main_; uniform float front, more, calm, T, open, asText, high, body; uniform float pl[24], swings, clear, pull, grow; uniform vec4 wave[5]; uniform vec2 wmore[5]; ${VERT}
out vec2 uv; out vec3 at; out vec2 slope; out vec4 bend; flat out float kind; out float v, half_, soft, lit, dist, down;
vec4 see(vec3 p){ vec3 d=p-eye; float z=max(dot(d,fwd),1.); return vec4(dot(d,right)*lens.x, dot(d,up)*lens.y+lens.w*z, 0., z); }
vec2 curl; // how the slope changes with the depth
vec3 sea(float x, float z, float seg){ float e=smoothstep(0.,1.,(front-x)/1100.)*main_.x*mix(1.,.72,smoothstep(0.,520.,-z)), q=main_.y*x+main_.z*z-main_.w; float h=e*cos(q), dx=-e*main_.y*sin(q), dz=-e*main_.z*sin(q); curl=-e*main_.z*cos(q)*main_.yz;
  for(int i=0;i<5;i++){ vec4 w=wave[i]; float k=more*w.x*smoothstep(.55,.2,seg/wmore[i].x), u=w.y*x+w.z*z-w.w*T+wmore[i].y; h+=k*sin(u); dx+=k*w.y*cos(u); dz+=k*w.z*cos(u); curl-=k*w.z*sin(u)*w.yz; }
  if(swings>.5&&abs(z)<900.){ float q=exp(-abs(z)/260.); for(int n=0;n<24;n++){ float k=float(n+1)*3.14159265/2600., u=k*(x+1300.); h-=q*pl[n]*sin(u); dx-=q*pl[n]*k*cos(u); } }
  float u=.004*x+.003*z; vec3 c=vec3(40.*sin(u),.16*cos(u),.12*cos(u)); return mix(vec3(h,dx,dz),c,calm); }
void main(){ kind=a.x; float seg=2.*a.w/${SEG}.; float x=a.y+corner.x*2.*a.w, z=a.z; v=0.; half_=1.; soft=0.; down=0.; uv=vec2(0.);
  vec3 s=sea(x,a.z,seg); float far_=dot(vec3(0.,0.,a.z)-eye,fwd); dist=max(far_,1.);
  // lines come one after another out of the first one, before and behind it; far off only every second, fourth ... of them is there
  float o=a.z==0.?(kind<.5?body:1.):smoothstep(0.,1.,(open*1.3-log2(1.+abs(a.z)/54.)/(a.z<0.?17.:9.3))/.24);
  float tight=lens.z*max(eye.y,20.)*54.*exp2(b.z)/(dist*dist)+mix(0.,40.,smoothstep(.35,.8,-fwd.y)); float there=smoothstep(2.2,5.2,tight), nigh=smoothstep(2900.,1750.,dist);
  vec3 p; 
  if(kind<.5){ down=(1.-corner.y)*.5*(a.z==0.?high*2.2:high)*smoothstep(0.,300.,a.z-eye.z); p=vec3(x,s.x-down,a.z); lit=o; }
  else if(kind<1.5){ p=vec3(x,s.x,a.z); lit=o*there*(1.-asText*nigh); }
  else { float q=corner.y*13.; z=a.z-(q-3.)*${K}*(a.z==0.?grow:1.); s=sea(x,z,seg); p=vec3(x,s.x+1.,z); uv=uvOf(b.x,vec2((corner.x+.5)*b.w-5.,q-3.)); lit=o*asText*nigh*b.y*mix(there,1.,smoothstep(.5,.9,asText)); vec2 m=vec2(x/470.,(z-70.)/190.); float mm=dot(m,m); lit*=1.-.82*clear*exp(-mm*mm); }
  if(pull>0.){ float w_=pull*exp(-dot(p.xz,p.xz)/230000.); p.xz*=1.-.36*w_; p.y-=300.*w_; }   // the wall is drawn in towards the middle
  slope=s.yz; bend=vec4(curl,0.,0.); at=p; vec4 c=see(p);
  if(kind>.5&&kind<1.5){ vec4 c2=see(vec3(x+4.,s.x+4.*s.y,a.z)); vec2 t=(c2.xy/c2.w-c.xy/c.w)*vec2(960.,540.); vec2 n=normalize(vec2(-t.y,t.x)+1e-6); float k=lens.z/c.w; half_=.5*clamp(a.z==0.?2.7:2.1*k,.95,3.4); soft=a.z<-200.?min((-a.z-200.)*.006*k,10.):min(max(a.z-1400.,0.)*.0001,.7); v=corner.y*(half_+soft*1.6+1.2); c.xy+=n*v/vec2(960.,540.)*c.w; }
  if(kind>1.5) soft=a.z<-200.?(-a.z-200.)*.0022*(1.-smoothstep(.4,.95,-fwd.y)):max(dist-1750.,0.)*.0007;
  if(dist<60.||lit<.002) c=vec4(3.,3.,0.,1.); gl_Position=c; }`
const SEA_F = `in vec2 uv; in vec3 at; in vec2 slope; in vec4 bend; flat in float kind; in float v, half_, soft, lit, dist, down; out vec4 o;
uniform vec3 eye, moon, night; uniform float wet; uniform float T, calm, shine, first; ${FRAG}
float hash(vec2 p){ uvec2 q=uvec2(ivec2(floor(p)))*uvec2(1597334673u,3812015801u); uint n=(q.x^q.y)*1597334673u; return float(n)/float(0xffffffffu); }
float noise(vec2 p){ vec2 i=floor(p),f=fract(p); f=f*f*(3.-2.*f); return mix(mix(hash(i),hash(i+vec2(1,0)),f.x),mix(hash(i+vec2(0,1)),hash(i+vec2(1,1)),f.x),f.y); }
void main(){ vec2 sl=slope; if(kind<.5){ vec3 e=eye-at; float run=length(e.xz), ds=min(down/max(e.y/run+slope.y,.07),260.); sl-=bend.xy*ds*clamp(-e.z/run,-1.,1.); sl=clamp(sl,-1.2,1.2); }
  vec3 V=normalize(eye-at), Hv=normalize(V+moon); float fine=clamp(1.-dist/9000.,.15,1.);
  vec2 rough=(vec2(noise(vec2(at.x*.021+T*1.3,at.z*.37)),noise(vec2(at.x*.017-T*1.1,at.z*.29+40.)))-.5)*.34*fine; vec3 n=normalize(vec3(-sl.x-rough.x,1.,-sl.y-rough.y)), n0=normalize(vec3(-sl.x-rough.x*.45,1.,-sl.y-rough.y*.45));
  float glint=pow(max(dot(n,Hv),0.),210.)*shine, sheen=pow(max(dot(n0,Hv),0.),26.)*shine*mix(.32,1.,smoothstep(600.,1700.,dist)); float rimlight=clamp(.5-dot(sl,normalize(moon.xz+1e-4))*1.5,0.,1.); float haze=1.-exp(-dist/9000.);
  if(kind<.5){ float lead=first*first*step(abs(at.z),.5)*wet; vec3 c=mix(vec3(.018,.026,.060),vec3(.045,.066,.135),rimlight*exp(-down/60.)); c=mix(c,night*.55+vec3(.050,.080,.190)*exp(-down/210.)+vec3(.06,.08,.13)*exp(-down/26.),lead); c+=sheen*exp(-down/90.)*vec3(.29,.34,.45); c=mix(c,vec3(.040,.052,.092)+sheen*vec3(.28,.31,.37),haze*.8*(1.-lead)); c=mix(c,night,calm); o=vec4(c,1.)*lit; return; }
  if(kind<1.5){ float a=1.-smoothstep(half_-.7-soft*1.5,half_+.7+soft*1.5,abs(v)); a*=half_/(half_+soft*.8); float b=mix(.22+.42*rimlight+.12*haze,1.,first*step(abs(at.z),.5))+glint*1.8+sheen*.55; vec3 c=mix(vec3(.62,.72,.96),vec3(1.,.975,.92),clamp(glint*1.4+sheen*.6+first*step(abs(at.z),.5),0.,1.)); a*=lit*min(b,1.); o=vec4(c*a,a); return; }
  float a=ink(uv,soft)*lit*.62*mix(.55+.5*rimlight+glint*1.2+sheen*.5,1.,calm); a=min(a,1.); o=vec4(vec3(.80,.86,1.)*a,a); }`
let sea
function build() {
  const G = st.stage(16, 16).gl, corner = []; for (let i = 0; i <= SEG; i++) corner.push(i / SEG - .5, -1, i / SEG - .5, 1)
  const cb = G.createBuffer(); G.bindBuffer(G.ARRAY_BUFFER, cb); G.bufferData(G.ARRAY_BUFFER, new Float32Array(corner), G.STATIC_DRAW)
  const js = []; for (let j = 704; j > 256; j -= 16) js.push(j); for (let j = 256; j > 64; j -= 4) js.push(j); for (let j = 64; j >= -20; j--) js.push(j)
  const rank = j => { if (!j) return 9; let r = 0; while (j % 2 === 0 && r < 9) { j /= 2; r++ } return r }
  const make = (js, text) => { const v = []; for (const j of js) { const z = j * ROW, half = Math.max(1250, .74 * (z + FAR) + 200), r = rank(j); v.push(0, 0, z, half, 0, 1, r, 0, 1, 0, z, half, 0, 1, r, 0); if (text && j < 46) for (const l of row(j)) if (Math.abs(l.x) - l.wide * K / 2 < half) v.push(2, l.x, z, (l.wide / 2 + 5) * K, l.n, l.light, r, l.wide + 10) }
    const vao = G.createVertexArray(); G.bindVertexArray(vao); G.bindBuffer(G.ARRAY_BUFFER, cb); G.enableVertexAttribArray(0); G.vertexAttribPointer(0, 2, G.FLOAT, false, 0, 0)
    G.bindBuffer(G.ARRAY_BUFFER, G.createBuffer()); G.bufferData(G.ARRAY_BUFFER, new Float32Array(v), G.STATIC_DRAW); for (let i = 0; i < 2; i++) { G.enableVertexAttribArray(1 + i); G.vertexAttribPointer(1 + i, 4, G.FLOAT, false, 32, 16 * i); G.vertexAttribDivisor(1 + i, 1) } G.bindVertexArray(null); return { vao, n: v.length / 8 } }
  const back = js.filter(j => j >= 0), front = js.filter(j => j < 0); return { back: [make(back, false), make(back, true)], front: [make(front, false), make(front, true)] }
}
function drawSea(g, part, cam, s, o) {
  const { gl: G, canvas } = st.stage(g.canvas.width, g.canvas.height), p = st.program(SEA_V, SEA_F), m = sea[part][o.asText > 0 ? 1 : 0]
  G.clearColor(0, 0, 0, 0); G.clear(G.COLOR_BUFFER_BIT); G.enable(G.BLEND); G.blendFunc(G.ONE, G.ONE_MINUS_SRC_ALPHA)
  st.uniforms(p, { ...notes().u, eye: cam.eye, right: cam.right, up: cam.up, fwd: cam.fwd, lens: [cam.f / 960, cam.f / 540, cam.f, (540 - cam.cy) / 540], main_: [s.amp, MAIN, SIDE, s.ph], front: s.front, more: s.more, calm: s.calm, T: s.T, wave: WAVES.flatMap(w => [w[0], w[1], w[2], w[3]]), wmore: WAVES.flatMap(w => [w[4], w[5]]), high: 330, night: NIGHT, pl: s.pl || PLUCK, swings: s.pl ? 1 : 0,  ...o })
  G.bindVertexArray(m.vao); G.drawArraysInstanced(G.TRIANGLE_STRIP, 0, (SEG + 1) * 2, m.n); G.bindVertexArray(null); G.disable(G.BLEND)
  g.drawImage(canvas, 0, 0, W, H)
}
// ---- the formula, in his hand: the number is written anew for every value ------------------------------------------------------------------------
let parts
function pieces() {
  const cut = (n, a, b, as) => { const h = cutHand(n, a, b, as); let top = 1e9, low = -1e9; for (const q of h.strokes) for (let i = 1; i < q.length; i += 2) { top = Math.min(top, q[i]); low = Math.max(low, q[i]) } return { as, w: h.w, top, low } }
  const d = { 0: cut('m_90', 1, 1, 'z0'), 1: cut('m_34', 5, 5, 'z1'), 2: cut('m_224', 4, 4, 'z2'), 3: cut('m_a3', 3, 3, 'z3'), 4: cut('m_34', 1, 2, 'z4'), 5: cut('m_r25', 5, 6, 'z5'), 6: cut('m_c5', 2, 2, 'z6'), 9: cut('m_90', 0, 0, 'z9') }
  return { left: cut('m_yasin', 0, 2, 'y_is'), right: cut('m_yasin', 4, 11, 'sin_x'), d }
}
const NEAR = { 7: 6, 8: 9 }                               // he never wrote a 7 or an 8 for us: while it runs, the neighbour stands in
function formula(g, t, cam) {
  const p = prog(t, beat(24.1), beat(26.7)), gone = smooth(prog(t, beat(28.55), beat(28.95))); if (p <= 0 || gone >= 1) return
  parts ||= pieces(); const sc = 6.7, foot_ = cam.see([0, 552 - 296 + 26 * smooth(prog(t, LET, beat(29.3))), 0]), x0 = foot_[0] - 52.8 * sc, y = foot_[1], a = .94 * (1 - gone), still = Math.floor(t * 20 + .1667) / 20
  const w = 1.04, ink = C.paper
  drawHand(g, 'y_is', { x: x0, y, scale: sc, color: ink, width: w, p: prog(p, 0, .32), a }); drawHand(g, 'sin_x', { x: x0 + 69.5 * sc, y, scale: sc, color: ink, width: w, p: prog(p, .56, 1), a })
  const v = Math.max(0, Math.round(height(still) * 10)), one = n => parts.d[NEAR[n] ?? n], A = one(Math.floor(v / 10) % 10), B = one(v % 10), q = prog(p, .34, .55), tall = 10.4
  const digit = (o, mid, p) => { if (p <= 0) return; const k = sc * tall / Math.max(o.low - o.top, 6); drawHand(g, o.as, { x: x0 + mid * sc - o.w * k / 2, y: y - o.low * k + .4 * sc, scale: k, color: ink, width: w * sc / k, p, a }) }
  digit(A, 44.4, prog(q, 0, .42)); digit(B, 56.4, prog(q, .56, 1))
  if (q > .46) { g.globalAlpha = a; g.fillStyle = ink; g.beginPath(); g.ellipse(x0 + 50.3 * sc, y - .2 * sc, .95 * sc, .8 * sc, -.5, 0, 7); g.fill(); g.globalAlpha = 1 }
}
// ---- the words -------------------------------------------------------------------------------------------------------------------------------
const TEXT = 'What if you could touch', BORN = [24, 25, 26, 27, 28], LAST = 29
const spring = (s, f, d) => { if (s <= 0) return 0; const w = TAU * f, k = w * Math.sqrt(1 - d * d); return 1 - Math.exp(-d * w * s) * (Math.cos(k * s) + d * w / k * Math.sin(k * s)) }
/** Letters stand on the water: every point of their outlines goes to the line under it and up along what is upright there. */
function stand(g, l, x0, s, cam, { gap, k, up }) {
  if (up <= .01) return
  const place = (x, y) => { const X = x + x0, [h, d] = water(X, s), q = Math.hypot(1, d * k), lift = (gap - y) * up, p = cam.see([X - d * k / q * lift, h + lift / q, 0]); return [p[0], p[1]] }
  g.fill(bent(l, place, l.x))
}
/** Big letters stay stiff and only tilt; they keep their distances along the line at half their height, so that none runs into the next in a trough. */
function boats(g, w, s, cam, { gap, k, high, up }) {
  const at_ = x => { const [h, d] = water(x, s), q = Math.hypot(1, d * k); return [x, h, d * k / q, 1 / q] }, spot = x => { const [X, h, sn, cs] = at_(x); return [X - sn * high, h + cs * high] }
  const walk = far => { const dir = Math.sign(far); let x = 0, a = spot(0), left = Math.abs(far); for (let i = 0; i < 400 && left > 0; i++) { const b = spot(x + dir * 5), l = Math.hypot(b[0] - a[0], b[1] - a[1]), st_ = Math.min(1, left / l); x += dir * 5 * st_; left -= l; a = b } return x }
  for (const l of w.letters) { const u = up(l); if (u <= .004) continue; const [X, h, sn, cs] = at_(walk(l.x + l.w / 2 - w.w / 2)); g.fill(bent(l, (x, y) => { const a = x - l.w / 2, b = (gap - y) * u, p = cam.see([X + a * cs - b * sn, h + a * sn + b * cs, 0]); return [p[0], p[1]] })) }
}
function words(g, t, s, cam) {
  g.fillStyle = C.paper; g.globalAlpha = 1
  if (t < beat(29.2)) {
    const w = word(TEXT, { font: 'serif', size: 84 }), touch = w.letters[18], x0 = TOUCH - (touch.x + w.w) / 2; let n = 0
    for (const l of w.letters) { if (l.ch === ' ') { n++; continue } const born = t - beat(BORN[n]), i = l.i - TEXT.lastIndexOf(' ', l.i) - 1, up = spring(born + .02 - i * .012, 5.2, .55) * (1 - ease.in(prog(t, beat(28.6) + l.i * .007, beat(28.74) + l.i * .007))); stand(g, l, x0, s, cam, { gap: 9, k: .92, up }) }
  }
  // at the end it is pressed flat, letter after letter, into the line it stands on; out of the same line his writing gets up
  const press = i => ease.in(prog(t, beat(30.8) + i * .014, beat(31.42) + i * .014)); g.fillStyle = mixc(C.paper, '#8791A8', smooth(prog(t, beat(31.36), beat(31.52))))
  if (t >= beat(LAST) - .07 && t < beat(31.6)) boats(g, word('math?', { font: 'math-italic', size: 236, track: .015 }), s, cam, { gap: 14, k: .8, high: 70, up: l => spring(t - beat(LAST) + .07 - Math.abs(l.i - 2) * .018, 3.1, .5) * (1 - press(l.i)) })
  g.globalAlpha = 1
}
// ---- the finger, seen from the other side of the glass -------------------------------------------------------------------------------------------
const FINGER = `uniform float press, near, trace, light, T; void main(){ vec2 p=(uv-.5)*900.; p.y=-p.y; float c=cos(.30), s=sin(.30); vec2 q=vec2(c*p.x+s*p.y,-s*p.x+c*p.y);   // it comes from the lower right
  vec2 warp=vec2(fbm(q*.011+3.1),fbm(q*.011+9.7))-.5; float e=q.y/130.; vec2 r=vec2(92.*(1.-.13*max(-e,0.)),126.)*(.35+.65*press); float d=length(q/r)+(fbm(q*.03+5.)-.5)*.13; float patch_=(1.-smoothstep(.80,1.02,d))*smoothstep(0.,.12,press);
  vec2 u=q-vec2(5.,-20.)+warp*46.; float side=u.x+.0016*max(u.y,0.)*max(u.y,0.); float phi=length(vec2(side*(1.+.10*smoothstep(0.,90.,abs(side))),min(u.y,0.)*.86));
  phi+=3.8*smoothstep(.46,.62,noise(q*.026+vec2(20.,4.)))+3.8*smoothstep(.50,.66,noise(q*.031+vec2(3.,41.)));
  float rd=.5+.5*cos(6.2831853*phi/7.6), rough=noise(q*.13)*.6+noise(q*.42+9.)*.4; float ridge=smoothstep(.32,.88,rd+(rough-.5)*.46); ridge*=1.-.75*smoothstep(.70,.80,noise(q*.30+7.))*smoothstep(.6,.95,rd); ridge*=.72+.5*fbm(q*.05+30.);
  float L=length(p), glow=exp(-L/64.), wide=exp(-L/170.), line_=exp(-abs(p.y)/46.)*.35;
  // the flesh: light goes through it, warm; the finger behind it is only a dim shape that leaves downwards
  float t_=clamp(q.y/700.,0.,1.); float sd=length(q-vec2(0.,t_*700.))-(118.+34.*t_); float body=(1.-smoothstep(-70.,34.,sd))*near;
  vec3 warm=vec3(1.,.46,.24), pale=vec3(1.,.90,.80); vec3 col=warm*(body*(glow*.42+wide*.16)+patch_*(glow*.30+wide*.10));
  col+=mix(warm,pale,clamp(glow*1.5+.35,0.,1.))*ridge*patch_*(glow*1.15+wide*.42+line_)*.80;
  col*=light; col+=vec3(.72,.80,1.)*ridge*(1.-smoothstep(.80,1.02,length(q/vec2(92.*(1.-.13*max(-e,0.)),126.))+(fbm(q*.03+5.)-.5)*.13))*trace*(1.-trace)*(.3+1.1*fbm(q*.02+T))*.62;
  o=vec4(col,max(col.r,max(col.g,col.b))); }`
function finger(g, t, at_, pw) {
  const near = smooth(prog(t, beat(26.55), beat(27.05))) * (1 - ease.out(prog(t, LET, beat(28.22)))), press = ease.out(prog(t, beat(26.98), beat(27.24))), trace = prog(t, LET - .01, beat(28.75)) ** .6
  if (near <= 0 && trace >= 1 || t < beat(26.55)) return
  const size = 900 * (1 + .25 * (1 - smooth(prog(t, beat(26.55), beat(27.05))))), px = Math.round(size * pw / W)
  g.save(); g.globalCompositeOperation = 'lighter'; g.drawImage(gl.run(FINGER, { press: press * (.93 + .07 * prog(t, beat(27.2), beat(27.9))), near, light: t < LET ? 1 : Math.exp(-(t - LET) * 38), trace: t < LET ? 0 : Math.max(trace, .08), T: t }, px, px), at_[0] - size / 2, at_[1] - size / 2 + 60 * (1 - smooth(prog(t, beat(26.55), beat(27.05)))), size, size); g.restore()
}
const MOON = `uniform float r, k, soft; void main(){ vec2 p=(uv-.5)*res; float d=length(p), a=1.-smoothstep(r-soft,r+soft,d); vec2 q=p/r; float sea=smoothstep(.42,.68,fbm(q*1.15+vec2(3.1,8.4)))*.21+(fbm(q*4.+2.)-.5)*.09; vec3 c=vec3(1.,.985,.945)*(1.-k*sea)*(1.-k*.22*pow(clamp(d/r,0.,1.),5.));
  float halo=k*(.20*exp(-max(d-r,0.)/(r*.55))+.085*exp(-max(d-r,0.)/(r*2.6)))*(1.-smoothstep(res.x*.36,res.x*.5,d)); o=vec4(c*a+vec3(.62,.74,1.)*halo*(1.-a),a+halo*.6*(1.-a)); }`
export function camAt(t) {
  const rise = spring(t - beat(28.16), .70, .86), top = smooth(prog(t, beat(30.3), beat(32.01))), low = 11.5 * rise + 1.6 * prog(t, beat(29), beat(30.4)), pitch = lerp(low, 90, top)
  const roll = (1 - top) * rise * (.013 * wander((t - 16) * .55, 31) + .006 * Math.sin((t - 16) * 2.1)), dist = FAR + 60 * Math.sin(Math.PI * top)
  const c = st.camera({ eye: [0, Math.sin(pitch * D) * dist, -Math.cos(pitch * D) * dist], to: [0, 0, 0], up: pitch > 60 ? [0, Math.cos(pitch * D), Math.sin(pitch * D)] : [0, 1, 0], roll, f: 1500, cy: lerp(lerp(LINE, 590, rise), 540, top) }), right = c.right.map(v => -v), dot = (a, b) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2]      // here z runs away from us: x to the right
  return { ...c, right, see: p => { const d = p.map((v, i) => v - c.eye[i]), z = Math.max(dot(d, c.fwd), 1); return [c.cx + c.f * dot(d, right) / z, c.cy - c.f * dot(d, c.up) / z, z] }, pitch, top, rise }
}
export default {
  load() { sea = build() },
  blur: t => t > LET - .005 && t < beat(28.4) ? 9 : t > beat(27.2) && t < beat(27.9) ? 3 : t > beat(30.55) && t < beat(31.75) ? 6 : t > beat(31.75) ? 4 : 1,
  shutter: 1 / 100,
  draw(g, t, film) {
    const s = at(t), cam = camAt(t), open = prog(t, beat(28.15), beat(29.6)), pw = g.canvas.width
    // the last light under the line, then night
    const below = 1 - ease.out(prog(t, beat(24), beat(25.6)))
    if (below > .002 && t < beat(25.6)) { rim(g, t, film, { below: below ** 1.5 }) } else { g.fillStyle = C.night; g.fillRect(0, 0, W, H) }
    // the bead on the string, let go: the moon. Where it is in the picture says where its light comes from
    const q = t < LET ? 0 : lerp(ease.out(prog(t, LET, beat(29.75))), ease.inOut(prog(t, LET, beat(29.75))), .25), first = 1 - smooth(prog(t, beat(28.2), beat(29.7)))
    const goal = [470, 118], here = cam.see([TOUCH, water(TOUCH, s)[0], 0]), start = t < LET ? here : [960 + TOUCH, LINE + pulled(LET)]
    const way = (a, b, c) => (1 - q) ** 2 * a + 2 * q * (1 - q) * b + q * q * c, mx = way(start[0], start[0] - 60, goal[0]), my = way(start[1], -130, goal[1]), mr = lerp(8.5, 47, smooth(q))
    // once it hangs in the sky it stays there while the eye rises
    let sky = [mx, my]; const base = { ...camAt(Math.min(t, beat(30.25))) }, dir = (c, x, y) => { const v = [0, 1, 2].map(i => c.fwd[i] + c.right[i] * (x - 960) / c.f + c.up[i] * (c.cy - y) / c.f), l = Math.hypot(...v); return v.map(a => a / l) }, md = dir(t > beat(30.25) ? base : cam, mx, my)
    if (t > beat(30.25)) { const z = md[0] * cam.fwd[0] + md[1] * cam.fwd[1] + md[2] * cam.fwd[2]; sky = z > .05 ? [960 + cam.f * (md[0] * cam.right[0] + md[1] * cam.right[1] + md[2] * cam.right[2]) / z, cam.cy - cam.f * (md[0] * cam.up[0] + md[1] * cam.up[1] + md[2] * cam.up[2]) / z] : [-999, -999] }
    if (open > 0) { // night air over the horizon
      const hy = cam.cy - cam.f * Math.tan(cam.pitch * D); if (hy > -200) { const k = smooth(prog(t, beat(28.4), beat(29.7))), a = g.createLinearGradient(0, hy - 420, 0, hy + 10); a.addColorStop(0, 'rgba(26,36,70,0)'); a.addColorStop(1, `rgba(34,46,86,${.62 * k})`); g.fillStyle = a; g.fillRect(0, hy - 420, W, H - hy + 420) }
    }
    const moon = () => { const box = 760, pxs = Math.round(box * pw / W); g.drawImage(gl.run(MOON, { r: mr * pw / W, k: smooth(prog(q, .35, .95)), soft: .9 }, pxs, pxs), sky[0] - box / 2, sky[1] - box / 2, box, box) }
    if (q >= .5 && sky[1] > -400) moon()
    const asText = smooth(prog(t, beat(30.3), beat(31.2))), o = { open, wet: 1 - smooth(prog(open, 0, .35)), body: smooth(prog(t, beat(24.05), beat(25.2))), asText, clear: 1 - smooth(prog(t, beat(31.15), beat(31.6))), grow: ease.out(prog(t, beat(31.5), beat(31.82))), pull: prog(t, beat(31.56), beat(32)) ** 2.2, moon: md, shine: smooth(prog(q, .55, .98)) * (1 - smooth(prog(cam.pitch, 25, 60))), first }
    drawSea(g, 'back', cam, s, o)
    if (t < beat(28.8)) finger(g, t, t < LET ? here : start, pw)
    formula(g, t, cam)
    if (t < beat(31.7)) words(g, t, s, cam)
    if (q < .5) { // the light of the line runs together into it
      const k = smooth(prog(t, beat(24.3), beat(26))) * (1 + .25 * smooth(prog(t, beat(27.1), beat(27.9)))); if (k > 0) { const R = 120 * (q > 0 ? 1 + q : 1), a = g.createRadialGradient(sky[0], sky[1], 0, sky[0], sky[1], R); a.addColorStop(0, `rgba(255,244,224,${.34 * k})`); a.addColorStop(.18, `rgba(255,236,210,${.13 * k})`); a.addColorStop(1, 'rgba(255,230,200,0)'); g.fillStyle = a; g.fillRect(sky[0] - R, sky[1] - R, 2 * R, 2 * R); g.fillStyle = '#FFFBF1'; g.beginPath(); g.arc(sky[0], sky[1], mr * Math.min(k, 1), 0, 7); g.fill() }
    }
    if (open > 0) drawSea(g, 'front', cam, s, o)
    film.look.bloom = lerp(.5, .25, cam.top); film.look.vignette = lerp(.3, .22, cam.top)
  },
}
