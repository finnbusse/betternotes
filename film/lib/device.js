// The tablet: a real thing in space with a picture of the app on its glass. And "it.", which never moves.
//
//   import { device, full, mixPose, pin, project, drawIt, IT } from '../lib/device.js'
//   device(g, { image, key, slot }, pose, look)            image: ImageBitmap (clip.at(i)), canvas or picture; slot: 'write' = one place in memory for all frames of a clip,
//                                                          key: what is in it ('write/12'), so that the same picture is not sent twice (leave key out for a canvas that changes)
// pose (all may be left out): x, y = where the middle of the screen lies in the picture; w = width of the screen in units (1920 = as wide as the picture); z = nearer to us (+)
//   rx = the top leans away (radians, minus: towards us), ry = the right side turns away, rz = turned clockwise; persp = distance of the camera (2600; smaller = stronger perspective)
// look: aspect (w/h of the screen, else that of the image), focus [u, v] the point of the screen that is sharp, blur = how open the lens is (0 sharp, 60 soft, 200 macro),
//   glass 0..1.. = strength of the window in the glass, window {x, y, z, w, h} where it stands, frame = false: only the screen, dim 0..1 (light of the screen going out)
//   table: null, or { lift } = a table under it, parallel to it, `lift` units below its back, or { z, rx, ry } = a table of its own (z of its middle). Only the shadow is drawn (over whatever
//   you have painted) unless `color` [r,g,b] is given: then the table is drawn too, with sun = strength of the light that falls through the window, tint [r,g,b] = its colour, spill = how much the lit screen shines on the table round it (at night), light [x, y] where it falls.
// full({ u, v, zoom }) = the pose where only the screen fills the picture (zoom 1: just as wide as the picture), the point u, v of the screen in the middle of the picture.
// project(pose, aspect, u, v) = [x, y, size] of a point of the screen in the picture. pin(pose, aspect, [u, v], [x, y]) = the pose moved so that this point lies there. mixPose(a, b, k) between two.
import * as gl from './gl.js'
import { W, H, lerp } from './base.js'
import { word, drawWord } from './type.js'
const D0 = { x: W / 2, y: H / 2, z: 0, w: 1200, rx: 0, ry: 0, rz: 0, persp: 2600 }

/** "it." in the app part: the full stop is the drop of the film. x, y, r: the drop; right: where a verb ends; base: the baseline. */
export const IT = { x: 960, y: 540, r: 17, base: 557, size: 240, right: 742, font: 'serif' }
let itLetters
/** Draws "it." where it always is. dot: colour of the full stop (default: as the letters); a: how much of the letters is there; stop: how much of the full stop. */
export function drawIt(g, { color = '#171412', dot = color, a = 1, stop = 1, r = IT.r } = {}) {
  itLetters ||= word('it', { font: IT.font, size: IT.size })
  if (a > .002) drawWord(g, itLetters, IT.x - IT.r - 13, IT.base, { color, align: 'right', a })
  if (stop > .002) { g.save(); g.globalAlpha *= stop; g.fillStyle = dot; g.beginPath(); g.arc(IT.x, IT.y, r, 0, 7); g.fill(); g.restore() }
}

