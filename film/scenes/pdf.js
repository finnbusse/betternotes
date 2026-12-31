// MARK it. (beats 84-87)   A typewritten word on the table; a text marker goes over it, and over the line in the PDF in the same breath. Then a note in the margin.
import { W, H, beat, prog, ease, lerp, clamp, smooth } from '../lib/base.js'
import * as gl from '../lib/gl.js'
import { device, drawIt, mixPose, IT } from '../lib/device.js'
import { appClip } from '../lib/appclip.js'
import { word } from '../lib/type.js'
import { standIn } from '../lib/standin.js'
let app
// a broad felt tip: wet ink, streaks along the way, darker at its edges and where it rests; multiplied with what lies below
const FELT = `uniform vec4 at; uniform float to, slant, seed, press; uniform vec3 ink;
void main(){ vec2 p=vec2(uv.x*1920.,(1.-uv.y)*1080.); float y=(p.y-at.y)/at.w; float bow=6.*sin((p.x-at.x)/at.z*3.1)+3.*noise(vec2(p.x*.006,seed)); float v=(p.y-at.y-bow+5.*(noise(vec2(p.x*.011,seed+3.))-.5))/at.w;   // -.5 .. .5 across
  float x0=at.x+slant*v*at.w+5.*(noise(vec2(v*9.,seed))-.5), x1=to+slant*v*at.w+4.*(noise(vec2(v*11.,seed+7.))-.5); float e=1.2;
  float in_=smoothstep(-e,e,p.x-x0)*smoothstep(-e,e,x1-p.x)*smoothstep(-e/at.w,e/at.w,.5-abs(v)); if(in_<=0.){ o=vec4(1.); return; }
  float streak=noise(vec2(p.x*.0035,v*46.+seed))*.6+noise(vec2(p.x*.012,v*120.+seed*3.))*.4; float edge=smoothstep(.055,.0,.5-abs(v))+.9*smoothstep(16.,0.,p.x-x0)+smoothstep(26.,0.,x1-p.x)*press; float fib=noise(p*.55)*.5+noise(p*.21)*.5;
  float d=.86+.20*(streak-.5)+.20*edge+.10*(fib-.5); vec3 c=pow(ink,vec3(max(d,0.)*1.1)); o=vec4(mix(vec3(1.),c,in_),1.); }`
export const felt = (g, { x, y, w, h, to, slant = -.16, seed = 1, press = 1, ink = [1, .885, .20] }) => { if (to <= x) return; const k = g.getTransform().a; g.save(); g.globalCompositeOperation = 'multiply'; g.drawImage(gl.run(FELT, { at: [x, y, w, h], to, slant, seed, press, ink }, Math.round(W * k), Math.round(H * k)), 0, 0, W, H); g.restore() }
/** Frame of the clip: the first line is marked on 84.84, the second on 85.48, the note is written until 86.9. */
const frame = b => { const m = app.clip?.marks || {}, a = m.touch ?? 18, mid = m.marked ?? 44, next = m.second ?? 49, end = m.markedSecond ?? 81, w = m.write ?? 95, l = m.lift ?? 213
  return b < 84.9 ? lerp(a - 3, mid, prog(b, 84.29, 84.84)) : b < 85.5 ? lerp(next, end, prog(b, 84.96, 85.48)) : lerp(w, l, prog(b, 85.62, 86.95)) }
export default {
  async load() { app = await appClip('pdf', c => standIn(c, 9, 1)) },
  prepare: t => app.need(frame(t / beat(1))),
  blur: t => { const b = t / beat(1); return b > 84.35 && b < 84.85 || b > 85 && b < 85.5 ? 5 : 1 },
  draw(g, t, film) {
    const b = t / beat(1), k = 1 - (1 - prog(b, 84, 85.3)) ** 3, back = ease.inOut(prog(b, 85.35, 86.25)), n = prog(b, 84, 87)
    film.look = { ...film.look, vignette: .18, bloom: .15, fringe: .5, grain: .04 }
    let p = mixPose({ x: 1960, y: 800, w: 1900, rx: .66, rz: .30, ry: -.10 }, { x: 1640, y: 742, w: 1330, rx: .60, rz: .235, ry: -.08 }, k); p = mixPose(p, { x: 1590, y: 776, w: 1090, rx: .60, rz: .20, ry: -.05 }, back); p.x -= 12 * n
    device(g, app.at(frame(b), []), p, { blur: lerp(90, 60, back), focus: [lerp(.36, .66, back), .43], table: { lift: 0, color: [.80, .795, .785], sun: 1.1 } })
    // two strokes, one below the other, as one marks something large; they run together with the two in the app
    const w = word('Mark', { font: 'typewriter', size: 262 }), x = IT.right - w.w, m1 = ease.inOut(prog(b, 84.32, 84.84)), m2 = ease.inOut(prog(b, 84.98, 85.48))
    if (m1 > 0) felt(g, { x: x - 22, y: 437, w: w.w + 60, h: 122, to: lerp(x - 22, IT.right + 22, m1), press: .3 + .7 * prog(b, 84.8, 84.9), seed: 1 })
    if (m2 > 0) felt(g, { x: x - 36, y: 535, w: w.w + 60, h: 122, to: lerp(x - 36, IT.right + 12, m2), press: .3 + .7 * prog(b, 85.44, 85.54), seed: 5 })
    g.fillStyle = '#171412'; for (const l of w.letters) { g.save(); g.translate(x + l.x, IT.base); g.fill(l.path); g.restore() }
    drawIt(g, { color: '#171412' })
  },
}
