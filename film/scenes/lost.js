// Beats 32-40 (21.333-26.667 s). "What if nothing ever got lost?"
// FIRST PICTURE: the wall of `themselves`: night, level rows of handwriting straight from above, one every 54 units; a black round opens in its middle.
// 32-36 the rows bend round that hole and wind up; one rises: the wall is a galaxy of notes round a drop of ink, the words stand in it.
// 36.3-36.7 one falls into it. 36.7-39 inside, in the dark, a cone of light searches; it finds l, o, s, t, ? in five different notes, a marker strikes each.
// 39-40 the five come loose and are a word; the lamp turns to us, its round of light grows. LAST PICTURE: white, "lost?" in ink in the middle -> daylight paper.
import { W, H, BEAT, beat, prog, lerp, clamp, ease, spring, wander, hash, hash2, smooth, C, rgb } from '../lib/base.js'
import { word, drawWord } from '../lib/type.js'
import { hand, ribbon } from '../lib/hand.js'
import * as gl from '../lib/gl.js'
import * as st from '../lib/stage.js'
import { sheet, VERT, FRAG } from '../lib/script.js'
import { row, notes as wallNotes, K } from '../lib/wall.js'
const T0 = beat(32), SEG = 22, NIGHT = rgb(C.night)
let notes, meshes = {}

// ---- the whirl -----------------------------------------------------------------------------------------------------------------------------
const CAM = `uniform vec3 eye, right, up, fwd; uniform vec3 lens; uniform vec2 focus; // lens = f/960, f/540, f (units of 1920); focus = distance, aperture
vec4 see(vec3 p){ vec3 d=p-eye; float z=dot(d,fwd); return vec4(dot(d,right)*lens.x, dot(d,up)*lens.y, (z-1.)*.5, z); }
`
const WHIRL_V = `layout(location=0) in vec2 corner; layout(location=1) in vec4 a; layout(location=2) in vec4 b;
// a = middle of the line on the wall (x, y), number of its picture, size; b = layer, light, chance, length in units
uniform float hole, twist, reach, depth, time, late, swell, fall; ${CAM} ${VERT}
out vec2 uv; out vec3 at; out float soft, lit;
vec2 turn(vec2 p){ float r=length(p), rr=sqrt(r*r+hole*hole), q=reach/(rr+reach); float an=atan(p.y,p.x)+twist*q*q*q; return rr*vec2(cos(an),sin(an)); }
void main(){
  vec2 c=a.xy, e=vec2(6.,0.); float st=length(turn(c+e)-turn(c-e))/12.; float k=pow(st,-.42); float half_=.5*b.w*a.w;
  vec2 p=vec2(c.x+corner.x*2.*half_*k/st, c.y); vec2 m=turn(p), t=normalize(turn(p+e)-turn(p-e));
  float r=length(m); float zz=b.x*depth*smoothstep(hole*.9,hole*4.+700.,r) + swell*sin(m.x*.004+time*2.+m.y*.003)*40.;
  vec3 w=vec3(m,zz); float d=max(dot(w-eye,fwd),1.); soft=focus.y*abs(d-focus.x)/focus.x/(a.w*k);
  float v=corner.y*(13.+min(soft,9.)); w.xy+=vec2(t.y,-t.x)*(v-3.)*a.w*k;                                    // rows run to the right, their feet lie to the right of the way
  uv=uvOf(a.z,vec2((corner.x+.5)*b.w,v-3.)); at=w; gl_Position=see(w);
  float arm=exp(-c.y*c.y/(1500.*1500.)); float edge=1.-smoothstep(3300.+900.*b.z,5200.,length(c)*mix(.0,1.,late));
  float core=1.+1.6*exp(-(r-hole)*(r-hole)/(700.*700.)); float side=1.+.55*dot(normalize(m),vec2(-.8,.6));
  float own=b.y>0.?1.:smoothstep(.25,.9,late); lit=abs(b.y)*own*mix(1.,(.13+1.15*arm)*core*side*edge,late); lit*=smoothstep(40.,160.,d)*smoothstep(hole*(mix(1.02,1.07,late)+.25*fall),hole*(mix(1.18,1.34,late)+.65*fall)+.001,r);          // nothing hangs in the rim
}`
const WHIRL_F = `in vec2 uv; in vec3 at; in float soft, lit; out vec4 o; uniform float side, light, warm; uniform vec2 cut; ${FRAG}
void main(){ if(dot(at.xy,cut)*side<0.) discard; float a=ink(uv,soft)*lit*light; float r=length(at.xy); vec3 c=mix(vec3(.80,.86,1.),vec3(1.,.955,.87),clamp(warm*exp(-r/1500.),0.,1.)); a=min(a,1.); o=vec4(c*a,a); }`
const DOT_V = `layout(location=0) in vec2 corner; uniform vec4 where; out vec2 q; void main(){ q=corner*vec2(2.,1.)*1.2; gl_Position=vec4(where.xy+q*where.zw,0.,1.); }`
const DOT_F = `in vec2 q; out vec4 o; uniform float edge; uniform vec3 color; void main(){ float d=length(q); float a=1.-smoothstep(1.-edge,1.+edge,d); o=vec4(color*a,a); }`

