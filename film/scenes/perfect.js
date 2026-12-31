// What if every circle was perfect?   beats 16-24
// FIRST PICTURE (beat 16): a full disc of ink, r 300, in the middle on bright paper: the sun of `endless`. It shrinks into the point where a pen begins.
// A hand (only the shadow of its nib is seen) draws a circle round the words, crooked, in wet ink; the camera is held by hand, too. The pen rests. Everything
// stops. On beat 21 the line, the letters AND the camera snap to exact. Then the disc comes back and fits: an eclipse of ink on paper, lit from behind.
// LAST PICTURE (beat 24): we have fallen onto the lower rim of the disc: black above, one straight line of light at y = LINE. rim() draws it for `themselves` too.
import { W, H, C, beat, prog, lerp, ease, smooth, clamp, wander, hash } from '../lib/base.js'
import { word, drawWord } from '../lib/type.js'
import { paper } from '../lib/look.js'
import * as gl from '../lib/gl.js'
const cx = W / 2, cy = H / 2, R = 300, N = 192, TAU = 2 * Math.PI
export const LINE = 552
const SNAP = beat(21), STOP = beat(20.84), DOWN = beat(16.62), REST = beat(20.18)
const WORDS = [['What', 16], ['if', 17], ['every', 18], ['circle', 19], ['was', 20]]
const from = 1.98, all = TAU + .27                       // the pen starts at eleven o'clock, runs against the clock and overshoots
/** How far from the middle the hand is after the angle s: egg-shaped, leaning, it does not come back to where it began. */
const crooked = s => { const a = from + s, q = s / all
  return R * (1.012 + .064 * Math.cos(2 * (a - .62)) + .021 * Math.cos(3 * a + .9) - .045 * Math.cos(a + .5) + .012 * wander(s * 1.7, 3) + .0032 * wander(s * 6.1, 5) + .0011 * wander(s * 21, 6) + .085 * smooth(clamp((s - 4.9) / 1.65)) - .02 * Math.exp(-s * 2.2) + .012 * q) }
/** How far the pen has come (an angle). A hand is slow at the start, quick on the way down and up, it hesitates before it closes. */
const run = t => { const q = prog(t, DOWN, REST), e = .55 * ease.inOut(q) + .45 * q; return all * clamp(e + .022 * Math.sin(TAU * q * 1.5) * q * (1 - q) * 4 - .016 * Math.sin(TAU * q * 3) * q * (1 - q) * 4) }
const when = (() => { const a = []; let t = DOWN; for (let i = 0; i < N; i++) { const s = all * i / (N - 1); while (run(t) < s && t < REST) t += .002; a.push(t) } return a })()
/** The snap: over in two pictures, a hair too far, then still. */
const click = (s, f = 8.5, d = .42) => { if (s <= 0) return 0; const w = TAU * f, wd = w * Math.sqrt(1 - d * d); return 1 - Math.exp(-d * w * s) * (Math.cos(wd * s) + d * w / wd * Math.sin(wd * s)) }

