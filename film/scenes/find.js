// FIND it. (beats 76-80)
// The letters of "Plot" have flown up; from below come words that all look alike - Kind, Wind, Mind, Bind - and rush past "it." like a drum, while on the tablet by the window "light" is typed and
// the pages it was written on by hand come up. On 77.5 a finger touches the first of them and the drum stops: Find. On 78 the mark of the app goes over "Find" and, on the same line, over the
// handwritten "Light" on the opened page. Then the eye goes to it, round the edge of the tablet; "Find it." stands.
// First picture: the drum at full speed, "it." black on the bright table. Last picture: "Find it." on the left, big on the right the page with the marked word.
import { beat, prog, ease, lerp, clamp, smooth } from '../lib/base.js'
import { word } from '../lib/type.js'
import { device, drawIt, pin, IT } from '../lib/device.js'
import { appClip } from '../lib/appclip.js'
import { smear } from '../lib/smear.js'
import { standIn } from '../lib/standin.js'
import { TABLE } from './write.js'
let app
const WORDS = ['Kind', 'Wind', 'Mind', 'Fund', 'Bind', 'Fond', 'Rind', 'Find', 'Hind', 'Ford', 'Mild', 'Bird', 'Wild', 'Fine'], STEP = 262, N = WORDS.length, HIT = 7
const MARK = [234, 196, 184], AT = [387 / 2560, 566 / 1600]                              // the colour of the mark in the app; the left end of the marked word there
// beat -> frame of the clip: typed quickly, the hits at 77, the finger on 77.5, the page open, its mark on 78 (it pulses in the app; held where it is strong)
const keys = m => [[75.9, m.type], [76.6, m.typed], [77.0, m.typed + 17], [77.48, m.touch], [77.72, m.touch + 14], [77.93, m.touch + 27], [78.12, m.touch + 45], [78.6, m.touch + 74], [80, m.touch + 76]]
let KEYS = keys({ type: 18, typed: 48, touch: 86 })
const frame = t => { const b = Math.round(t * 60) / 60 / beat(1); for (let i = 1; i < KEYS.length; i++) if (b <= KEYS[i][0]) { const [x, f] = KEYS[i - 1], [y, h] = KEYS[i]; return lerp(f, h, clamp((b - x) / (y - x))) } return KEYS.at(-1)[1] }
export default {
  async load() { app = await appClip('find', (c, now) => standIn(c, 9, 1), { turns: true }); if (app.clip?.marks?.touch) KEYS = keys(app.clip.marks) },
  prepare: t => app.need(frame(t)),
  shutter: 1 / 80,
  blur: t => { const b = t / beat(1); return t > beat(80) - 1 / 170 ? 1 : b > 79.6 ? 10 : b > 79.0 ? 5 : 1 },
  draw(g, t, film) {
    film.look.fringe = .5; film.look.vignette = .14
    const b = t / beat(1)
    // the tablet: its left edge stands just right of the full stop, the marked word on the line of "Find"; later the eye goes nearer, round that edge
    const go = .16 * ease.inOut(prog(b, 77.9, 79.4)) + .84 * ease.in(prog(b, 78.5, 80.05)), n = prog(b, 76, 80), w = lerp(1500 + 40 * n, 2350, go), rx = lerp(.40, .16, go), rz = lerp(.050 - .02 * n, .012, go)
    const edge = 1028, sc = w / 2560
    const p = pin({ w, rx, rz, ry: 0 }, app.aspect, [-.026, AT[1]], [edge, lerp(478, 470, go)])
    device(g, { ...app.at(frame(t), []), t: t * 9 }, p, { blur: 46, focus: [lerp(.3, AT[0] + .03, go), AT[1]], table: { ...TABLE, color: [.845, .85, .855], sun: 1.05 } })
    // the drum: fast, slower, and it catches on the word with a small knock
    const v = b - 77.5, posAt = b => { const v = b - 77.5; return v < 0 ? HIT - 19 * (1 - prog(b, 75.8, 77.5)) ** 2.1 : HIT + .085 * Math.sin(v * 17) * Math.exp(-v * 6.5) }, still = prog(b, 77.45, 77.75), gone = prog(b, 77.75, 78.4)
    const find = word('Find', { font: 'serif', size: IT.size }), x0 = IT.right - find.w - 22, x1 = IT.right + 14, m = ease.inOut(prog(b, 77.92, 78.16))
    if (m > 0) { g.save(); g.globalCompositeOperation = 'multiply'; g.fillStyle = `rgb(${MARK})`; g.beginPath(); g.roundRect(x0, IT.base - 206, (x1 - x0) * m, 242, 9); g.fill(); g.globalCompositeOperation = 'source-over'; g.globalAlpha = .38; g.fill(); g.restore() }
    const open = 1 / 70, fast = Math.abs(posAt(b + .01) - posAt(b - .01)) / .02 * open / beat(1) * STEP, M = fast < 3 ? 1 : clamp(Math.ceil(fast / 3.4), 4, 44)
    smear(g, M, open, (c, dt) => {
      const pos = posAt(b + dt / beat(1))
      for (let i = Math.floor(pos) - 3; i <= Math.ceil(pos) + 3; i++) {
        const d = i - pos, ang = d * .50; if (Math.abs(ang) > 1.5) continue
        const y = Math.sin(ang) * STEP / .50, sy = Math.cos(ang), w = word(WORDS[((i % N) + N) % N], { font: 'serif', size: IT.size }), here = i === HIT, a = here ? lerp(.85 * sy ** 2, 1, still) : .85 * lerp(1, .10, still) * (1 - gone) * sy ** 2; if (a < .01) continue
        c.save(); c.translate(IT.right - w.w, IT.base - 70 + y); c.scale(1, sy); c.translate(0, 70); c.globalAlpha = a
        const bl = Math.abs(d) * 5; if (bl > .5 && !(here && b > 77.5) && M < 9) c.filter = `blur(${bl.toFixed(1)}px)`
        c.fillStyle = '#171412'; for (const l of w.letters) { c.save(); c.translate(l.x, 0); c.fill(l.path); c.restore() } c.restore()
      }
    })
    drawIt(g, { color: '#171412' })
  },
}