function strip(inst, cols) {   // one line of handwriting = a band of SEG pieces; inst = Float32Array, 8 numbers a line
  const { gl: G } = st.stage(), v = []
  for (let i = 0; i <= SEG; i++) v.push(i / SEG - .5, -1, i / SEG - .5, 1)
  const vao = G.createVertexArray(); G.bindVertexArray(vao)
  const buf = (data, loc, size, stride, off, div) => { G.enableVertexAttribArray(loc); G.vertexAttribPointer(loc, size, G.FLOAT, false, stride, off); G.vertexAttribDivisor(loc, div) }
  G.bindBuffer(G.ARRAY_BUFFER, G.createBuffer()); G.bufferData(G.ARRAY_BUFFER, new Float32Array(v), G.STATIC_DRAW); buf(0, 0, 2, 0, 0, 0)
  G.bindBuffer(G.ARRAY_BUFFER, G.createBuffer()); G.bufferData(G.ARRAY_BUFFER, inst, G.STATIC_DRAW)
  for (let i = 0; i < cols; i++) buf(0, 1 + i, 4, cols * 16, i * 16, 1)
  G.bindVertexArray(null); return { vao, n: inst.length / (cols * 4) }
}
const camOf = c => ({ eye: c.eye, right: c.right, up: c.up, fwd: c.fwd, lens: [c.f / 960, c.f / 540, c.f] })

// how far one has got: every beat gives a push that starts hard and runs out softly
const push = (t, n, long = 1.5) => ease.outExpo(prog(t, beat(n), beat(n) + long * BEAT)) * .8 + .2 * smooth(prog(t, beat(n), beat(n) + 2.2 * BEAT))
function whirl(t) {
  const p1 = push(t, 32), p2 = push(t, 33), p3 = push(t, 34), p4 = push(t, 35), p5 = push(t, 36), drift = (t - T0) / BEAT
  const fall = ease.in(prog(t, beat(36.28), beat(36.72)))
  const hole = 138 * (1 - Math.exp(-Math.max(0, t - T0) * 15)) + 52 * p2 + 124 * p3 + 170 * p4 + 90 * p5
  const twist = .6 * p1 + 1.9 * p2 + 3.2 * p3 + 3.6 * p4 + 2.4 * p5 + .14 * drift, reach = 1000 + 500 * p2 + 700 * p3 + 900 * p4 + 500 * p5
  let far = 1500 * (1 + .08 * p1 + .5 * p2) * (1 + .7 * p3) * (1 + .6 * p4) * (1 + .12 * p5) * (1 + .012 * drift)
  const tilt = .02 * p1 + .12 * p2 + .30 * p3 + .36 * p4 + .16 * p5, roll = -.05 * p2 - .10 * p3 - .14 * p4 - .08 * p5 - .5 * fall
  far = lerp(far, 120, fall); const tl = tilt * (1 - fall)
  const cam = st.camera({ eye: [0, -Math.sin(tl) * far, Math.cos(tl) * far], to: [0, 0, 0], up: [0, 1, 0], roll, f: 1500 })
  return { cam, hole, twist, reach, far, tl, fall, late: clamp(.35 * p2 + .5 * p3 + .4 * p4), depth: 60 * p2 + 330 * p3 + 260 * p4, p: [p1, p2, p3, p4, p5] }
}
// The open shutter of the whirl in one pass: for every point of the picture the way over it of what lies on the wall (camera, hole and winding at the
// moment the shutter opens and when it closes), and along this way the picture of the middle, each point beginning somewhere else.
const SMEAR = `uniform sampler2D pic; uniform vec3 e0,r0,u0,f0, e1,r1,u1,f1, e2,r2,u2,f2; uniform vec3 w0,w1,w2; uniform float n, seed, fall; uniform vec2 near;
vec2 wall(vec2 s, vec3 e, vec3 r, vec3 u, vec3 f){ vec3 d=f*1500.+r*s.x+u*s.y; if(d.z>-60.) return vec2(1e9); return e.xy-d.xy*e.z/d.z; }
vec2 still(vec2 m, vec3 w){ float r=length(m), q=w.z/(r+w.z), a=atan(m.y,m.x)-w.y*q*q*q; return sqrt(max(r*r-w.x*w.x,0.))*vec2(cos(a),sin(a)); }
vec2 wound(vec2 p, vec3 w){ float r=length(p), rr=sqrt(r*r+w.x*w.x), q=w.z/(rr+w.z), a=atan(p.y,p.x)+w.y*q*q*q; return rr*vec2(cos(a),sin(a)); }
vec2 seen(vec2 m){ vec3 d=vec3(m,0.)-e1; float z=dot(d,f1); return z<1.?vec2(1e9):1500.*vec2(dot(d,r1),dot(d,u1))/z; }
void main(){ vec2 s=(uv*2.-1.)*vec2(960.,540.); vec2 a=wall(s,e0,r0,u0,f0), b=wall(s,e2,r2,u2,f2); vec2 A=s, B=s;
  if(a.x<1e8) A=seen(wound(still(a,w0),w1)); if(b.x<1e8) B=seen(wound(still(b,w2),w1)); if(abs(A.x)>1e8) A=s; if(abs(B.x)>1e8) B=s;
  vec2 da=mix(A-s,s*(near.x-1.),fall), db=mix(B-s,s*(near.y-1.),fall);     // at the end of the fall the wall is too near to be a wall: straight from the middle outwards
  da*=min(1.,420./max(length(da),1.)); db*=min(1.,420./max(length(db),1.));
  float way=length(da)+length(db); if(way<.7){ o=vec4(texture(pic,uv).rgb,1.); return; }
  float k=clamp(ceil(way*.5),6.,n), j=hash(gl_FragCoord.xy+seed*vec2(17.,31.)); vec4 c=vec4(texture(pic,uv).rgb,1.)*.25;     // what lies outside the picture is not known and does not count
  for(float i=0.;i<k;i++){ float q=(i+j)/k*2.-1.; vec2 p=(s+(q<0.?da*-q:db*q))/vec2(1920.,1080.)+.5, m=min(p,1.-p); c+=vec4(texture(pic,p).rgb,1.)*smoothstep(0.,.05,min(m.x,m.y)+.002); }
  o=vec4(c.rgb/c.a,1.); }`
