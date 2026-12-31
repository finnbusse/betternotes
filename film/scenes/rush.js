// Beats 96-100. Everything once more, faster and faster. One round holds it together: it stands at 960, 540 through every cut and grows, from the full stop of "it."
// until it is all there is. Paper first, night last. FIRST picture: "it." in ink. LAST picture: the black of a pupil fills everything; hard cut on 100.
import { W, H, beat, prog, ease, lerp, clamp, smooth, hash, wander } from '../lib/base.js'
import * as gl from '../lib/gl.js'
import { paper } from '../lib/look.js'
import { word } from '../lib/type.js'
import { drawHand } from '../lib/hand.js'
import { drawIt, IT } from '../lib/device.js'
import { drawPage, pen, arcPts, fnPts, bicycle } from '../lib/pages.js'
import { drop } from '../lib/drop.js'
import { appClip } from '../lib/appclip.js'
const X = 960, Y = 540, INK = '#171412'
/** The radius of the round: grows evenly for the eye, at the very end it takes everything. */
const R = b => 17 * Math.exp(.862 * (b - 96)) * (1 + .55 * Math.max(0, (b - 99.875) / .125) ** 2)
let c1, app
// ---------------------------------------------------------------- the lens: sharp on the round, softer away from it; light from the upper left; thin grain of paper
const LENS = `uniform sampler2D pic; uniform float r0, open, tilt, shade, sunny; uniform vec4 lit;
void main(){ vec2 p=vec2(uv.x*1920.,(1.-uv.y)*1080.)-vec2(960.,540.); float away=max(0.,abs(p.y*cos(tilt)-p.x*sin(tilt))-r0*1.05); float R=open*min(away/420.,1.3)*res.x/1920.; vec3 s=vec3(0.); int n=R<.7?1:20; float a0=hash(gl_FragCoord.xy)*6.28;
  for(int i=0;i<n;i++){ float r=sqrt((float(i)+.5)/float(n))*R, a=float(i)*2.39996+a0; s+=textureLod(pic,uv+vec2(cos(a),sin(a))*r/res,max(0.,log2(R*.42+1e-3))).rgb; } s/=float(n);
  float l=1.05-.20*length((p-vec2(-700.,-520.))/vec2(1920.,1300.)); float la=lit.z; vec2 q=mat2(cos(la),-sin(la),sin(la),cos(la))*(p-lit.xy)/lit.w; q.x+=q.y*.4; float pane=1.-smoothstep(-60.,60.,max(abs(q.x)-820.,abs(q.y)-470.)); float bar=smoothstep(14.,80.,abs(mod(q.x+410.,820.)-410.))*smoothstep(12.,66.,abs(q.y+30.)); float sun=pane*bar*mix(1.,smoothstep(.3,.65,noise(q*.005+vec2(t*.2,2.))),.5);
  s*=mix(1.,l,shade)*mix(vec3(1.),mix(vec3(.84,.875,.95),vec3(1.09,1.06,1.0),sun),sunny); o=vec4(s,1.); }`