/** The matrix (rows) that turns a point of the device into one of the picture's space: x right, y up, z towards us. */
export function matrix({ rx = 0, ry = 0, rz = 0 }) {
  const a = Math.cos(rx), b = Math.sin(rx), c = Math.cos(ry), d = Math.sin(ry), e = Math.cos(-rz), f = Math.sin(-rz)
  // lies flat: first turned in its own plane, then leaned back (rx), then turned (ry)
  const z = [e, -f, 0, f, e, 0, 0, 0, 1], x = [1, 0, 0, 0, a, b, 0, -b, a], y = [c, 0, d, 0, 1, 0, -d, 0, c]
  return mul(y, mul(x, z))
}
const mul = (p, q) => { const r = []; for (let i = 0; i < 3; i++) for (let j = 0; j < 3; j++) r.push(p[3 * i] * q[j] + p[3 * i + 1] * q[3 + j] + p[3 * i + 2] * q[6 + j]); return r }
export function project(pose, aspect, u, v) {
  const p = { ...D0, ...pose }, m = matrix(p), a = (u - .5) * p.w, b = (.5 - v) * p.w / aspect
  const c = centre(p), x = c[0] + m[0] * a + m[1] * b, y = c[1] + m[3] * a + m[4] * b, z = c[2] + m[6] * a + m[7] * b, k = p.persp / (p.persp - z)
  return [W / 2 + x * k, H / 2 - y * k, k]
}
// x, y are where the middle is SEEN, also when it comes nearer
const centre = p => { const k = (p.persp - p.z) / p.persp; return [(p.x - W / 2) * k, (H / 2 - p.y) * k, p.z] }
export function pin(pose, aspect, uv, at) { let p = { ...D0, ...pose }; for (let i = 0; i < 6; i++) { const q = project(p, aspect, ...uv); p = { ...p, x: p.x + (at[0] - q[0]) / q[2] , y: p.y + (at[1] - q[1]) / q[2] } } return p }
export const full = ({ u = .5, v = .5, zoom = 1, aspect = 1.6 } = {}) => ({ ...D0, w: W * zoom, x: W / 2 + (.5 - u) * W * zoom, y: H / 2 + (.5 - v) * W * zoom / aspect })
export function mixPose(a, b, k) { const p = { ...D0, ...a }, q = { ...D0, ...b }, r = {}; for (const n in D0) r[n] = n === 'w' || n === 'persp' ? Math.exp(lerp(Math.log(p[n]), Math.log(q[n]), k)) : lerp(p[n], q[n], k); return r }