function drawWhirl(g, t) {
  const s = whirl(t), w = g.canvas.width, h = g.canvas.height, { gl: G, canvas } = st.stage(w, h)
  G.clearColor(...NIGHT, 1); G.clear(G.COLOR_BUFFER_BIT); G.enable(G.BLEND)
  const R = s.hole * .985, ro = [Math.sin(0), 1]
  const lines = side => {
    const p = st.program(WHIRL_V, WHIRL_F); G.blendFunc(G.ONE, G.ONE_MINUS_SRC_COLOR)
    st.uniforms(p, { ...notes.u, ...camOf(s.cam), focus: [s.far, 26 * s.late], hole: s.hole, twist: s.twist, reach: s.reach, depth: s.depth, time: (t - T0), late: s.late, fall: smooth(prog(s.fall, 0, .4)), swell: 1 - s.late, side, cut: ro, light: .62 + .3 * s.late, warm: s.late })
    G.bindVertexArray(meshes.whirl.vao); G.drawArraysInstanced(G.TRIANGLE_STRIP, 0, (SEG + 1) * 2, meshes.whirl.n)
  }
  lines(1)
  const c = s.cam.see([0, 0, 0]), rad = s.cam.f * R / Math.sqrt(Math.max(c[2] * c[2] - R * R, 1)), q = st.program(DOT_V, DOT_F)
  G.blendFunc(G.ONE, G.ONE_MINUS_SRC_ALPHA); st.uniforms(q, { where: [c[0] / 960 - 1, 1 - c[1] / 540, rad / 960, rad / 540], edge: 1.2 / Math.max(rad, 2), color: NIGHT })
  G.bindVertexArray(meshes.whirl.vao); G.drawArrays(G.TRIANGLE_STRIP, 0, (SEG + 1) * 2)
  lines(-1); G.disable(G.BLEND); G.bindVertexArray(null)
  const U = {}; [whirl(Math.max(T0, t - 1 / 120)), s, whirl(t + 1 / 120)].forEach((q, i) => Object.assign(U, { ['e' + i]: q.cam.eye, ['r' + i]: q.cam.right, ['u' + i]: q.cam.up, ['f' + i]: q.cam.fwd, ['w' + i]: [Math.max(q.hole, .01), q.twist, q.reach] }))
  U.near = [whirl(Math.max(T0, t - 1 / 120)).far / s.far, whirl(t + 1 / 120).far / s.far]; U.fall = smooth(prog(s.fall, .12, .45))
  g.drawImage(gl.run(SMEAR, { pic: canvas, ...U, n: s.fall > 0 ? 40 : 28, seed: Math.floor(t * 60) % 97 }, w, h), 0, 0, W, H); return s
}