/** Draws `what(q)` with the round's middle as the origin and its radius `r` turned into the radius of now; then puts it under the lens. */
function macro(g, film, rad, r, what, { ground = '#F6F4EE', rot = 0, open = 26, tilt = 0, shade = 1, sunny = 0, lit = [-120, -40, .401, 1], grain = true } = {}) {
  const w = g.canvas.width, h = g.canvas.height, k = w / W; if (!c1 || c1.width !== w) c1 = film.canvas(w, h); const q = c1.getContext('2d'); q.setTransform(1, 0, 0, 1, 0, 0); q.globalAlpha = 1; q.globalCompositeOperation = 'source-over'; q.fillStyle = ground; q.fillRect(0, 0, w, h)
  q.setTransform(k, 0, 0, k, X * k, Y * k); q.rotate(rot); q.scale(rad / r, rad / r); q.imageSmoothingQuality = 'high'; what(q, rad / r)
  g.drawImage(gl.run(LENS, { pic: { image: c1, slot: 'rush', mip: true }, r0: rad, open, tilt, shade, sunny, lit }, w, h), 0, 0, W, H)
}
const wide = (q, x, y) => q.translate(-x, -y)
const page = (name, x, y) => (q, k) => { q.translate(-x, -y); q.fillStyle = '#E4E1D8'; drawPage(q, name) }
const full = (g, src, u) => { const k = g.getTransform().a; g.drawImage(gl.run(src, { px: 1 / k, ...u }, Math.round(W * k), Math.round(H * k)), 0, 0, W, H) }
const P = `vec2 p=vec2(uv.x*1920.,(1.-uv.y)*1080.)-vec2(960.,540.); float d=length(p), a=atan(p.y,p.x);`
// a cup of coffee from straight above, on a written page
const CUP = `uniform float px, r; float disc(float d, float R, float s){ return smoothstep(R+s,R-s,d); }
void main(){ ${P} vec2 L=vec2(-.62,-.78); float s=max(px,r*.004); vec3 c=vec3(.80,.775,.735)*(1.05-.16*length((p-vec2(-700.,-500.))/1500.)); c*=1.+.05*(fbm(p*.012)-.5)+.04*(noise(vec2(p.x*.5,p.y*.04))-.5);
  float sh=smoothstep(r*2.5,r*1.5,length(p-vec2(r*.40,r*.52))); c*=mix(vec3(1.),vec3(.50,.54,.64),sh*.75);
  float hx=length(max(abs(mat2(.86,.5,-.5,.86)*p-vec2(r*1.42,0.))-vec2(r*.24,r*.012),0.))-r*.085; 
  float S=r*1.78; if(d<S+2.*s){ float k=d/S; vec3 n=normalize(vec3(p/S*(.25+.9*smoothstep(.72,1.,k)-.7*smoothstep(.60,.68,k)*smoothstep(.80,.7,k)),1.)); float l=dot(n,normalize(vec3(L,1.1))); vec3 pl=vec3(.93,.925,.905)*(.55+.62*l); float cs=smoothstep(r*1.75,r*.95,length(p-vec2(r*.26,r*.34))); pl*=mix(vec3(1.),vec3(.52,.56,.66),cs*.8); pl+=.5*pow(max(0.,dot(n,normalize(vec3(L*1.0,1.3)))),60.)*smoothstep(.8,.95,k); c=mix(c,pl,disc(d,S,s)); }
  float hn=smoothstep(s*2.,-s*2.,hx); c=mix(c,vec3(.95,.945,.93)*(.82+.25*smoothstep(r*.2,-r*.2,(mat2(.86,.5,-.5,.86)*p).y)),hn);
  float rim=disc(d,r*1.11,s)-disc(d,r*1.0,s); float l2=dot(p/max(d,1.),L); c=mix(c,vec3(.97,.965,.95)*(.88+.16*l2),disc(d,r*1.11,s)); 
  if(d<r*1.0+s){ vec3 wall=vec3(.90,.89,.865)*(.72-.30*l2); vec2 q=p-vec2(r*.045,r*.06); float cd=length(q); float R=r*.90; vec3 cof=mix(vec3(.105,.045,.018),vec3(.33,.17,.075),smoothstep(R*.80,R*.985,cd)); float swirl=fbm(q/r*2.2+vec2(1.6*sin(cd/r*3.-t*1.2),1.4*cos(cd/r*2.6-t)));
      cof=mix(cof,vec3(.52,.32,.16),smoothstep(.50,.84,swirl)*.50*smoothstep(R,R*.6,cd)); float bub=0.; for(int i=0;i<16;i++){ float f=float(i), ba=2.1+f*.17+.5*sin(f*7.3), br=R*(.90+.05*sin(f*3.7)), bs=r*(.012+.014*fract(f*.618)); vec2 bp=q-br*vec2(cos(ba),sin(ba)); float e=length(bp); bub+=smoothstep(bs*.45,0.,abs(e-bs*.8))*.6+smoothstep(bs*.4,0.,length(bp+bs*.35))*.9; } cof+=vec3(.62,.46,.30)*min(bub,1.)*.8; vec2 w=mat2(.80,.60,-.60,.80)*(q-vec2(-r*.40,-r*.36))/r; w+=vec2(.55*w.y*w.y+.010*sin(w.y*22.+t*3.),.16*w.x*w.x); w.x*=1.+.55*w.y; float ws=.012+.02*smoothstep(-.2,.3,w.y); float win=smoothstep(ws,-ws,max(abs(w.x)-.165,abs(w.y)-.30))*smoothstep(.004,.004+ws,abs(w.x))*smoothstep(.004,.004+ws,abs(abs(w.y)-.10)); cof+=vec3(.80,.89,1.)*win*(.62-.7*w.y)*.95; cof+=vec3(.30,.33,.40)*.5*smoothstep(R*.93,R*.985,cd)*smoothstep(R*1.01,R*.985,cd)*(.4+.6*l2); vec3 in_=mix(wall,cof,disc(cd,R,s*1.5)); in_*=mix(1.,.55,smoothstep(R*.8,R*1.02,length(p-vec2(-r*.13,-r*.17)))*.0+.0); c=mix(c,in_,disc(d,r*1.0,s)); }
  o=vec4(pow(max(c,0.),vec3(1.)),1.); }`