const SHADER = `
uniform sampler2D pic; uniform vec3 at, focusAt, winAt, table, tableN, tcol, sunAt; uniform mat3 rot; uniform vec2 half_, texSize, win; uniform vec4 body; // body: bezel, thickness, outer radius, inner radius
uniform float persp, blur, glass, flip, dim, framed, hasTable, paintTable, sun, scale, spill; uniform vec3 sunTint;
float box(vec2 p, vec2 b, float r){ vec2 q=abs(p)-b+r; return length(max(q,0.))+min(max(q.x,q.y),0.)-r; }
vec3 eye; 
// where the ray through this point of the picture meets the glass, in the device's own units
vec4 glassAt(vec2 px){ vec3 d=normalize(vec3(px,0.)-eye), o1=(eye-at)*rot, d1=d*rot; float s=-o1.z/d1.z; return vec4((o1+s*d1).xy,s,d1.z); }
float cocAt(float z){ float zf=persp-focusAt.z; return blur*abs(z-zf)/z; }       // in units of the picture
// the window: four panes far behind us, seen in the glass
float windowLight(vec3 p, vec3 r, float soft){ vec3 n=normalize(at-winAt); float k=dot(r,n); if(k>-.02) return 0.; float s=dot(winAt-p,n)/k; if(s<0.) return 0.; vec3 q=p+r*s-winAt; vec3 ux=normalize(cross(vec3(0.,1.,0.),n)), uy=cross(n,ux);
  vec2 w=vec2(dot(q,ux),dot(q,uy)); float e=box(w,win,40.); float a=1.-smoothstep(-soft,soft,e); float bars=smoothstep(0.,soft*.7+30.,abs(w.x)-24.)*smoothstep(0.,soft*.7+30.,abs(abs(w.y)-win.y*.33)-20.); return a*(.35+.65*bars)*(.75+.25*w.y/win.y); }
vec3 screenAt(vec2 px, float coc, float asp){
  vec4 c=glassAt(px); float e=1./scale; vec2 gx=(glassAt(px+vec2(e,0.)).xy-c.xy)/(2.*half_), gy=(glassAt(px+vec2(0.,e)).xy-c.xy)/(2.*half_); float R=max(.5,coc*scale);
  float minor=min(length(gx*texSize),length(gy*texSize)), major=max(length(gx*texSize),length(gy*texSize)); float lod=log2(max(minor*R*mix(.75,.62,smoothstep(1.,6.,R)),.0001)); if(R<=.51) lod=log2(max(sqrt(minor*major)*.55,.0001));
  vec2 uv0=c.xy/(2.*half_)+.5; vec3 s=vec3(0.); int n=R<=.51?6:(R<4.?12:22); for(int i=0;i<n;i++){ float r=sqrt((float(i)+.5)/float(n))*R, a=float(i)*2.39996; vec2 u=uv0+gx*r*cos(a)+gy*r*sin(a); u=clamp(u,.5/texSize,1.-.5/texSize); s+=textureLod(pic,vec2(u.x,mix(u.y,1.-u.y,flip)),max(lod,0.)).rgb; } return s/float(n); }
void main(){
  vec2 px=(uv-.5)*vec2(1920.,1920.*res.y/res.x); eye=vec3(0.,0.,persp); vec3 d=normalize(vec3(px,0.)-eye); vec3 N=rot*vec3(0.,0.,1.);
  vec4 h=glassAt(px); vec3 P=eye+d*h.z; float z=persp-P.z, coc=h.z>0.?cocAt(z):0., un=z/persp; float soft=(coc+.75/scale)*un;            // softness of an edge, device units
  vec2 outer=half_+vec2(body.x); float sd=box(h.xy,outer,body.z);
  vec4 res4=vec4(0.);                                                                             // premultiplied
  // ---- the table and what the tablet takes from its light
  if(hasTable>.5){ float s=dot(table-eye,tableN)/dot(d,tableN); vec3 T=eye+d*s; vec3 tl=(T-at)*rot, Ld=normalize(sunAt-T), ld=Ld*rot; float hg=max(-tl.z-body.y,0.);
    float dist=max(-tl.z,0.)/max(ld.z,.05); vec2 Q=(tl+ld*dist).xy; float pen=.16*dist+.006*half_.x; float e=box(Q,outer,body.z); float sh=1.-smoothstep(-pen,pen*1.25,e);
    float e2=box(tl.xy,outer,body.z); float near_=.055*half_.x+hg*.9; float ao=exp(-max(e2,0.)/near_)*.62/(1.+hg/(.35*half_.x)); float wide=exp(-max(e2,0.)/(.45*half_.x+hg))*.20;
    float dark=1.-(1.-sh*.50)*(1.-ao)*(1.-wide); vec3 shade=vec3(.045,.05,.075);
    if(paintTable>.5){ vec2 tq=T.xy; float grain_=(fbm(tq*.012+3.)-.5)*.05+(noise(tq*.35)-.5)*.022+(noise(vec2(tq.x*.9+tq.y*.2,tq.y*.05))-.5)*.02; float tc=cocAt(persp-T.z)*scale; grain_*=1./(1.+tc*.35);
      float fall=1.12-.34*smoothstep(0.,2300.,length(T-vec3(-700.,700.,0.)));
      // sun through the panes, far out of focus, lying across the table: warm white light, cool shade; the leaves before the window move a little
      vec2 q=T.xy-vec2(-330.,120.); q=mat2(.94,-.34,.34,.94)*q; q.x+=q.y*.45; float gx=1.-smoothstep(-70.,70.,box(q,vec2(1500.,560.),20.)); float mu=smoothstep(14.,105.,abs(mod(q.x+500.,1000.)-500.)); mu*=smoothstep(12.,85.,abs(q.y+60.));
      float leaf=smoothstep(.30,.66,noise(q*.0042+vec2(t*.05,1.7))*.6+noise(q*.011+vec2(3.,t*.07))*.4); float sunny=gx*mu*mix(1.,leaf,.42)*(1.-sh*.94); float lit=clamp(sun,0.,2.);
      vec3 c=tcol*(fall+grain_)*mix(vec3(1.),mix(vec3(.84,.875,.94),sunTint,sunny),min(lit,1.)); c+=tcol*max(lit-1.,0.)*sunny*vec3(.25,.23,.19); c=mix(c,shade*tcol*1.2,dark*.92); c+=spill*vec3(.80,.88,1.)*(exp(-max(e2,0.)/(.10*half_.x))*.10+exp(-max(e2,0.)/(.55*half_.x))*.055)*(1.+grain_*4.); res4=vec4(c,1.); }
    else res4=vec4(shade*dark*.9,dark*.9); }
  // ---- the edge: dark metal, rounded, one line of light on it
  if(framed>.5 && h.z>0.){ vec3 d1=d*rot; vec2 run=d1.xy/d1.z*(-body.y); float best=1e6, bs=0.; for(int i=0;i<=10;i++){ float s=float(i)/10.; float r=body.y*.5; float zz=(s-.5)*2.; float inset=r*.9*(1.-sqrt(max(0.,1.-zz*zz))); float e=box(h.xy+run*s,outer,body.z)+inset; if(e<best-1e-3){best=e;bs=s;} if(e<0.){ break; } }
    float al=1.-smoothstep(-soft*.6,soft,best); if(al>0.){ vec2 q=h.xy+run*bs; vec2 g2=vec2(box(q+vec2(1.,0.),outer,body.z)-box(q-vec2(1.,0.),outer,body.z),box(q+vec2(0.,1.),outer,body.z)-box(q-vec2(0.,1.),outer,body.z)); float zz=(bs-.5)*2.; vec3 n=normalize(vec3(normalize(g2+1e-5)*sqrt(max(.02,1.-zz*zz)),-zz*1.0)); n=rot*n;
      vec3 r=reflect(d,n); float w=windowLight(P,r,700.); vec3 m=vec3(.050,.052,.058)*(1.+.8*max(n.y,0.))+vec3(.62,.63,.66)*w*.8+vec3(.10,.105,.12)*pow(max(0.,1.-abs(dot(n,d))),3.); res4=mix(res4,vec4(m,1.),al); } }
  // ---- the glass
  if(h.z>0. && h.w<0.){ float al=framed>.5?1.-smoothstep(-soft,soft,sd):1.; if(al>0.){
      vec3 c=vec3(.017,.018,.021); float si=box(h.xy,half_,body.w); float on=framed>.5?1.-smoothstep(-soft,soft,si):1.-smoothstep(-soft,soft,box(h.xy,half_,0.)); if(framed<.5) al=on;
      if(on>0.) c=mix(c,screenAt(px,coc,1.)*.955*(1.-dim),on);
      vec3 r=reflect(d,N); float cosi=max(0.,-dot(d,N)); float F=.045+.955*pow(1.-cosi,5.); float w=windowLight(P,r,260.); c+=(vec3(.93,.97,1.05)*w*3.4+vec3(.10,.11,.13)*(.5+.5*r.y))*F*glass;
      // the ground edge of the glass: a hair of light where it meets the metal
      if(framed>.5){ float ln=smoothstep(soft+.0030*half_.x,0.,abs(sd+.0032*half_.x)); vec3 g3=rot*vec3(normalize(h.xy/outer*vec2(1.,1.)+1e-4)*.75,.66); c+=ln*vec3(.75,.78,.82)*(.05+.55*pow(max(0.,dot(normalize(g3),normalize(vec3(-.5,.75,.45)))),3.)); }
      res4=mix(res4,vec4(c,1.),al); } }
  o=res4; }`