// ---- inside --------------------------------------------------------------------------------------------------------------------------------
// The five letters: in which line, which words stand round it, the strokes that are the letter, its beat, where it stands in the picture then, size there, turn.
const FOUND = [
  { ch: 'l', line: 36, from: 226, to: 306, strokes: [27], at: 37.0, x: 430, y: 346, k: 4.9, tilt: -.045 },
  { ch: 'o', line: 44, from: 213, to: 300, strokes: [27], at: 37.5, x: 676, y: 752, k: 5.4, tilt: .03 },
  { ch: 's', line: 40, from: 276, to: 340, strokes: [26], at: 38.0, x: 930, y: 300, k: 4.9, tilt: .02 },
  { ch: 't', line: 35, from: 200, to: 268, strokes: [25, 26], at: 38.5, x: 1226, y: 724, k: 5.1, tilt: -.035 },
  { ch: '?', line: 33, from: 116, to: 156, strokes: [20, 21], at: 39.0, x: 1592, y: 380, k: 5.2, tilt: .045 },
]
const SIZE = 4.0, LINE = 19                                   // size of all writing in here (space units a unit), and from line to line
const eye2 = t => { const s = (t - beat(37)) / BEAT; return [14 * wander(s * .55, 3) + 26 * s, 10 * wander(s * .6, 8), -46 * s - 260 * ease.inExpo(prog(t, beat(39), beat(40)))] }
const cam2 = t => { const e = eye2(t); return st.camera({ eye: e, to: [e[0] + .004 * wander(t * 1.3, 4), e[1], e[2] - 1], f: 1500 }) }
const APEX = [1500, -1150, -900], HALF = .108
/** Where the lamp points: it wanders over nothing, then goes from note to note, late and fast, a little past the aim and back. */
function lamp(t) {
  let a = [-120, 420, -1900]; const path = [[36.7, [820, 470, -1700]], ...FOUND.map(f => [f.at, f.world])]
  a = path[0][1]
  for (let i = 1; i < path.length; i++) { const at = beat(path[i][0]) + .03, k = clamp((t - at + .27) / .27), e = ease.inOut(k) + .045 * Math.sin(Math.PI * clamp((t - at) / .2)) * Math.exp(-6 * Math.max(0, t - at)); if (k > 0) { const lift = 60 * Math.sin(Math.PI * k) * (i % 2 ? 1 : -1); a = [0, 1, 2].map(j => lerp(a[j], path[i][1][j], e) + (j === 1 ? lift : 0)) } }
  a = [a[0] + 26 * wander(t * 2.1, 21), a[1] + 20 * wander(t * 2.3, 22), a[2]]
  const d = [0, 1, 2].map(j => a[j] - APEX[j]), l = Math.hypot(...d)
  const s = t - beat(36.7), on = s < 0 ? 0 : s < .05 ? .55 : s < .09 ? .12 : 1            // the contact of an old torch
  return { dir: d.map(x => x / l), on, far: l }
}
const SPOT = `uniform vec3 apex, aim; uniform float half_, on;
float spot(vec3 p){ vec3 d=p-apex; float l=length(d), a=acos(clamp(dot(d/l,aim),-1.,1.))/half_; float s=1.-smoothstep(.72,1.02,a); s*=.70+.42*exp(-a*a*4.)+.06*cos(a*17.); return on*s*clamp(2900./l,0.,1.2); }
`
const NOTES_V = `layout(location=0) in vec2 corner; layout(location=1) in vec4 a; layout(location=2) in vec4 b; layout(location=3) in vec4 c;
// a = middle x, y, line, size; b = z, light, turn, length; c = where the words begin in the line, the line without the letter, from when that one is shown
uniform float time; ${CAM} ${VERT}
out vec2 uv; out vec3 at; out float soft, lit;
void main(){ float x=corner.x*(b.w+4.)*a.w, tl=b.z; vec3 p=vec3(a.xy,b.x)+vec3(cos(tl)*x,sin(tl)*x,0.);
  float d=dot(p-eye,fwd); soft=focus.y*abs(d-focus.x)/focus.x/a.w; float v=corner.y*(13.+min(soft,9.)); p+=vec3(sin(tl),-cos(tl),0.)*(v-3.)*a.w;
  uv=uvOf(c.y>0.&&time>c.z?c.y:a.z,vec2(c.x+(corner.x+.5)*(b.w+4.)-2.,v-3.)); at=p; lit=b.y*smoothstep(90.,420.,d); gl_Position=see(p); }`
const NOTES_F = `in vec2 uv; in vec3 at; in float soft, lit; out vec4 o; uniform float dim; ${SPOT} ${FRAG}
void main(){ float s=spot(at); vec3 l=vec3(1.,.972,.92)*s*1.05+vec3(.30,.38,.56)*dim; float a=min(1.,ink(uv,soft)*lit*(1.+1.1*s)); o=vec4(min(l*a,1.),a); }`
// the light in the dust of the room
const BEAM = `uniform vec3 eye; uniform float f, thick; ${SPOT}
void main(){ vec3 d=normalize(vec3((uv.x*2.-1.)*960./f,(uv.y*2.-1.)*540./f,-1.)); float jit=hash(gl_FragCoord.xy+floor(t*60.)*7.), s=0.;
  for(int i=0;i<18;i++){ float z=200.+(float(i)+jit)*105.; vec3 p=eye+d*z; float b=spot(p); if(b>.001){ float n=noise3(p*.0042+vec3(t*.10,t*.05,0.))*.7+noise3(p*.013-vec3(0.,t*.2,0.))*.3; s+=b*(.35+1.2*n*n)*(1.-smoothstep(1250.,2050.,z)); } }
  s=s/18.*thick; o=vec4(vec3(.78,.86,1.)*s,s); }`