// the glass eye on the back of the tablet
const GLASS = `uniform float px, r; float disc(float d, float R, float s){ return smoothstep(R+s,R-s,d); }
void main(){ ${P} float s=max(px,r*.004), an=a; vec2 L=normalize(vec2(-.6,-.8)); vec3 c=vec3(.115,.118,.125)*(1.15-.35*length((p-vec2(-700.,-500.))/1500.)); c*=1.+.05*(noise(vec2(length(p-vec2(-3000.,900.))*.9,2.))-.5);
  float ring=disc(d,r*1.20,s)-disc(d,r*1.02,s); float br=.5+.5*cos(an*2.-1.3); vec3 metal=mix(vec3(.10),vec3(.86,.87,.90),pow(br,3.))*(.8+.35*sin(d/r*90.)*.2); c=mix(c,vec3(.01),smoothstep(r*1.5,r*1.2,d)*.5); c=mix(c,metal,ring);
  if(d<r*1.02+s){ vec3 g=vec3(.010,.011,.014); for(int i=0;i<5;i++){ float f=float(i); float R=r*(.93-f*.155); float e=abs(d-R); g+=vec3(.10,.105,.12)*smoothstep(r*.012,0.,e)*(.4+.6*pow(.5+.5*cos(an-2.2+f*.5),2.)); g*=mix(1.,.72,disc(d,R,s)); }
    vec2 q=p/r; float f1=smoothstep(.30,.0,length((q-vec2(-.34,-.40))*vec2(1.,1.3))); float f2=smoothstep(.20,.0,length(q-vec2(.36,.42))); float f3=smoothstep(.16,.05,length(q-vec2(.16,.20))); g+=vec3(.26,.46,.95)*f1*.85+vec3(.10,.55,.42)*f2*.55+vec3(.75,.30,.45)*f3*.22; float arc=smoothstep(.03,.0,abs(length(q-vec2(.05,.07))-.70))*smoothstep(.1,.9,dot(normalize(q),L)); g+=vec3(.8,.88,1.)*arc*.8; g*=mix(1.,.25,disc(d,r*.20,r*.03)); c=mix(c,g,disc(d,r*1.02,s)); }
  o=vec4(c,1.); }`
const MOON = `uniform float px, r;
float high(vec2 u){ float h=0.; vec2 g=u; float A=1.; for(int k=0;k<4;k++){ vec2 c=floor(g), f=fract(g); for(int i=-1;i<2;i++) for(int j=-1;j<2;j++){ vec2 o=vec2(float(i),float(j)), id=c+o; float a=hash(id+float(k)*17.3); if(a<.45) continue; vec2 m=o+.2+.6*vec2(hash(id+3.1),hash(id+8.7)); float R=.12+.30*hash(id+5.5)*hash(id+1.9), e=length(f-m)/R*(1.+.16*(noise(g*3.1+id)-.5)); float old=.35+.65*hash(id+6.6); h+=A*R*old*(-.95*(1.-smoothstep(.35,1.02,e))+.62*exp(-pow((e-1.06)/.24,2.))+.16*exp(-pow(e/.22,2.))*step(.6,a)); } g=g*2.07+vec2(5.3,1.7); A*=.40; } return h; }
void main(){ ${P} vec2 q=p/r; vec3 c=vec3(.010,.012,.020); float st=hash(floor(p/3.)); c+=step(.9985,st)*vec3(.5,.55,.65)*step(1.05,d/r); c+=vec3(.20,.25,.36)*exp(-max(d/r-1.,0.)*3.2)*.30;
  if(d<r+2.){ float z=sqrt(max(0.,1.-dot(q,q))); vec3 n=vec3(q,z); vec2 u=n.xy/(1.+n.z*.6)*2.4+3.; float m=fbm(u*1.05+4.)+.10*(fbm(u*4.)-.5), f=fbm(u*5.+9.), g=fbm(u*16.); float mare=smoothstep(.44,.60,m), rough=mix(1.,.30,mare); float E=.012; vec2 v=u*2.1; float h0=high(v); vec2 gr=vec2(high(v+vec2(E,0.))-h0,high(v+vec2(0.,E))-h0)/E;
    vec3 col=mix(vec3(.80,.78,.735),vec3(.40,.405,.42),mare*.85)*(.80+.40*f)*(.90+.24*g); for(int i=0;i<3;i++){ vec2 hh=i==0?vec2(-.18,.66):i==1?vec2(-.52,-.12):vec2(.34,-.52); vec2 w=q-hh; float e=length(w); float ry=smoothstep(.30,.80,noise(w/max(e,.001)*(i==0?4.:3.)+20.+float(i)*7.)*.7+.3*noise(w*14.)); col+=vec3(.24)*exp(-e*(i==0?3.4:7.))*ry*smoothstep(.02,.07,e)*(i==0?1.:.7); col+=.10*exp(-pow(e/.06,2.)); }
    vec3 nn=normalize(n+vec3(-gr,0.)*.46*rough*z); float l=max(0.,dot(nn,normalize(vec3(-.62,-.34,.62)))), l0=max(0.,dot(n,normalize(vec3(-.62,-.34,.62)))); c=mix(c,col*(.035+1.12*pow(l,.8)*smoothstep(0.,.12,l0)),smoothstep(r+px,r-px,d)); } o=vec4(c,1.); }`
