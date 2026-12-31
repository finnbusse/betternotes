// First picture: his paper from very near, almost along it, a drop of ink hanging before it out of focus. Last picture (beat 8): low over the
// ruled sheet, the drop in the middle on the horizon. One unbroken take with `endless`: lib/flight.js (camera, drop, words), lib/sea.js (the land).
import { W, H } from '../lib/base.js'
import * as sea from '../lib/sea.js'
import { shot, WORDS } from '../lib/flight.js'
export default {
  async load() { sea.load(WORDS) },
  shutter: 1 / 120, blur: t => t > .34 && t < .68 ? 4 : t > 4.9 && t < 5.7 ? 5 : 1, // the fall and the swoop; in the flight the writing itself carries its streak
  draw(g, t, film) { const k = g.getTransform().a; g.drawImage(sea.draw(shot(t), Math.round(W * k), Math.round(H * k)), 0, 0, W, H); film.look.bloom = .2; film.look.vignette = .16 },
}