const MOTE_V = `layout(location=0) in vec4 a; uniform float time, px; ${CAM} ${SPOT} out float lit;
void main(){ vec3 p=a.xyz+vec3(40.*sin(time*.5+a.w*50.),30.*sin(time*.4+a.w*90.)+time*14.,30.*sin(time*.3+a.w*70.)); vec4 q=see(p); float d=q.w; float r=(1.1+2.2*a.w*a.w)*1500./max(d,50.)*.55+.018*abs(d-focus.x)*1500./max(d,60.)*.25; gl_PointSize=max(2.*r*px,1.5); lit=spot(p)*min(1.,6./(r*r))*smoothstep(80.,250.,d); gl_Position=q; }`
const MOTE_F = `in float lit; out vec4 o; void main(){ vec2 q=gl_PointCoord*2.-1.; float a=(1.-smoothstep(.55,1.,length(q)))*lit; o=vec4(vec3(1.,.97,.92)*a,a); }`
// a stroke of a text marker: broad tip, wet edges, the grain of the paper it does not reach
const MARK = `uniform float seed, wid;
void main(){ vec2 q=uv*vec2(wid,1.); float y=uv.y; float rough=(noise(vec2(q.x*9.,seed))-.5)*.022+(noise(vec2(q.x*40.,seed+4.))-.5)*.010; float e=.055;
  float a=smoothstep(e-.012,e+.012,y+rough)*smoothstep(e-.012,e+.012,1.-y+(noise(vec2(q.x*11.,seed+9.))-.5)*.025);
  float slant=(y-.5)*.10; a*=smoothstep(.05,.065,q.x-slant+(noise(vec2(y*14.,seed+2.))-.5)*.02)*smoothstep(.05,.065,wid-q.x+slant+(noise(vec2(y*12.,seed+3.))-.5)*.02);
  float st=noise(vec2(q.x*1.3,y*42.+seed*7.))*.6+noise(vec2(q.x*3.,y*95.+seed))*.4; float pool=smoothstep(.16,.05,min(min(y-e,1.-e-y),min(q.x-.06,wid-q.x-.06)));
  vec3 c=mix(vec3(1.,.875,.23),vec3(.98,.80,.10),st*.55+pool*.45); o=vec4(c*a,a); }`
