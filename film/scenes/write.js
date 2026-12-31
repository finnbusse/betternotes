// WRITE it. (beats 64-68)
// First picture: the page of the app so near that it fills everything: white ruled paper, empty but for the full stop of "it." at (960, 540) standing on a rule (`title` shows this sheet through its
// ink). At 64.05 he writes "Write" in ink, big, on that rule; "it" opens out of the point. On 66 the world changes and the words stay: a table by the window, right of the full stop the tablet, whole.
// On its page a line is being written, and that line lies on the same height as "Write it.": the eye goes in along it, so near that one sees it grow. Last picture: the line on the glass, still growing.
import { beat, prog, ease, lerp } from '../lib/base.js'
import { device, daylight, drawIt, pin, IT } from '../lib/device.js'
import { appClip } from '../lib/appclip.js'
import { cutHand, drawHand } from '../lib/hand.js'
import { standIn } from '../lib/standin.js'
let app, sheet, was
export const TABLE = { lift: 0, color: [.82, .825, .83], sun: 1.1, tint: [1.19, 1.175, 1.13] }
// the page in the clip (pixels of 2560 x 1600): the rule the pen writes on, the distance of the rules; for the near view the page is pushed up by UP pixels, empty ruled paper follows
const ROW = 1355.5, STEP = 87.7, UP = 526, CUT = 66
const frame = t => { const b = Math.round(t * 60) / 60 / beat(1); return b < CUT ? 0 : 18 + (b - CUT) * 66 }          // the line of the clip begins on the cut
const near = f => {
  const s = app.at(f, [.12]); if (!app.real) return s
  if (!sheet) { sheet = document.createElement('canvas'); sheet.width = 2560; sheet.height = 1600 }
  if (was !== s.key) { const c = sheet.getContext('2d'), im = s.image, k = im.width / 2560; was = s.key; c.drawImage(im, 0, UP * k, im.width, im.height - UP * k, 0, 0, 2560, 1600 - UP)
    const y0 = 1400, h = Math.round(2 * STEP); for (let y = y0 - UP + h; y < 1600; y += h) c.drawImage(im, 0, y0 * k, im.width, h * k, 0, y, 2560, h) }
  return { image: sheet, key: 'near' + s.key, slot: 'app' }
}
/** His word in ink, big: wet where it was just written (a thin light on its shoulder), then dry. */
export function inkWord(g, name, x, y, scale, p, { width = .92, color = '#13204F', wet = '#B9C8F5', dry = 0 } = {}) {
  drawHand(g, name, { x, y, scale, width, color, p })
  if (dry < 1) for (let i = 0; i < 4; i++) { const z = p - .05 * i, a = z - .05; if (z <= 0) break; g.save(); g.filter = 'blur(1px)'; drawHand(g, name, { x: x - scale * width * .16, y: y - scale * width * .17, scale, width: width * .14, color: wet, a: .5 * (1 - i / 4) * (1 - dry), from: Math.max(0, a), p: z }); g.restore() }
}
export default {
  async load() { cutHand('line12', 24, 29, 'Write'); app = await appClip('write-page', (c, now) => standIn(c, 5, now), { turns: true }) },
  prepare: t => app.need(frame(t)),
  shutter: 1 / 90,
  blur: t => { const b = t / beat(1); return b > 66.42 && b < 67.02 ? 9 : 1 },
  draw(g, t, film) {
    film.look.fringe = .5; film.look.vignette = t / beat(1) < CUT ? .07 : .2; const b = t / beat(1), asp = app.aspect, f = frame(t), k = prog(b, 64.05, 65.45), w = .55 * ease.inOut(k) + .45 * k
    if (b < CUT) { // near: a slow glide along the line
      const n = prog(b, 64, CUT)
      device(g, near(f), pin({ w: lerp(5640, 5760, n), rx: .10 + .05 * n, rz: -.010 }, asp, [lerp(.352, .362, n), (ROW - UP + 4 * STEP) / 1600], [960, IT.base + 3]), { blur: 85, focus: [.33, (ROW - UP + 3 * STEP) / 1600], table: TABLE }); daylight(g, { k: .55, t: t * 9, at: [-60 + 40 * n, -40], size: 1.25 })
    } else { // the table by the window; the eye goes in to the line that is being written, round the left edge of the tablet: that edge and that line stay where they are
      const n = prog(b, CUT, 68), go = ease.inOut(prog(b, 66.3, 67.12)), nah = prog(b, 67, 68)
      const p = pin({ w: lerp(764 + 24 * n, 1980 + 110 * nah, go), rx: lerp(.66, .30, go), rz: lerp(-.17, -.022, go) }, asp, [-.026, ROW / 1600], [lerp(1034, 1026, go), IT.base - 2])
      device(g, { ...app.at(f, [.12 + .85 * n]), t: t * 9 }, p, { blur: 40 + 30 * go, focus: [.34, ROW / 1600], table: { ...TABLE, sun: lerp(.6, 1.22, ease.inOut(prog(b, 66.1, 67))) } })
    }
    inkWord(g, 'Write', 92, IT.base, (IT.right - 24 - 92) / 32.6, w, { dry: prog(b, 65.45, 66.4) })
    // "it" opens out of the point, to the left, in three pictures (the t whole at once, no scraps)
    const out = b < 64.012 ? 0 : .43 + .57 * ease.out(prog(b, 64.02, 64.09)); drawIt(g, { color: '#171412', dot: '#0C1637', a: 0 })
    if (out > 0) { g.save(); g.beginPath(); g.rect(IT.x - IT.r - 230 * out, 300, 230 * out + IT.r, 300); g.clip(); drawIt(g, { color: '#171412', stop: 0 }); g.restore() }
  },
}