const ECLIPSE = `uniform float px, r; void main(){ ${P} float e=d/r; vec2 w=p/max(d,1.); float ray=fbm(w*3.2+vec2(3.+t*.2,7.))*.6+noise(w*17.+vec2(40.,t*.3))*.28+noise(w*46.+90.)*.12; float co=exp(-(e-1.)*2.6)*(.35+1.25*ray); float in_=exp(-(e-1.)*26.); vec3 c=vec3(.006,.008,.014)+vec3(.92,.95,1.)*co*.62+vec3(1.,.55,.36)*in_*.55; float bead=exp(-pow(length(p-r*vec2(-.707,-.707))/(r*.085),1.3)); c+=vec3(1.,.98,.93)*bead*2.2; c*=smoothstep(1.-px/r,1.+px/r,e); c+=vec3(1.,.98,.93)*bead*.4*step(e,1.); o=vec4(clamp(c,0.,1.),1.); }`
// ---------------------------------------------------------------- the pictures
const eye = (q) => { const B = ['#1B3FB5', '#2A56D8', '#4E7BEA', '#86A9F7', '#12296F', '#E8C46A']; q.fillStyle = '#05070C'; q.fillRect(-3, -3, 6, 6); q.save(); q.scale(.01, .01); for (let i = 0; i < 230; i++) { const a = i * .02732 + .03 * hash(i), r0 = 101 + 10 * hash(i + 9), r1 = 150 + 74 * hash(i * 3 + 1), c = B[Math.floor(hash(i + 70) * (hash(i + 90) < .1 ? 6 : 5))]; pen(q, fnPts(u => { const r = lerp(r0, r1, u), w = a + .05 * Math.sin(u * 4 + i) * u; return [r * Math.cos(w), r * Math.sin(w)] }, 0, 1, 28), 1.1 + 1.6 * hash(i + 40), c, .6) } pen(q, arcPts(0, 0, 226), 9, '#0A1230', 1.4); q.fillStyle = '#020204'; q.beginPath(); q.arc(0, 0, 100, 0, 7); q.fill(); q.restore() }
const planet = q => { const W_ = '#E9ECF7', G = '#E7C46A', ring = (a, b) => arcPts(0, 0, 146, a, b, 36, -.30); for (let i = 0; i < 90; i++) { const x = 900 * (hash(i + 500) - .5), y = 520 * (hash(i + 900) - .5); if (Math.hypot(x, y) < 96) continue; q.fillStyle = `rgba(233,236,247,${.25 + .7 * hash(i)})`; q.beginPath(); q.arc(x, y, .5 + 1.5 * hash(i + 300) ** 3, 0, 7); q.fill() }
  for (const [x, y] of [[-236, -92], [-206, -128], [-168, -118], [-122, -136], [236, 96], [268, 60]]) { pen(q, [[x - 6, y], [x + 6, y]], 1, W_, .2); pen(q, [[x, y - 6], [x, y + 6]], 1, W_, .2) }
  pen(q, ring(3.05, 6.4), 1.9, G, .7); q.fillStyle = '#11172B'; q.beginPath(); q.arc(0, 0, 74, 0, 7); q.fill(); for (let i = 0; i < 3; i++) pen(q, fnPts(u => { const y = -34 + i * 17 + 5 * i, w = Math.sqrt(72 ** 2 - y * y); return [lerp(-w, w * (.55 - .2 * i), u), y + 5 * Math.sin(u * 3.1) - 12 * u] }, 0, 1, 30), 1, W_, .6)
  for (let i = 0; i < 24; i++) { const c = 8 + i * 5.2, pt = []; for (let x = -76; x < 76; x += 2) { const y = c - x; if (x * x + y * y < 5250 && (x + 30) ** 2 + (y + 24) ** 2 > 6900) pt.push([x, y]) } if (pt.length > 2) pen(q, [pt[0], pt[pt.length - 1]], 1.1, W_, .5) }
  pen(q, arcPts(0, 0, 74), 2.1, W_, .8); pen(q, ring(0, 3.14), 2.2, G, .7) }