const INKED = '#15131c', TIP = 17, BASE = 5.7                                               // width of the marker's tip in units of the writing; how far it reaches under the writing line in the end
function letterPath(name, ids, x0) { const h = hand(name), p = new Path2D(); for (const i of ids) { const q = h.parts[i], pts = []; for (let k = 0; k < q.n; k++) pts.push([q.s[2 * k] - x0, q.s[2 * k + 1], q.wid[k]]); ribbon(p, pts, .82) } return p }
// The notes: his lines cut between words into short ones, in their order
const name = l => 'line' + String(l).padStart(2, '0')
function wordsOf(l) { const w = []; for (const p of [...hand(name(l)).strokes].map(s => { let a = 1e9, b = -1e9; for (let k = 0; k < s.length; k += 2) { a = Math.min(a, s[k]); b = Math.max(b, s[k]) } return [a, b] }).sort((p, q) => p[0] - q[0])) { const e = w[w.length - 1]; if (e && p[0] - e[1] < 5.5) e[1] = Math.max(e[1], p[1]); else w.push([...p]) } return w }
function cut(l, a, b, most) { const o = []; for (const w of wordsOf(l)) { if (w[0] < a - .1 || w[1] > b + .1) continue; const e = o[o.length - 1]; if (e && w[1] - e.from < most) e.to = w[1]; else o.push({ l, from: w[0], to: w[1] }) } return o }
// His question mark of line 33, but with an open bow, no foot, and its point under the stem: alone in the middle of the picture it has to be read at once
const ASK = [[148.1, -7.0], [148.5, -8.3], [149.7, -9.2], [151.3, -9.2], [152.6, -8.2], [152.8, -6.8], [152.0, -5.5], [151.0, -4.4], [150.6, -3.2], [150.6, -1.8]], ASK_AT = [150.6, 1.7]
function askPath(x0) {
  const p = new Path2D(), pts = [], P = i => ASK[clamp(i, 0, ASK.length - 1)]
  for (let i = 0; i < ASK.length - 1; i++) for (let k = 0; k < 10; k++) { const u = k / 10, q = c => { const [a, b, d, e] = [P(i - 1)[c], P(i)[c], P(i + 1)[c], P(i + 2)[c]]; return .5 * (2 * b + (d - a) * u + (2 * a - 5 * b + 4 * d - e) * u * u + (3 * b - a - 3 * d + e) * u ** 3) }; pts.push([q(0) - x0, q(1), 1 + .10 * Math.sin((i + u) * .9)]) }
  pts.push([P(9)[0] - x0, P(9)[1], .9]); ribbon(p, pts, .82); p.moveTo(ASK_AT[0] - x0 + 1.12, ASK_AT[1]); p.arc(ASK_AT[0] - x0, ASK_AT[1], 1.12, 0, 7); return p
}
function prepareFound(film) {
  let x = 0; const gap = [2.9, 2.7, 2.6, 2.6, 0]
  FOUND.forEach((f, i) => {
    const h = hand(name(f.line)); let a = 1e9, b = -1e9, c = 1e9, e = -1e9; for (const j of f.strokes) for (let k = 0; k < h.strokes[j].length; k += 2) { a = Math.min(a, h.strokes[j][k]); b = Math.max(b, h.strokes[j][k]); c = Math.min(c, h.strokes[j][k + 1]); e = Math.max(e, h.strokes[j][k + 1]) }
    if (f.ch === '?') [a, b, c, e] = [147.7, 153.2, -10.0, 2.8]
    f.mid = (a + b) / 2; f.w = b - a; f.over = (c + e) / 2; f.path = f.ch === '?' ? askPath(f.mid) : letterPath(name(f.line), f.strokes, f.mid); f.home = x + f.w / 2; x += f.w + gap[i]
    const T = beat(f.at), cam = cam2(T), z = 1500 * SIZE / f.k; f.z = z; f.world = [cam.eye[0] + (f.x - 960) * z / 1500, cam.eye[1] - (f.y - 540) * z / 1500, cam.eye[2] - z]; f.size = SIZE
    f.pw = f.w + 6.4; const hi = 420, long = f.pw / TIP, wide = Math.round(hi * long), m = film.canvas(wide, hi); m.getContext('2d').drawImage(gl.run(MARK, { seed: i * 3.7 + 1.3, wid: long }, wide, hi), 0, 0); f.mark = m
  })
  for (const f of FOUND) f.home -= x / 2
}
function layNotes() {
  const inst = [], taken = [], all = Array.from({ length: 47 }, (_, l) => cut(l, 0, 1e9, 190)).flat()
  const block = (rows, x, y, z, k, tilt, light) => { for (const { p, r } of rows) { const w = p.to - p.from, u = p.at != null ? p.at : w / 2 + (r % 3 ? 0 : 3), v = r * LINE + (p.dy || 0), c = Math.cos(tilt), s = Math.sin(tilt); inst.push(x + (c * u + s * v) * k, y + (s * u - c * v) * k, p.l, k, z, light * (.85 + .3 * hash2(inst.length, 3)), tilt, w, p.from, p.alt || 0, p.off || 0, 0) } }
  for (const f of FOUND) {        // the note of a letter: its line, and what stands before and after it
    const me = { l: f.line, from: f.from, to: f.to, alt: 47 + FOUND.indexOf(f), off: beat(f.at) - beat(37) + .05 }, before = [...(f.line ? cut(f.line - 1, 0, 1e9, 76) : []), ...cut(f.line, 0, f.from, 76)], after = [...cut(f.line, f.to, 1e9, 76), ...(f.line < 46 ? cut(f.line + 1, 0, 1e9, 76) : [])], left = f.from - f.mid
    const rows = [me, ...after.slice(0, 1)].map((p, r) => ({ p: { ...p, at: left + (p.to - p.from) / 2 }, r })).concat(before.slice(-1).reverse().map((p, r) => ({ p: { ...p, at: left + (p.to - p.from) / 2 }, r: -1 - r })))
    block(rows, ...f.world, SIZE, f.tilt, 1.05); const a = Math.max(...rows.map(q => q.p.to - q.p.from)); taken.push([f.x + (left - 4) * f.k, f.y - 34 * f.k, f.x + (left + a + 3) * f.k, f.y + 28 * f.k])
  }
  // all the others: near ones first, then ever smaller ones into the gaps, until the dark is full of them
  for (let i = 0; i < 40000 && inst.length / 12 < 2600; i++) {
    const k = lerp(3.6, .42, Math.pow(Math.min(1, i / 14000), .30)) * (.85 + .3 * hash2(i, 61)), z = 1180 + 900 * Math.pow(clamp(1 - k / 3.7), 1.2) + 600 * hash2(i, 68) ** 3, K = k * z / 1500, n = 2 + Math.floor(hash2(i, 62) * 4), at = Math.floor(hash2(i, 63) * (all.length - n)), ps = all.slice(at, at + n), w = Math.max(...ps.map(p => p.to - p.from)) * k, h = n * LINE * k, X = hash2(i, 64) * 2300 - 190 - w / 2, Y = hash2(i, 65) * 1300 - 110 - h / 2, m = 3.2 * k + 3
    if (taken.some(b => X < b[2] + m && X + w > b[0] - m && Y < b[3] + m && Y + h > b[1] - m)) continue
    taken.push([X, Y, X + w, Y + h]); block(ps.map((p, r) => ({ p, r })), (X - 960) * z / 1500, (540 - Y - 13 * k) * z / 1500, -z, K, (hash2(i, 66) - .5) * .12, (.75 + .4 * hash2(i, 67)) * lerp(1.9, 1, clamp(k / 2.2)))
  }
  return new Float32Array(inst)
}
const HOME = { k: 15.5, y: 540 + 15.5 * 2.8 }
/** Where the letter is and how large: in its note, then on its way to the others. */
function placeOf(f, i, t) {
  const c = cam2(Math.min(t, beat(39.6))), p = c.see(f.world), k = f.size * 1500 / p[2], go = i < 4 ? beat(38.90) + i * .016 : beat(39.05), s = spring(t - go, i < 4 ? 2.3 : 2.9, .80), e = s
  const lift = Math.sin(Math.PI * clamp(e)) * (f.y < 540 ? 34 : -34)
  return { x: lerp(p[0], W / 2 + f.home * HOME.k, e), y: lerp(p[1], HOME.y, e) + lift, k: lerp(k, HOME.k, e), r: lerp(-f.tilt, 0, e), e }
}
function drawInside(g, t, film) {
  const w = g.canvas.width, h = g.canvas.height, { gl: G, canvas } = st.stage(w, h), c = cam2(t), L = lamp(t), out = smooth(prog(t, beat(39.12), beat(39.5))), on = L.on * (1 - smooth(prog(t, beat(39.12), beat(39.5))))
  const last = FOUND.findLast(f => t >= beat(f.at) - .12) || FOUND[0], prev = FOUND[Math.max(0, FOUND.indexOf(last) - 1)], sharp = lerp(prev.z, last.z, ease.inOut(prog(t, beat(last.at) - .12, beat(last.at) + .1)))
  const spot = { apex: APEX, aim: L.dir, half_: HALF, on }, u = { ...camOf(c), focus: [sharp, 4.5], ...spot, time: t - beat(37), dim: .30 * (1 - out) * (L.on ? 1 : .0) }
  G.clearColor(...NIGHT, 1); G.clear(G.COLOR_BUFFER_BIT); G.enable(G.BLEND); G.blendFunc(G.ONE, G.ONE_MINUS_SRC_COLOR)
  const p = st.program(NOTES_V, NOTES_F); st.uniforms(p, { ...found.u, ...u }); G.bindVertexArray(meshes.inside.vao); G.drawArraysInstanced(G.TRIANGLE_STRIP, 0, (SEG + 1) * 2, meshes.inside.n)
  const m = st.program(MOTE_V, MOTE_F); st.uniforms(m, { ...u, px: w / 1920 }); G.bindVertexArray(meshes.motes.vao); G.drawArrays(G.POINTS, 0, meshes.motes.n)
  G.disable(G.BLEND); G.bindVertexArray(null); g.drawImage(canvas, 0, 0, W, H)
  if (on > 0) { g.save(); g.globalCompositeOperation = 'screen'; g.imageSmoothingQuality = 'high'; g.filter = `blur(${3 * w / 1920}px)`; g.drawImage(gl.run(BEAM, { eye: c.eye, f: 1500, thick: 1.2, ...spot, t }, 480, 270), 0, 0, W, H); g.restore() }
}
let band
function drawFound(g, t, white, film) {
  const G = g, one = white > 0
  if (one) { band ||= film.canvas(g.canvas.width, g.canvas.height); g = band.getContext('2d'); g.setTransform(1, 0, 0, 1, 0, 0); g.clearRect(0, 0, band.width, band.height); g.setTransform(G.getTransform()); drawLetters(g, t, true, false); G.globalAlpha = 1 - white; G.drawImage(band, 0, 0, W, H); G.globalAlpha = 1; drawLetters(G, t, false, true) }
  else drawLetters(G, t, true, true)
}
function drawLetters(g, t, mark, ink) {
  for (let i = 0; i < 5; i++) {
    const f = FOUND[i], s = t - beat(f.at); if (s < 0) continue
    const q = placeOf(f, i, t), sweep = ease.out(clamp(s / .15)), top = lerp(f.over - TIP / 2, BASE - TIP, clamp(q.e))
    // as bright as the lamp makes it; it goes on glimmering when the lamp has gone on
    const seen = Math.max(clamp(q.e), .40 + .60 * Math.exp(-Math.max(0, s - .3) * 5)), dim = 1 - seen
    g.save(); g.translate(q.x, q.y); g.rotate(q.r); g.scale(q.k, q.k)
    if (mark) { g.save(); g.beginPath(); const x0 = -f.pw / 2, x1 = x0 + f.pw * sweep * 1.03; g.moveTo(x0 - 1, top - 1); g.lineTo(x1 + .8, top - 1); g.lineTo(x1 - .8, top + TIP + 1); g.lineTo(x0 - 1, top + TIP + 1); g.clip()
    g.drawImage(f.mark, x0, top, f.pw, TIP)
    if (dim > .01) { g.globalCompositeOperation = 'source-atop'; g.fillStyle = `rgba(11,12,16,${dim * .8})`; g.globalAlpha = 1; g.fillRect(x0 - .4, top, f.pw + .8, TIP) }
    g.restore() }
    g.fillStyle = INKED; if (ink && sweep > .45) g.fill(f.path)
    g.restore()
  }
}
let found
const WORDS = [['What', 32], ['if', 33], ['nothing', 34], ['ever', 35], ['got', 36]]