// ink on paper, analytically: the line (as radii round the middle), a disc, the shadow of pen and hand, the jolt that goes through the sheet
const INK = `uniform vec4 view, disc; uniform float a0, all, upto, rc[${N}], hw[${N}], wet[${N}], line, pool, poolWet; uniform vec2 tip, dir; uniform float lift, pen, shade, jolt, joltA, dry, dusk;
float curve(float s, int w){ float x=clamp(s/all,0.,1.)*${N - 1}.; int i=int(min(floor(x),${N - 2}.)); float f=x-float(i); int b=max(i-1,0), d=min(i+2,${N - 1});
  if(w==1) return mix(hw[i],hw[i+1],f); if(w==2) return mix(wet[i],wet[i+1],f);
  float p0=rc[b],p1=rc[i],p2=rc[i+1],p3=rc[d]; return p1+.5*f*(p2-p0+f*(2.*p0-5.*p1+4.*p2-p3+f*(3.*(p1-p2)+p3-p0))); }
void main(){ vec2 q=view.xy+vec2(uv.x,1.-uv.y)*view.zw; vec2 p=vec2(q.x-960.,540.-q.y); float r=length(p), an=atan(p.y,p.x); vec4 c=vec4(0.);
  float grainy=(noise(p*.31)-.5)*.9+(noise(p*.9+3.)-.5)*.5+(noise(p*.09+7.)-.5)*1.5;
  // shadow of the pen: sharp where it touches the paper, softer the farther it is away from it
  if(pen>.001){ vec2 z=p-tip-dir*lift*.9-vec2(lift*.5,-lift*.2); float u=dot(z,dir), v=dot(z,vec2(-dir.y,dir.x)); float b=1.6+lift*.20+max(u,0.)*.062;
    float h= u<150. ? mix(2.4,25.,pow(clamp(u/150.,0.,1.),1.3)) : u<172. ? mix(25.,17.,smoothstep(150.,172.,u)) : mix(21.,46.,smoothstep(172.,620.,u));
    float s=(1.-smoothstep(h-b,h+b,abs(v)))*smoothstep(-b,b,u); s*=1.-.62*(1.-smoothstep(0.,4.+b*.9,length(vec2(u-92.,v)))); s*=mix(.74,.40,smoothstep(0.,520.,u));
    vec2 g=(p-tip-dir*(560.+lift)-vec2(-dir.y,dir.x)*-190.); g=vec2(dot(g,dir)/390.,dot(g,vec2(-dir.y,dir.x))/235.); float hnd=.44*(1.-smoothstep(.35,1.45,length(g)));
    float a=(1.-(1.-s)*(1.-hnd))*pen*(1.-lift/520.); c=vec4(vec3(.055,.07,.13)*a,a); }
  if(joltA>.001){ float e=r-jolt; float w=exp(-e*e/2600.)*sin(e*.048); float s=w*joltA*dot(p/max(r,1.),vec2(-.6,.8)); c=mix(c,vec4(s>0.?vec3(1.):vec3(.08,.1,.2),1.)*vec4(vec3(abs(s)),abs(s)),abs(s)); }
  if(dusk>0.){ float x=max(r-R0,0.); float near=exp(-x/70.)*(.5+.5*cos(an-.21)); float a=clamp(dusk*smoothstep(-3.,3.,r-R0)*(1.-.35*near),0.,1.); c=vec4(mix(c.rgb,mix(vec3(.03,.065,.20),vec3(.008,.013,.036),dusk*dusk),a),mix(c.a,1.,a)); c.rgb+=near*step(0.,r-R0)*smoothstep(.35,1.,dusk)*vec3(.34,.31,.26); c.rgb+=(1.-smoothstep(-3.,1.,r-R0))*dusk*.05*(1.-c.a); }
  // the line
  float sd=1e3, side=0., wt=0., half_=1.; vec2 e=p/max(r,1.);
  if(line>.5 && upto>0. && r>R0-110. && r<R0+150.) for(int j=0;j<2;j++){ float s=mod(an-a0,6.2831853)+6.2831853*float(j); float d, h, w, t0;
      if(s<=upto){ float x=curve(s,0), y=curve(min(s+.02,all),0); float sl=(y-x)/.02/x; d=(r-x)/sqrt(1.+sl*sl); h=curve(s,1); w=curve(s,2); t0=d; }
      else { float ea=a0+(s-upto<a0+6.2831853-s?upto:0.); float k=s-upto<6.2831853+0.-s && j==0 ? upto : upto; vec2 q0=vec2(cos(a0),sin(a0))*curve(0.,0), q1=vec2(cos(a0+upto),sin(a0+upto))*curve(upto,0); float d0=length(p-q0), d1=length(p-q1);
        if(d0<d1){ d=d0; h=curve(0.,1); w=curve(0.,2); t0=dot(p-q0,e);} else { d=d1; h=curve(upto,1); w=curve(upto,2); t0=dot(p-q1,e);} }
      float m=abs(d)-h; if(m<sd){ sd=m; side=t0/h; wt=w; half_=h; } }
  if(pool>.1){ float d=length(p-tip); float m=d-pool; if(m<sd){ sd=m; vec2 n=(p-tip)/pool; side=dot(n,e); wt=max(wt,poolWet); half_=pool; e=normalize(p-tip+1e-3); side=d/pool; } }
  if(sd<60.){ float ed=sd+grainy*mix(1.,.35,wt)*dry; float k=1.-smoothstep(-.9,.9,ed); float deep=smoothstep(0.,1.,-sd/half_);
    vec3 ink=mix(vec3(.075,.115,.30),vec3(.030,.045,.135),deep); ink=mix(ink*1.12+grainy*.012,ink*.62,wt);
    vec3 nn=normalize(vec3(e*clamp(side,-1.,1.)*1.15,1.)); vec3 hv=normalize(normalize(vec3(-.52,.66,.62))+vec3(0.,0.,1.)); float most=sqrt(1.-pow(dot(hv.xy,vec2(-e.y,e.x)),2.)); float sp=max(dot(nn,hv),0.)/most*mix(.985,1.,smoothstep(.88,.99,most));
    ink+=wt*(smoothstep(.976,.996,sp)*vec3(.93,.96,1.)*(.35+.75*smoothstep(.3,.7,noise(p*.035)))+pow(max(dot(nn,normalize(vec3(.5,-.6,.75))),0.),26.)*vec3(.10,.17,.42)*.5);
    float sh=.26*wt*exp(-pow(max(sd-2.,0.)/9.,2.))*(.6+.4*dot(e*sign(side),vec2(.6,-.8))); c=mix(c,vec4(vec3(.05,.07,.14)*sh,sh)+c*(1.-sh),1.-k); c=vec4(mix(c.rgb,ink,k),mix(c.a,1.,k)); }
  if(disc.z>.3){ float d=length(p-disc.xy)-disc.z; float ed=d+grainy*disc.w; float k=1.-smoothstep(-1.,1.,ed); vec3 ink=vec3(.0471,.0863,.2157); ink=mix(ink,vec3(.0125,.0150,.0300),dusk*dusk); float sh=.22*shade*exp(-pow(max(length(p-disc.xy-vec2(6.,-9.))-disc.z,0.)/16.,2.))*(1.-k); c=vec4(ink*k+c.rgb*(1.-k)*(1.-sh)+vec3(.05,.07,.14)*sh*(1.-k),k+(1.-k)*(c.a+sh*(1.-c.a))); }
  o=c; }`.replaceAll('R0', R + '.')