const O = (text, i, font, color, ground, rx, dy) => ({ ground, open: 30, draw(q) { const w = word(text, { font, size: 100 }), l = w.letters[i]; q.fillStyle = color; q.translate(-l.x - l.w / 2, dy); for (const m of w.letters) { q.save(); q.translate(m.x, 0); q.fill(m.path); q.restore() } }, r: rx })
const SHOTS = [
  // 96: the full stop of "it.", the ink still wet
  [96, (g, r, u, t, film) => macro(g, film, r, 17, q => { q.save(); q.translate(-X, -Y); drawIt(q, { color: INK, dot: '#0D1330' }); q.restore(); const s = q.createRadialGradient(-6, -7, 0, -6, -7, 7); s.addColorStop(0, 'rgba(225,235,255,.95)'); s.addColorStop(1, 'rgba(120,150,235,0)'); q.fillStyle = s; q.beginPath(); q.arc(-6, -7, 7, 0, 7); q.fill(); q.strokeStyle = 'rgba(120,150,240,.5)'; q.lineWidth = .9; q.beginPath(); q.arc(0, 0, 14.6, .3, 1.5); q.stroke() }, { sunny: 1, open: 34, tilt: -1.2 })],
  // 96.5: the highest point of a curve
  [96.5, (g, r, u, t, film) => macro(g, film, r, 7, (q, k) => { q.translate(-209, -320); q.fillStyle = '#fff'; drawPage(q, 'sine'); q.fillStyle = '#B3372E'; q.beginPath(); q.arc(209, 320, 7, 0, 7); q.fill(); q.fillStyle = INK; q.save(); q.translate(222, 304); q.scale(.13, .13); for (const l of word('maximum', { font: 'math-italic', size: 100 }).letters) { q.save(); q.translate(l.x, 0); q.fill(l.path); q.restore() } q.restore() }, { rot: -.05 + .03 * u, lit: [300, 120, .62, 1.25], sunny: .8, tilt: -.05 })],
  // 97: the front wheel
  [97, (g, r, u, t, film) => macro(g, film, r, 78, q => { q.save(); q.translate(-118, -20); bicycle(q, 0, 0, 1, 3.4); pen(q, fnPts(u => [-1700 + u * 3400, 102 + 7 * Math.sin(u * 60)], 0, 1, 200), 3.6, INK, 1.2); for (let i = 0; i < 70; i++) { const x = -1500 + i * 43 + 20 * hash(i); pen(q, [[x, 100], [x + 6, 78 - 16 * hash(i + 5)], [x + 12, 100]], 2.6, '#5E7F1E', .5) } q.restore() }, { ground: '#FBF5E6', rot: -.04 * (1 - u), lit: [-260, -120, .22, 1.15], sunny: .8 })],
  // 97.5: his own o
  [97.5, (g, r, u, t, film) => macro(g, film, r, 2.95, q => { q.strokeStyle = 'rgba(70,100,170,.35)'; q.lineWidth = .16; for (let i = -4; i < 6; i++) { q.beginPath(); q.moveTo(-60, 2.95 + i * 11); q.lineTo(60, 2.95 + i * 11); q.stroke() } drawHand(q, 'Notes', { x: -17.25, y: 2.95, scale: 1, color: '#13204F', width: 1.35 }) }, { ground: '#FCFBF7', rot: .02 - .05 * u, lit: [180, -160, -.35, 1.1], sunny: .7 })],
  [98, (g, r, u, t, film) => { const s = O('BetterNotes', 7, 'serif-bold', INK, '#F2EEE4', 13.6, 23.3); macro(g, film, r, s.r, s.draw, { ground: s.ground, open: 40 }) }],
  // 98.25: the colour of the pen in the bar of the app
  [98.25, (g, r, u, t, film) => { const [px, py, pr] = app.dot; macro(g, film, r, pr, q => { const im = app.at(0, []).image; q.scale(2560 / im.width, 2560 / im.width); q.drawImage(im, -px * im.width / 2560, -py * im.width / 2560) }, { ground: '#EFEDE6', open: 50 }) }],
  [98.5, (g, r, u, t, film) => macro(g, film, r, 128, (q, k) => { wide(q, 270, 450); drawPage(q, 'art', { ground: false }) }, { ground: '#FDFCF9', rot: .03, lit: [-340, 60, .75, 1.35], sunny: .9 })],
  [98.75, (g, r, u, t) => full(g, CUP, { r: r / 1.0, t })],
  // 99: eighths
  [99, (g, r, u, t, film) => macro(g, film, r, 25, (q, k) => { wide(q, 92, 262); drawPage(q, 'biology', { ground: false }) }, { ground: '#FBF1D8', rot: .1 })],
  [99.125, (g, r, u, t, film) => macro(g, film, r, 190, q => { const c = '#F3F1EA'; q.strokeStyle = 'rgba(255,255,255,.13)'; q.lineWidth = 1; for (let i = -40; i < 40; i++) { q.beginPath(); q.moveTo(i * 24, -900); q.lineTo(i * 24, 900); q.moveTo(-1200, i * 24); q.lineTo(1200, i * 24); q.stroke() } pen(q, arcPts(0, 0, 190), 4.4, c, .5); const A = [-190, 0], B = [190, 0], C_ = [190 * Math.cos(-1.05), 190 * Math.sin(-1.05)]; pen(q, [A, B, C_, A], 3.6, c, .5); pen(q, arcPts(C_[0], C_[1], 42, 1.046, 2.616), 3, '#F6D94C', .2); q.fillStyle = '#F6D94C'; q.beginPath(); q.arc(C_[0] - 6, C_[1] + 24, 4, 0, 7); q.fill() }, { ground: '#2347A8', rot: -.06 })],
  [99.25, (g, r, u, t) => { g.fillStyle = '#040508'; g.fillRect(0, 0, W, H); drop(g, t, { x: X, y: Y, r, a: 1, light: 1 }) }],
  [99.375, (g, r, u, t, film) => macro(g, film, r, 74, planet, { ground: '#11172B', shade: .5, open: 34 })],
  [99.5, (g, r, u, t) => full(g, GLASS, { r, t })],
  [99.625, (g, r, u, t) => full(g, MOON, { r, t })],
  [99.75, (g, r, u, t) => full(g, ECLIPSE, { r, t })],
  [99.875, (g, r, u, t, film) => macro(g, film, r, 1, eye, { ground: '#05070C', open: 10, shade: .3 })],
]
export default {
  async load(film) { app = await appClip('write', c => c || film.canvas(1280, 800)); app.dot = [87, 1060, 21] },
  async prepare(t) { await app.need(0) },
  draw(g, t, film) {
    const b = t / beat(1); let i = 0; while (i + 1 < SHOTS.length && b >= SHOTS[i + 1][0] - 1e-6) i++
    const [from, draw] = SHOTS[i], to = SHOTS[i + 1]?.[0] ?? 100; film.look = { ...film.look, vignette: .16, bloom: .12, fringe: .6, grain: .045 }
    draw(g, R(b), prog(b, from, to), t, film)
    const hit = .045 * Math.exp(-15 * (b - from)) * (from > 96 ? 1 : 0)        // every cut is a blow: the picture lands a little nearer and falls back
    if (hit > .002) { g.save(); g.translate(X, Y); g.scale(1 + hit, 1 + hit); g.translate(-X, -Y); g.imageSmoothingQuality = 'high'; g.drawImage(g.canvas, 0, 0, W, H); g.restore() }
  },
}
