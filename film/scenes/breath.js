// Night. Everything that was ever written has run together into one drop of ink and hangs in the dark, turning.
// FIRST picture (beat 48.3, there the clock of the film enters; the loudest instant of the music): the ground of `mistakes`, the drop in the middle (960, 540), radius 128, is struck:
// it swells and swings out within half a second, a thin cold ring of light runs from it past the frame and uncovers the dust and the haze.
// It is the full stop of the sentence that is said here: his hand writes "better" with light up to it, and on beat 55 the full stop lets go and falls.
// LAST picture (beat 56): the drop, falling, in the middle again (960, 540), radius END (see title.js: there the world turns white round it).
import { W, H, beat, prog, lerp, ease, spring, wander, clamp, hash2, smooth } from '../lib/base.js'
import { word, drawWord } from '../lib/type.js'
import { drawHand, tipOf, hand } from '../lib/hand.js'
import * as gl from '../lib/gl.js'
import { drop } from '../lib/drop.js'
export const END = 102
const cx = W / 2, cy = H / 2, HAND = 'better1', SCALE = 15.5, R0 = 128, STOP = 40, X = 1352, Y = 552
// the air of the room: one slant of light from a window far to the right, a breath of haze in it; `up` = the brightness that comes from below while it falls
const AIR = `uniform float up, on, hit, swing; void main(){ vec2 p=vec2(uv.x*1.7778,uv.y); p+=normalize(p-vec2(.889,.5)+1e-4)*swing; vec2 a=vec2(1.72,1.14); vec2 d=p-a; float al=-(d.x*.62+d.y*.78), ac=d.x*.78-d.y*.62; float w=.12+al*.30; float beam=exp(-ac*ac/(w*w))*exp(-al*1.05)*step(0.,al);
  float haze=.62+.76*fbm(vec2(al*2.2-t*.035,ac*3.4+t*.02)+4.); float far=exp(-length(d)*1.5); vec3 c=vec3(.0083,.0109,.0226)+(vec3(.060,.084,.138)*beam*haze+vec3(.034,.048,.084)*far)*on; c+=vec3(.050,.082,.170)*hit*exp(-length(uv*vec2(1.7778,1.)-vec2(.889,.5))*3.4); c*=1.-.35*up;
  vec2 e=(p-vec2(.889,-.30))*vec2(.62,1.); float s=exp(-dot(e,e)*(9.-5.5*up)); c+=vec3(.42,.53,.74)*s*up; float n=hash(gl_FragCoord.xy+floor(t*24.)*13.)+hash(gl_FragCoord.yx+floor(t*24.)*7.+91.)-1.; c=pow(c,vec3(.92)); vec2 h=gl_FragCoord.xy*1080./res.y/3.+floor(t*24.)*17.; vec3 z=vec3(hash(h),hash(h+37.),hash(h+71.))-.5; o=vec4(c+n*.0046+z*.0085,1.); }`