export default {
  shutter: 1 / 60,
  blur: t => t < beat(36.7) || beat(40) - t < .0085 ? 1 : t > beat(38.88) && t < beat(39.4) ? 14 : 3,       // the whirl has its own open shutter (SMEAR)
  async load(film, scene) {
    notes = wallNotes()
    const inst = []; for (let j = -105; j <= 105; j++) for (const l of row(j)) inst.push(l.x, l.y, l.n, K, l.off, l.light, l.chance, l.wide)
    // more of them at other depths, which come out of the dark when one is far enough away to see that there are thousands
    const more = (y, seed, from, dir) => { let x = from; for (let i = 0; x * dir < 6000; i++) { const n = Math.floor(hash2(seed * 31 + i, 5) * notes.w.length), wide = notes.w[n], cx = x + dir * wide * K / 2
      if (Math.hypot(cx, y) < 5700) inst.push(cx, y, n, K, (hash2(seed, i + 90) - .5) * 2.6, -(.75 + .5 * hash2(i, seed + 7)), hash2(i + 40, seed), wide); x += dir * (wide * K + 60 + 90 * hash2(i, seed + 77)) } }
    for (let j = -105; j <= 105; j++) more(j * 54 + 27, j + 5000, (hash2(j, 9) < .5 ? -1 : 1) * 40, 1), more(j * 54 + 27, j + 7000, -40, -1)
    meshes.whirl = strip(new Float32Array(inst), 2); 0
    // the notes inside, at every depth; none lies over a letter that is to be found
    prepareFound(film); found = sheet([...Array.from({ length: 47 }, (_, l) => ({ name: name(l) })), ...FOUND.map(f => ({ name: name(f.line), without: letterPath(name(f.line), f.strokes, 0) }))], { ppu: 5 })
    meshes.inside = strip(layNotes(), 3); console.log('! inside ' + meshes.inside.n)
    const { gl: G } = st.stage(), dust = []; for (let i = 0; i < 900; i++) { const z = -(200 + 2600 * hash2(i, 41)); dust.push((hash2(i, 42) - .5) * -z * 1.5, (hash2(i, 43) - .5) * -z * .9, z, hash2(i, 44)) }
    const vao = G.createVertexArray(); G.bindVertexArray(vao); G.bindBuffer(G.ARRAY_BUFFER, G.createBuffer()); G.bufferData(G.ARRAY_BUFFER, new Float32Array(dust), G.STATIC_DRAW); G.enableVertexAttribArray(0); G.vertexAttribPointer(0, 4, G.FLOAT, false, 0, 0); G.bindVertexArray(null); meshes.motes = { vao, n: dust.length / 4 }
  },
  draw(g, t, film) {
    film.look.bloom = .25; film.look.fringe = .45
    if (t < beat(36.7)) {
      const s = drawWhirl(g, t), n = WORDS.findLast(w => t >= beat(w[1])), go = s.fall
      if (n && go < .95) drawWord(g, word(n[0], { size: 60 }), W / 2, 557, { color: C.paper, a: (1 - smooth(go)) * smooth(prog(t, T0 + .015, T0 + .10)), scale: 1 })
      return
    }
    drawInside(g, t, film)
    // the lamp turns round to us: a round of light that opens behind the word until there is nothing but daylight
    const k = prog(t, beat(39.68), beat(40)), r = 1500 * ease.inExpo(k) + 40 * k, white = smooth(clamp((r - 160) / 420))
    if (k > 0) { const d = g.createRadialGradient(W / 2, H / 2, 0, W / 2, H / 2, r * 1.6 + 1); d.addColorStop(0, 'rgba(255,253,247,1)'); d.addColorStop(.52, 'rgba(255,253,247,1)'); d.addColorStop(.62, 'rgba(255,250,238,.55)'); d.addColorStop(1, 'rgba(255,246,228,0)'); g.fillStyle = d; g.globalAlpha = smooth(clamp(k * 5)); g.fillRect(0, 0, W, H); g.globalAlpha = 1 }
    drawFound(g, t, white, film)
  },
}