/** Draws the tablet into the picture. See the head of this file. half: draw it at half size (for flights that are blurred anyway). */
export function device(g, screen, pose = {}, { aspect, focus = [.5, .5], blur = 0, glass = 1, window: win = {}, frame = true, dim = 0, table = null, bezel = .026, thick = .021, half = false } = {}) {
  const img = screen.image || screen, iw = img.width, ih = img.height, p = { ...D0, ...pose }, asp = aspect || iw / ih, m = matrix(p), c = centre(p), hw = p.w / 2, hh = hw / asp
  const fa = [(focus[0] - .5) * p.w, (.5 - focus[1]) * p.w / asp], fz = [0, 0, c[2] + m[6] * fa[0] + m[7] * fa[1]]
  // the window stands beyond the table: where the tablet lies on it, it is seen in the glass from an eye that looks flat enough (rx about .5 to .9), and sweeps over the glass when the eye rises
  const wv = table?.lift != null ? [-.22, .80, .60] : [-.26, .82, .42], wr = 3400, fixed = table?.lift != null
  const wn = { x: fixed ? c[0] + wr * (m[0] * wv[0] + m[1] * wv[1] + m[2] * wv[2]) : wr * wv[0], y: fixed ? c[1] + wr * (m[3] * wv[0] + m[4] * wv[1] + m[5] * wv[2]) : wr * wv[1], z: fixed ? c[2] + wr * (m[6] * wv[0] + m[7] * wv[1] + m[8] * wv[2]) : wr * wv[2], w: 760, h: 620, ...win }
  let tp = [0, 0, 0], tn = [0, 0, 1]
  if (table) if (table.lift != null) { const down = table.lift + thick * p.w; tn = [m[2], m[5], m[8]]; tp = [c[0] - tn[0] * down, c[1] - tn[1] * down, c[2] - tn[2] * down] } else { const q = matrix(table); tn = [q[2], q[5], q[8]]; tp = [0, 0, table.z || 0] }
  const scr = screen.image ? screen : { image: img }, still = scr.still
  const k = g.getTransform().a * (half ? .5 : 1), pw = Math.round(W * k), ph = Math.round(H * k)
  const out = gl.run(SHADER, {
    pic: { image: img, slot: scr.slot, key: scr.key, still, mip: true }, at: c, focusAt: fz, winAt: [wn.x, wn.y, wn.z], win: [wn.w, wn.h], table: tp, tableN: tn, tcol: table?.color || [0, 0, 0], sunAt: [-2100, 2700, 3400],
    rot: new Mat3(m), half_: [hw, hh], texSize: [iw, ih], body: [bezel * p.w, thick * p.w, .040 * p.w, .012 * p.w], persp: p.persp, blur, glass, flip: img instanceof ImageBitmap ? 1 : 0, dim, framed: frame ? 1 : 0,
    hasTable: table ? 1 : 0, paintTable: table?.color ? 1 : 0, sun: table?.sun ?? 1, sunTint: table?.tint || [1.20, 1.165, 1.09], spill: table?.spill || 0, scale: pw / W, t: scr.t || 0,
  }, pw, ph)
  g.drawImage(out, 0, 0, W, H)
}
/** The light of the same window lying on what is already painted (a page that fills the picture): multiplies it, cool in the shade of the bars, clear in the sun. k: strength; at [x, y]: moved by; size. */
export function daylight(g, { k = .5, t = 0, at = [0, 0], size = 1, shade = [.80, .855, .95] } = {}) {
  const s = g.getTransform().a, pw = Math.round(W * s / 2), ph = Math.round(H * s / 2)
  const out = gl.run(`uniform float k, size; uniform vec2 at; uniform vec3 shade; float box(vec2 p, vec2 b, float r){ vec2 q=abs(p)-b+r; return length(max(q,0.))+min(max(q.x,q.y),0.)-r; }
    void main(){ vec2 q=((uv-.5)*vec2(1920.,1080.)-at-vec2(-330.,120.))/size; q=mat2(.94,-.34,.34,.94)*q; q.x+=q.y*.45; float gx=1.-smoothstep(-90.,90.,box(q,vec2(1500.,560.),20.)); float mu=smoothstep(4.,125.,abs(mod(q.x+500.,1000.)-500.)); mu*=smoothstep(4.,105.,abs(q.y+60.));
      float leaf=smoothstep(.30,.66,noise(q*.0042+vec2(t*.05,1.7))*.6+noise(q*.011+vec2(3.,t*.07))*.4); float sunny=gx*mu*mix(1.,leaf,.38); o=vec4(mix(vec3(1.),mix(shade,vec3(1.,.998,.985),sunny),k),1.); }`, { t, k, size, at, shade }, pw, ph)
  g.save(); g.globalCompositeOperation = 'multiply'; g.imageSmoothingQuality = 'high'; g.drawImage(out, 0, 0, W, H); g.restore()
}
/** A 3 x 3 matrix given by rows, for gl.run. */
export class Mat3 { constructor(rows) { this.m = new Float32Array([rows[0], rows[3], rows[6], rows[1], rows[4], rows[7], rows[2], rows[5], rows[8]]) } }