// the sheet seen by a camera that is held by hand: rolled, leaning, sharp only where one looks
const VIEW = `uniform sampler2D pic, s1, s2, says; uniform vec2 box; uniform float roll, zoom, over, blurK, px; uniform vec2 lean, off, focus;
void main(){ vec2 p=(uv-.5)*vec2(1920.,1080.); float w=1.+dot(lean,p); float c=cos(roll), s=sin(roll); vec2 q=mat2(c,s,-s,c)*p/w/zoom+off; vec2 u=q*over/vec2(1920.,1080.)+.5;
  float z=dot(lean,p-focus)*blurK; float b=abs(z); vec3 a=texture(pic,u).rgb, m=texture(s1,u).rgb, l=texture(s2,u).rgb; o=vec4(b<1.?mix(a,m,smoothstep(.08,1.,b)):mix(m,l,smoothstep(1.,3.2,b)),1.); vec2 z2=q/box+.5; if(z2.x>0.&&z2.x<1.&&z2.y>0.&&z2.y<1.){ vec4 k=texture(says,z2); o.rgb=o.rgb*(1.-k.a)+k.rgb; } }`
// totality: light from behind the disc rakes over the paper; farther in, a planet's edge; at the end one line
const RIM = `uniform sampler2D sheet; uniform vec2 c; uniform float r0, hgt, flare, thin, bead, tex, mag, lineA, below;
void main(){ vec2 p=vec2(uv.x*1920.-c.x,c.y-(1.-uv.y)*1080.); float y=(1.-uv.y)*1080.; float r=length(p), e=r-r0; if(r0>20000.) e=y-(c.y+r0)+p.x*p.x/(2.*r0); vec2 d=p/max(r,1.);
  float f=noise3(vec3(d*1.7,e/hgt*.10+3.))*.55+noise3(vec3(d*4.6+9.,e/hgt*.16))*.30+noise3(vec3(d*13.+4.,e/hgt*.2))*.15; f=smoothstep(.22,.78,f);
  vec2 su=(uv-vec2(.5,1.-(c.y+0.)/1080.))/mag+.5; float pt=texture(sheet,su).r; pt=mix(1.,clamp(1.+(pt-.93)*5.6,.08,2.),tex);
  float x=max(e,0.)/hgt; float I=1.25*exp(-x*3.6)+.52*exp(-x*(2.3-1.55*f))*(.35+.9*f)+.10*exp(-x*.42); I*=flare*mix(1.,pt,smoothstep(0.,.25,x)*.85);
  float edge=smoothstep(-1.1,1.1,e); vec3 warm=vec3(1.,.965,.90), cold=vec3(.50,.62,.95); vec3 k=mix(warm,cold,smoothstep(.05,1.5,x))*I*edge*below;
  vec2 bp=vec2(cos(.21),sin(.21))*r0; float bd=length(p-bp); k+=bead*(1.6*exp(-bd*bd/700.)*mix(.55,1.,edge)+.9*exp(-bd/95.)*edge+.10*exp(-bd/60.))*vec3(1.,.975,.93);
  k+=lineA*vec3(.95,.96,.98)*(1.-smoothstep(thin*.5-.7,thin*.5+.7,abs(e-thin*.5)));
  k+=flare*.10*exp(-max(-e,0.)/5.)*(1.-edge)*vec3(.5,.6,.9)*below; vec3 ink=vec3(.0125,.0150,.0300); k=ink*(1.-edge)+vec3(.030,.034,.048)*edge*(1.-exp(-x))*below*tex+k; k=mix(k,vec3(.043,.047,.063),(1.-below)*(1.-min(1.,dot(k,vec3(1.))))); o=vec4(1.-exp(-k*1.25),1.); }`

