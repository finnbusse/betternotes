// DIM it. (beats 87-90)   A page in the morning sun. The day draws together round the full stop, warm like an evening, until only the dot is left of it: the moon. Then
// the letters go out, the thin strokes first.
import { W, H, beat, prog, ease, lerp, clamp, smooth, hash } from '../lib/base.js'
import * as gl from '../lib/gl.js'
import { drawIt, IT } from '../lib/device.js'
import { appClip } from '../lib/appclip.js'
import { word, drawWord } from '../lib/type.js'
let light, dark, A, B
const MIX = `uniform sampler2D day, night; uniform float r, wide, low, moon, gone;
void main(){ vec2 p=vec2(uv.x*1920.,(1.-uv.y)*1080.), q=p-vec2(960.,540.); float d=length(q); float a=atan(q.y,q.x);
  // the edge of the day breathes a little, it is light and not a hole
  float n=noise(vec2(a*1.3+4.,t*1.1))*.6+noise(vec2(cos(a)*2.+7.,sin(a)*2.+t*.7))*.4; float R=r*(1.+.045*(n-.5)*2.); float e=smoothstep(R+wide,R-wide*.6,d);
  vec3 L=texture(day,uv).rgb, N=texture(night,uv).rgb; L=pow(L,vec3(2.2)); N=pow(N,vec3(2.2));
  // sun through the window on the glass: panes and leaves, wandering as the day goes
  vec2 s=p-vec2(1130.-260.*low,470.+90.*low); s=mat2(.93,-.37,.37,.93)*s; s.x+=s.y*.42; vec2 w=abs(s)-vec2(700.,470.); float pane=smoothstep(46.,-46.,max(w.x,w.y)); float bar=smoothstep(12.,60.,abs(mod(s.x+350.,700.)-350.))*smoothstep(10.,52.,abs(s.y+40.));
  float leaf=smoothstep(.34,.62,noise(s*.0062+vec2(t*.10,2.))*.6+noise(s*.017+vec2(3.,t*.16))*.4); float sun=pane*bar*mix(1.,leaf,.55);
  vec3 dayC=mix(vec3(.80,.845,.93),vec3(1.10,1.055,.98),sun); dayC=mix(dayC,mix(vec3(.62,.50,.50),vec3(1.12,.74,.44),clamp(sun*.7+.3,0.,1.)),low); L*=dayC;
  // the night: what is still lit by the day near its edge
  float spill=exp(-max(d-R,0.)/(60.+R*.55))*(1.-gone); vec3 warm=mix(vec3(.55,.60,.80),vec3(1.25,.62,.30),low); N=N*(1.+1.4*spill*warm)+warm*spill*.055;
  vec3 c=mix(N,L,e); float rim=e*(1.-e)*4.; c+=rim*mix(vec3(.10,.12,.16),vec3(.75,.30,.10),low)*.55*(1.-gone);
  // the moon: the last of the light
  float m=smoothstep(18.2,16.4,d); c+=moon*(exp(-d/42.)*.05+exp(-d/170.)*.028)*vec3(.80,.90,1.15)*(1.-m); c=mix(c,vec3(1.0,.985,.94),m*moon);
  o=vec4(pow(clamp(c,0.,1.),vec3(1./2.2)),1.); }`
export default {
  async load(film) { light = await appClip('night_light', c => c || film.canvas(1280, 800)); dark = await appClip('night_dark', c => c || film.canvas(1280, 800)) },
  async prepare() { await light.need(0); await dark.need(0) },
  draw(g, t, film) {
    const b = t / beat(1), w = g.canvas.width, h = g.canvas.height, k = w / W; film.look = { ...film.look, vignette: lerp(.12, .3, prog(b, 87.5, 88.5)), bloom: .15, fringe: .4, grain: .035 }
    if (!A || A.width !== w) { A = film.canvas(w, h); B = film.canvas(w, h) }
    const z = 1.03 + .02 * prog(b, 87, 90), wd = word('Dim', { font: 'bodoni', size: 250 })
    const paint = (c, app, color, letter, itA) => { const q = c.getContext('2d'); q.setTransform(k, 0, 0, k, 0, 0); q.imageSmoothingQuality = 'high'; const iw = W * z, ih = iw / app.aspect; q.fillStyle = '#111'; q.fillRect(0, 0, W, H); q.drawImage(app.at(0, []).image, IT.x - iw * .5, 494 - ih * .4485, iw, ih); drawWord(q, wd, IT.right, IT.base, { color, align: 'right', letter }); drawIt(q, { color, a: itA }) }
    // the letters go out one after the other, a flicker each
    const off = i => { const a = (b - [89.0, 89.25, 89.5][i]) / .22; return a <= 0 ? 1 : a >= 1 ? 0 : (1 - a) * (hash(i * 9 + Math.floor(a * 7)) < .4 ? .5 : 1) }
    paint(A, light, '#171412', null, 1); paint(B, dark, '#F1EFE8', i => ({ a: lerp(.0, 1, off(i)) }), lerp(1, .55, prog(b, 89.5, 90)))
    const s = prog(b, 87.4, 88.5), r = lerp(1330, 0, ease.inOut(s) * .5 + .5 * s * s), wide = lerp(230, 10, s ** .7), low = smooth(prog(b, 87.3, 88.3))
    g.drawImage(gl.run(MIX, { day: { image: A, slot: 'day' }, night: { image: B, slot: 'night' }, t, r: s >= 1 ? -99 : r, wide, low, moon: smooth(prog(b, 88.3, 88.5)) * (1 + .5 * Math.exp(-6 * Math.max(0, b - 88.5))), gone: prog(b, 88.35, 88.6) }, w, h), 0, 0, W, H)
    if (b > 89.4) { g.fillStyle = `rgba(4,5,8,${.55 * smooth(prog(b, 89.4, 90))})`; g.globalCompositeOperation = 'source-over'; const q = g.createRadialGradient(960, 540, 30, 960, 540, 700); q.addColorStop(0, 'rgba(4,5,8,0)'); q.addColorStop(1, `rgba(4,5,8,${.8 * smooth(prog(b, 89.4, 90))})`); g.fillStyle = q; g.fillRect(0, 0, W, H) }
  },
}
