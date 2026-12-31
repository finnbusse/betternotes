// First picture (beat 8): low over the ruled sheet, the drop in the middle on the horizon. Last picture (beat 16): a disc of ink, r 300, at 960, 540 on the sheet of `perfect`.
import { W, H, C, BEAT, prog, smooth } from '../lib/base.js'
import { paper } from '../lib/look.js'
import * as sea from '../lib/sea.js'
import { shot, sunR, WORDS } from '../lib/flight.js'
// the sheet exactly as it lies in scenes/perfect.js on beat 16; the ink of the disc is C.deep in both
const GROUND = { zoom: .80, move: [40, -20], light: [.24, 1.13], rough: .55 }
let sheet
export default {
  async load() { sea.load(WORDS) },
  shutter: 1 / 120, blur: t => t > .34 && t < .68 ? 4 : t > 4.9 && t < 5.7 ? 5 : 1, // the fall and the swoop; in the flight the writing itself carries its streak
  draw(g, t, film) {
    const k = g.getTransform().a, b = t / BEAT, over = smooth(prog(b, 15.4, 15.97)); g.drawImage(sea.draw(shot(t), Math.round(W * k), Math.round(H * k)), 0, 0, W, H)
    // the light becomes the sheet of `perfect` (its paper, its ink), so that nothing but the word comes on 16
    if (over > 0) { sheet ||= film.canvas(g.canvas.width, g.canvas.height); const q = sheet.getContext('2d'); q.setTransform(k, 0, 0, k, 0, 0); q.globalAlpha = 1; paper(q, GROUND)
      q.fillStyle = C.deep; q.beginPath(); q.arc(W / 2, H / 2, sunR(b), 0, 7); q.fill()
      g.save(); g.globalAlpha = over; g.drawImage(sheet, 0, 0, W, H); g.restore() }
    film.look.bloom = .2; film.look.vignette = .16
  },
}