let flat, f1, f2, says, sheet
const size = (c, w, h) => { if (c.width !== w || c.height !== h) { c.width = w; c.height = h } return c }
/** Where the disc and its light are at the moment t (from beat 23 on). */
export function rimAt(t) {
  const u = prog(t, beat(23.2), beat(24.12)), z = Math.exp(Math.log(700) * ease.inOut(u)), r = (R + 5 * prog(t, beat(23), beat(23.4))) * z, y = lerp(cy + r / z, LINE, ease.inOut(prog(t, beat(23.24), beat(24.02))))
  return { r, y, cy: y - r, z, u }
}
/** Totality and the fall onto the rim. `below` = how much light there still is under the line. */
export function rim(g, t, film, { below = 1 } = {}) {
  if (!sheet) { sheet = film.canvas(1920, 1080); const k = sheet.getContext('2d'); paper(k, { light: [.5, .5], rough: 2.1, zoom: 1.25, color: [.93, .93, .93] }) }
  const a = rimAt(t), s = t - beat(23), hot = 1 + .75 * Math.exp(-s * 7) - .35 * Math.exp(-s * 26)
  const hgt = lerp(150, 250, ease.inOut(a.u)) * lerp(1, .55, prog(t, beat(24), beat(25)))
  g.drawImage(gl.run(RIM, { sheet: { image: sheet, still: true, repeat: true }, c: [cx, a.cy], r0: a.r, hgt, flare: hot * lerp(1, .9, a.u), thin: 2.6, lineA: smooth(prog(a.u, .5, .85)), bead: Math.exp(-s * 5.2) * 1.3 * (1 - a.u), tex: 1 - smooth(prog(a.u, .15, .55)), mag: Math.min(a.z, 12), below }, g.canvas.width, g.canvas.height), 0, 0, W, H)
}
/** What is sharp: something between the words and the tip of the pen. */
const eye = t => { const s = run(t), k = .5 * smooth(prog(t, beat(16.6), beat(17))) * (1 - .6 * prog(t, REST, STOP)); return [Math.cos(from + s) * R * k, Math.sin(from + s) * R * k] }
/** The line the word stands on: a little above the diameter, later in the middle. */
const foot = t => lerp(cy - 13, cy, smooth(prog(t, beat(22.2), beat(23))))
const FACES = [['rubikmono', 46], ['fraktur', 104], ['playfair-italic', 88], ['typewriter', 64], ['anton', 74], ['bodoni', 100], ['pixel', 78], ['wide', 70]]
const OTHER = ['mono', 'serif-black', 'instrument-italic', 'round-heavy', 'thin', 'spacemono', 'narrow', 'math-italic', 'sans-medium']
/** The letters of "perfect?": they fall in one by one, each of another typeface, size and mind; at the snap they are one line. */
function perfect(g, t, k, paint) {
  const w = word('perfect?', { size: 68 })
  w.letters.forEach((l, i) => {
    const born = beat(20.3) + i * beat(1 / 21); if (t < born) return
    const s = t - born, land = click(s, 5.5, .5), step = Math.floor(s / beat(1 / 8)), h = n => hash(i * 31 + n * 7 + 5) * 2 - 1
    const [face, big] = step % 3 === 1 && i % 2 ? [OTHER[(i * 3 + step) % OTHER.length], 60 + 34 * hash(i * 9 + step)] : FACES[i], exact = k > 0
    const o = exact ? l : word(l.ch, { font: face, size: big }).letters[0], mid = l.x + l.w / 2 - w.w / 2, c = 1 - k
    const x = cx + mid * (1 + .42 * c) + 9 * h(2) * c, y = foot(t) + (26 * h(1) * c) - (1 - land) * 70 * (1 - k), r = (.36 * h(3) + (1 - land) * .5 * h(4)) * c, sc = (exact ? lerp(big / 68, 1, k) : 1) * (1 + .5 * (1 - land)), xh = exact ? 30 : big * .45
    g.save(); g.translate(x, y - xh / 2); g.rotate(r); g.scale(sc, sc); g.translate(-o.w / 2, xh / 2); paint(g, o.path, l, clamp(s / .05)); g.restore()
  })
}
/** Everything that lies on the sheet, in the units of the picture. */
function lay(g, t, film, over) {
  const pw = g.canvas.width, ph = g.canvas.height, ex = (over - 1) * W / 2, ey = (over - 1) * H / 2, snap = click(t - SNAP), tf = Math.min(t, STOP) + Math.max(0, t - SNAP)   // everything stands still for a moment before it snaps
  g.save(); g.translate(-ex, -ey); g.scale(over, over); paper(g, { zoom: .80 / over, move: [40, -20], light: [.24, 1.13], rough: lerp(.55, .40, clamp(snap)) }); g.restore()
  const s = run(t), tremble = prog(tf, REST, beat(20.5)), a = from + s
  const at = (s, i) => lerp(crooked(s), R, snap)
  const rc = Float32Array.from({ length: N }, (_, i) => at(all * i / (N - 1)))
  const hw = Float32Array.from({ length: N }, (_, i) => { const q = all * i / (N - 1), n = from + q; return lerp(7.2 * (1 + .20 * Math.cos(n) * (n < from + Math.PI ? 1 : -1) + .13 * wander(q * 2.3, 11) + .28 * Math.exp(-q * 9)), 6.6, clamp(snap)) })
  const wet = Float32Array.from({ length: N }, (_, i) => clamp(1.12 - (t - when[i]) / 1.25) * (1 - smooth(prog(t, SNAP + .1, SNAP + .5))))
  const tipR = lerp(crooked(s), R, snap), tip = [Math.cos(a) * tipR + tremble * 1.3 * wander(tf * 11, 1), Math.sin(a) * tipR + tremble * 1.3 * wander(tf * 12, 2)]
  // the disc of `endless` runs together into the point where the pen begins; later one like it comes back and fits
  const grown = smooth(prog(t, beat(16), beat(16.4))); let disc = [0, 0, 0, 0]; const q = ease.inOut(prog(t, beat(16.12), beat(16.66))), a1 = [Math.cos(from) * crooked(0), Math.sin(from) * crooked(0)]
  if (t < beat(16.7)) disc = [a1[0] * q, a1[1] * q, lerp(R + 40 * (1 - Math.exp(-(t - beat(16)) / .04)), 8, q), .5 * grown]
  const come = moon(t); if (t >= IN) disc = [come[0], come[1], R + 6.6, .35]
  const lift = ease.in(prog(t, SNAP + .02, beat(21.72))) * 620 + (1 - ease.out(prog(t, beat(16.2), beat(16.7)))) * 420, away = [lift * .55, -lift * .5]
  // what was drawn stays for a moment as a pale trace beside what was meant
  const gone = prog(t, SNAP, beat(21.8)); if (t >= SNAP && gone < 1) { g.save(); g.globalAlpha = .30 * (1 - gone) ** 1.4; g.strokeStyle = '#6F7FB4'; g.lineWidth = 11; g.lineCap = 'round'; g.beginPath(); for (let i = 0; i < N; i++) { const z = all * i / (N - 1), n = from + z, r = crooked(z); g[i ? 'lineTo' : 'moveTo'](cx + Math.cos(n) * r, cy - Math.sin(n) * r) } g.stroke(); g.restore() }
  const js = t - SNAP
  g.drawImage(gl.run(INK, { view: [-ex, -ey, W * over, H * over], disc, a0: from, all, upto: t > SNAP + .3 ? TAU : s, rc, hw, wet, line: t > DOWN ? 1 : 0, pool: t < DOWN || t > SNAP ? 0 : 7.6 + 3.6 * ease.out(tremble), poolWet: 1, tip: [tip[0] + away[0], tip[1] + away[1]], dir: [.872, -.489], lift, shade: grown, pen: t < beat(22) ? smooth(prog(t, beat(16), beat(16.3))) : 0, jolt: js > 0 ? R + 2600 * js : 0, joltA: js > 0 ? .42 * Math.exp(-js * 8) : 0, dry: lerp(1, .10, clamp(snap)), dusk: t > beat(22) ? .96 * prog(t, beat(22.05), beat(22.97)) ** 1.8 : 0 }, pw, ph), -ex, -ey, W * over, H * over)
  // what the app says about a circle: the hairline to the rim, its middle, its measure; and the line the letters stand on
  const say = prog(t, SNAP + .07, beat(21.62)), leave = 1 - prog(t, beat(22.3), beat(22.7)); if (say > 0 && leave > 0) {
    const l = ease.outExpo(clamp(say * 1.15)), n = -.72, x = cx + Math.cos(n) * R * l, y = cy - Math.sin(n) * R * l
    g.save(); g.globalAlpha = leave; g.strokeStyle = 'rgba(23,26,48,.58)'; g.lineWidth = 1.7; g.beginPath(); g.moveTo(cx, cy); g.lineTo(x, y); g.stroke()
    g.strokeStyle = 'rgba(23,26,48,.26)'; g.lineWidth = 1.3; const far = ease.outExpo(prog(t, SNAP + .02, beat(21.7))) * 470; g.beginPath(); g.moveTo(cx - far, cy + .5); g.lineTo(cx + far, cy + .5); g.stroke()
    g.fillStyle = 'rgba(23,26,48,.9)'; g.beginPath(); g.arc(cx, cy, 4.2 * click(t - SNAP - .05, 4, .5), 0, 7); g.fill()
    const m = word('r 2.5', { font: 'math', size: 33 }), u = word('cm', { font: 'math', size: 33 }), c = clamp(say * 2.2 - .7), mx = cx + Math.cos(n) * R * .5 - 128, my = cy - Math.sin(n) * R * .5 + 34
    g.globalAlpha = leave * c; drawWord(g, m, mx, my, { color: '#171A30', align: 'left' }); drawWord(g, u, mx + m.w + 10, my, { color: '#171A30', align: 'left', a: .62 }); g.restore()
  }
  return disc
}
/** The words, ink on the paper, paper on the ink of the disc. */
function say_(g, t, disc) {
  const snap = click(t - SNAP), ex = W, ey = H
  const inside = disc[2] > 9, write = color => {
    const b = t / beat(1), i = WORDS.findLastIndex(w => b >= w[1])
    if (b < 20.3) { const [text, n] = WORDS[i], w = word(text, { size: 64 }), e = 1 - click(t - beat(n), 1.7, .82), kap = text === 'circle' ? e * TAU / (w.w * 1.08) : 0
      drawWord(g, w, cx, cy + 17, { color, letter: (i, n, l) => { if (kap < 1e-5) return {}; const m = l.x + l.w / 2 - w.w / 2, v = m * kap; return { x: Math.sin(v) / kap - m, y: (1 - Math.cos(v)) / kap - e * w.w * .17, r: v } } }) }
    perfect(g, t, snap, (g, path, l, al) => { g.globalAlpha = al; g.fillStyle = color; g.fill(path) })
  }
  if (!inside) write(C.ink)
  else for (const on of [0, 1]) { g.save(); g.beginPath(); if (!on) g.rect(-ex, -ey, 3 * W, 3 * H); g.moveTo(cx + disc[0] + disc[2], cy - disc[1]); g.arc(cx + disc[0], cy - disc[1], disc[2], 0, 7); g.clip('evenodd'); write(on ? C.paper : C.ink); g.restore() }
}
/** The disc's way: it shoots in from outside the picture, touches the ring on beat 22 and fits on 23; one line, one movement (the speed at 22 is the same from both sides). */
const IN = beat(21.6), D = (2 * R + 6.6 + 6.6) / Math.hypot(1, .16)
const moon = t => { const q = prog(t, beat(22), beat(23)), e = q < 1 ? (1 - (1 - q) ** 2.1) * .55 + smooth(q) * .45 : 1; let x = D * (1 - e)
  if (t < beat(22)) { const s = (beat(22) - t) / beat(1), v = 1.155 * D; x = D + v * s + (W / 2 + R + 50 - D - v * .4) / .16 * s * s }
  return [-x, -x * .16] }