export default {
  blur: t => 1,
  draw(g, t, film) {
    const b = t / beat(1), L = film.look; L.grain = .06; L.vignette = .1; L.bloom = 0; L.fringe = .6
    // ---- the blow: h = seconds since; the ring runs in an even step past the corners of the picture
    const h = t - beat(48.3), struck = h >= 0 ? Math.exp(-h * 6.2) : 0, ring = h >= 0 ? 96 + 1950 * h : 0, glow = h >= 0 ? .92 * (1 - prog(h, .10, .62)) : 0
    // ---- where the camera is: near, then slowly away until the drop is the full stop of a line; at last it falls with it
    const away = ease.inOut(prog(b, 51.4, 54.1)), drift = prog(b, 48, 54)
    const s = Math.max(0, t - beat(55)), T = beat(1), after = smooth(prog(s, .10, T * .92))
    const close = smooth(prog(b, 48, 52.4)); let r = lerp(R0 * (1 + .84 * close), STOP, away) * (1 + .012 * wander(t * .5, 3)); r = lerp(r, END, ease.inOut(prog(s, .06, T))); r *= 1 + .19 * struck * (1 - Math.exp(-h * 70)) * (.55 + .45 * Math.cos(h * 26))
    const fallen = 2300 * s * s, follow = 2300 * s * s * after         // how far it has fallen in the world, and how far the eye has come after it
    let x = lerp(cx, X, ease.inOut(prog(b, 51.7, 54.0))), y = lerp(cy - 34 * close, Y, away); const x0 = x, y0 = y
    x = lerp(x, cx, smooth(prog(s, .12, T))); y = y0 + (fallen - follow) * .8; y = lerp(y, cy, smooth(prog(s, .30, T)))
    y += (1 - prog(s, 0, .1)) * 3.5 * wander(t * .45, 9) * (r / R0)
    const speed = follow > 0 ? 2300 * 2 * s * after : 0, up = follow * 1.15          // of the world past the eye, units a second
    // ---- the air: one window far to the right, so faint that one feels it more than one sees it
    g.drawImage(gl.run(AIR, { t, up: prog(s, .25, T) ** 2, on: smooth(prog(b, 48.3, 49.5)), hit: struck, swing: h >= 0 ? -.05 * Math.exp(-h * 5) * Math.sin(h * 11) : 0 }, g.canvas.width, g.canvas.height), 0, 0, W, H)
    // ---- dust, in the slant of light only
    if (!film.mote) { film.mote = [film.canvas(64, 64), film.canvas(64, 64)]; film.mote.forEach((c, n) => { const q = c.getContext('2d'), G = q.createRadialGradient(32, 32, 0, 32, 32, 31); for (const [o, v] of n ? [[0, .55], [.7, .62], [.88, .9], [.95, .5], [1, 0]] : [[0, 1], [.12, .82], [.3, .34], [.6, .07], [1, 0]]) G.addColorStop(o, `rgba(196,216,255,${v})`); q.fillStyle = G; q.fillRect(0, 0, 64, 64) }) }
    g.save(); g.globalCompositeOperation = 'lighter'
    const zoom = Math.min(1.3, r / R0), p = prog(b, 53, 54.55), pen = tipOf(HAND, ease.inOut(p) * .25 + p * .75), hw = hand(HAND).w * SCALE, left = x0 - STOP - 44 - hw, base = y0 + STOP
    const tipX = left + pen.x * SCALE, tipY = base + pen.y * SCALE - up, writing = p > 0 && p < 1
    for (let i = 0; i < 170; i++) {
      const dz = hash2(i, 1), near = .35 + 2.6 * dz * dz * dz, k = lerp(1, .55 + .45 * zoom, .35 * near)       // near ones pass faster
      let u = (hash2(i, 2) * 1.3 - .15) * W + 26 * near * wander(t * .16, i) + (x - cx) * .10 * near, v = (hash2(i, 3) * 1.3 - .15) * H + 22 * near * wander(t * .13, i + 500) - t * 5 * near
      u = cx + (u - cx) * k; v = cy + (v - cy) * k - up * (.35 + .5 * near); v = ((v + 200) % (H + 400) + H + 400) % (H + 400) - 200
      const along = ((u - W * .84) * -.62 + (v - 0) * .78), across = ((u - W * .84) * .78 + (v - 0) * .62); let a = Math.exp(-(((across + 40) / (190 + along * .16)) ** 2)) * (.9 - .45 * clamp(along / 1300)) 
      a = Math.max(a * 1.7, .06); const off = Math.hypot(u - cx, v - cy); a *= smooth(clamp((ring - off) / 260)); if (h < .7) a += 1.6 * glow * Math.exp(-(((off - ring) / 70) ** 2)); if (writing) a += .8 * Math.exp(-(((u - tipX) ** 2 + (v - tipY) ** 2) / 130 ** 2))
      const far = Math.abs(dz - .45), disc = far > .30, blurry = 1.5 + 15 * far ** 1.5 * (dz > .45 ? 2.1 : .7) * (dz > .93 ? 2.2 : 1), tw = .55 + .45 * wander(t * .9 + i, i + 90); a *= 1.25 * tw / (blurry * blurry * (dz > .93 ? .055 : .16) + .5)
      if (a < .006) continue; const len = speed * near * .011 * (.35 + .5 * near), R = blurry * (disc ? 1.05 : 2.3); g.globalAlpha = Math.min(1, a / (1 + len / blurry * .16)); g.drawImage(film.mote[disc ? 1 : 0], u - R, v - R - len / 2, 2 * R, 2 * R + len)
    }
    g.globalAlpha = 1; g.restore()
    // ---- his hand, with light
    if (p > 0 && up < 1400) {
      const at = { x: left, y: base - up, scale: SCALE, p: ease.inOut(p) * .25 + p * .75 }, out = 1 - .25 * prog(s, .1, .5), stretch = speed * .010
      const line = film.line ||= film.canvas(W, H), lg = line.getContext('2d'); lg.setTransform(1, 0, 0, 1, 0, 0); lg.globalCompositeOperation = 'lighter'; lg.clearRect(0, 0, W, H)
      const n = stretch > 6 ? 14 : 1; for (let i = 0; i < n; i++) drawHand(lg, HAND, { ...at, y: at.y + (n > 1 ? (i / (n - 1) - .5) * stretch : 0), a: n > 1 ? Math.min(1, 4.5 / n) : 1, width: .92, color: '#C6D6FB' })
      g.save(); g.globalCompositeOperation = 'lighter'
      const tint = (blur, a, c) => { const m = film.mist ||= film.canvas(W / 4, H / 4), mg = m.getContext('2d'); mg.setTransform(1, 0, 0, 1, 0, 0); mg.globalCompositeOperation = 'source-over'; mg.filter = 'none'; mg.clearRect(0, 0, W / 4, H / 4); mg.filter = `blur(${blur / 4}px)`; mg.drawImage(line, 0, 0, W / 4, H / 4); mg.filter = 'none'; mg.globalCompositeOperation = 'source-in'; mg.fillStyle = c; mg.fillRect(0, 0, W / 4, H / 4); g.globalAlpha = a * out; g.drawImage(m, 0, 0, W, H) }
      tint(60, .26, '#38559A'); tint(16, .30, '#5C80CE'); tint(5, .42, '#A9C2F6')
      g.globalAlpha = .62 * out; g.drawImage(line, 0, 0)                      // the edge still blue, the core white: light, not paint
      lg.clearRect(0, 0, W, H); for (let i = 0; i < n; i++) drawHand(lg, HAND, { ...at, y: at.y + (n > 1 ? (i / (n - 1) - .5) * stretch : 0), a: n > 1 ? Math.min(1, 4.5 / n) : 1, width: .52, color: '#fff' })
      g.filter = `blur(${2.2 * g.canvas.width / W}px)`; g.globalAlpha = .9 * out; g.drawImage(line, 0, 0); g.filter = 'none'
      if (writing) { const q = g.createRadialGradient(tipX, tipY, 0, tipX, tipY, 120); q.addColorStop(0, 'rgba(255,255,255,.95)'); q.addColorStop(.05, 'rgba(225,235,255,.55)'); q.addColorStop(.25, 'rgba(110,145,215,.12)'); q.addColorStop(1, 'rgba(60,90,160,0)'); g.globalAlpha = pen.down ? 1 : .55; g.fillStyle = q; g.fillRect(tipX - 120, tipY - 120, 240, 240) }
      g.restore()
    }
    // ---- the ring of light: a hair of a line, its light falls off inwards; brighter where the window is
    if (glow > 0 && ring < 1500) { g.save(); g.globalCompositeOperation = 'lighter'; const C = g.createConicGradient(-.9, cx, cy); for (const [o, v] of [[0, 1], [.14, .72], [.34, .16], [.52, .30], [.66, .52], [.80, .34], [1, 1]]) C.addColorStop(o, `rgba(${150 + 40 * v},${184 + 32 * v},255,${v})`); g.strokeStyle = C
      const P = new Path2D(); for (let i = 0; i <= 180; i++) { const w = i / 180 * 2 * Math.PI, q = ring * (1 + .010 * wander(Math.cos(w) * 1.6 + 4, 21) + .010 * wander(Math.sin(w) * 1.6 + 9, 22)); P.lineTo(cx + q * Math.cos(w), cy + q * Math.sin(w)) }
      const px = g.canvas.width / W; for (const [w, soft, v] of [[26, 13, .20], [7, 3, .34], [1.7, 0, 1]]) { g.filter = soft ? `blur(${soft * px}px)` : 'none'; g.globalAlpha = glow * v; g.lineWidth = w; g.stroke(P) } g.filter = 'none'; g.restore() }
    // ---- the drop
    const let_go = s > 0 ? Math.exp(-s * 3.2) * Math.cos(s * 2 * Math.PI * 4.6) : 0
    drop(g, t, { x, y, r, wob: s > 0 ? .10 * (1 - let_go) + .06 * prog(s, 0, .5) : .008 * wander(t * .8, 5) - .17 * struck * Math.cos(h * 27), wob2: s > 0 ? -.05 * prog(s, 0, .2) : .010 + .09 * struck * Math.sin(h * 35), lit: .9 * smooth(prog(b, 53.3, 54.6)) * (1 - .8 * prog(s, .05, .45)),
      pen: writing ? [(tipX - x) / 300, -(tipY - y) / 300, smooth(prog(p, .3, .9)) * .5] : [-1, 0, 0], fall: prog(s, .2, T) ** 2 * 1.1, inside: lerp(1, .6, away) })
    // ---- the words, small, beneath
    const say = [['So', 50, 51], ['we made', 51, 52], ['something', 52, 53]]
    for (const [w, a, z] of say) if (b >= a && b < z) drawWord(g, word(w, { font: 'serif', size: 60 }), cx, 820, { color: '#E6EAF3' })
  },
}