export default {
  blur: t => t >= SNAP && t < SNAP + .12 ? 10 : t > IN - .006 && t < beat(22.06) ? 12 : t > beat(16.1) && t < beat(16.7) ? 5 : t > beat(23.36) && t < beat(23.76) ? 12 : 1,
  draw(g, t, film) {
    if (t >= beat(23)) {
      rim(g, t, film); film.look.bloom = .5; film.look.vignette = .3
      drawWord(g, word('perfect?', { size: 68 }), cx, foot(t), { color: C.paper }); return
    }
    const pw = g.canvas.width, ph = g.canvas.height, tf = Math.min(t, STOP), snap = click(t - SNAP, 6, .5), wild = smooth(prog(t, beat(16.05), beat(17.6))) * (1 - snap)
    if (Math.abs(wild) > .004 || t < SNAP && t > beat(16.05)) {
      flat ||= film.canvas(8, 8); f1 ||= film.canvas(pw >> 1, ph >> 1); f2 ||= film.canvas(pw >> 2, ph >> 2)
      const fw = Math.round(pw * 1.16), fh = Math.round(ph * 1.16); size(flat, fw, fh); size(f1, pw >> 1, ph >> 1); size(f2, pw >> 2, ph >> 2)
      const over = 1 + .36 * Math.min(1, Math.abs(wild) * 10), k = flat.getContext('2d'); k.setTransform(fw / W / over, 0, 0, fw / W / over, fw / 2 * (1 - 1 / over), fh / 2 * (1 - 1 / over)); const disc = lay(k, t, film, over)
      const bw = 900, bh = 440, bs = 1.6 * pw / 1920; says ||= film.canvas(8, 8); size(says, Math.round(bw * bs), Math.round(bh * bs)); const ws = says.getContext('2d'); ws.setTransform(1, 0, 0, 1, 0, 0); ws.clearRect(0, 0, says.width, says.height); ws.setTransform(bs, 0, 0, bs, (bw / 2 - cx) * bs, (bh / 2 - cy) * bs); say_(ws, t, disc)
      const q1 = f1.getContext('2d'), q2 = f2.getContext('2d'); q1.filter = `blur(${1.7 * pw / 1920}px)`; q1.drawImage(flat, 0, 0, pw >> 1, ph >> 1); q2.filter = `blur(${2.6 * pw / 1920}px)`; q2.drawImage(flat, 0, 0, pw >> 2, ph >> 2)
      const creep = .035 * prog(tf, beat(16.5), beat(21)) + .03 * ease.inOut(prog(tf, REST, STOP)), kick = t > SNAP ? .045 * Math.exp(-(t - SNAP) * 13) * Math.cos((t - SNAP) * 34) : 0
      g.drawImage(gl.run(VIEW, { pic: flat, s1: f1, s2: f2, says, box: [bw, bh], over: 1 / over, zoom: 1 + (creep + .02) * wild + kick, roll: (-.058 + .010 * wander(tf * .9, 21)) * wild, lean: [(-.000085 + .00002 * wander(tf * .7, 22)) * wild, (.00021 + .00003 * wander(tf * .8, 23)) * wild], off: [(-14 + 9 * wander(tf * 1.1, 24)) * wild, (4 + 8 * wander(tf * 1.3, 25)) * wild], focus: eye(tf), blurK: 17 * Math.abs(wild) }, pw, ph), 0, 0, W, H)
    } else say_(g, t, lay(g, t, film, 1))
    // the sun goes: daylight sinks, last of all where the disc is
    const q = prog(t, beat(22.1), beat(23))
    const own = smooth(prog(t, beat(16), beat(16.4)))
    film.look.vignette = lerp(.16, .22, own) + .1 * q; film.look.warm = .25 * own * (1 - q); film.look.bloom = lerp(.2, .3, own) + .6 * q
  },
}
