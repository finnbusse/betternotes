// The first three seconds: no music yet, a voice asks "I mean, what's the best that could happen?". First picture: a drop of ink hangs on its thread right before the lens over his paper.
// The words come on the paper as they are said; the question mark has no point. The drop comes off at 2.55 and falls exactly into that place on the first note (3.007): that is what happens.
// Last picture = `opening` at 0.68 s (same paper, light, camera, drop: lib/flight.js, lib/sea.js), where the sentence runs into the drop and "What" comes out of it.
import { W, H, beat, lerp, prog, smooth, ease, wander } from '../lib/base.js'
import * as sea from '../lib/sea.js'
import { shot, eyeOf, WORDS, speak, HIT } from '../lib/flight.js'
export const T0 = beat(200), OFF = HIT - beat(1), OFFGOES = 2.555, HANG = [0, 0, 2.35]
// the voice as the drop feels it: [from, to, how loud]
const LOUD = [[.40, .47, .9], [.47, .80, .55], [1.835, 1.97, .5], [1.99, 2.09, .7], [2.215, 2.40, 1.0], [2.53, 2.62, .45], [2.665, 2.775, .4], [2.78, 2.95, .4]]
const loud = v => LOUD.reduce((s, [a, b, k]) => s + k * smooth(prog(v, a - .01, a + .03)) * (1 - smooth(prog(v, b - .02, b + .12))), 0)
export function voiceShot(v) {
  const t = v - OFF; if (v >= HIT) return shot(t, true)
  const p = shot(Math.max(t, 0)), c = eyeOf(v); p.cam = sea.camera({ eye: c.eye, look: c.look, roll: c.roll, f: sea.FOCAL })
  // ---- the drop
  const fall = prog(v, OFFGOES, HIT) ** 2, thin = prog(v, 0, OFFGOES) ** 3, gone = prog(v, OFFGOES, OFFGOES + .15), sag = .10 * smooth(prog(v, .8, OFFGOES)) + .05 * thin
  const R = .17 * lerp(.86, 1, smooth(prog(v, 0, 2.3))), z = lerp(HANG[2] - sag, .10, fall)
  p.ball = [HANG[0], HANG[1], z, R]; p.flat_ = 1; p.pull = [0, 0, 1, 0]
  const q = v - OFFGOES, ring = q < 0 ? 0 : .13 * Math.exp(-q * 5) * Math.cos(q * 34)
  p.shake = loud(v) * .035 * Math.sin(v * 2 * Math.PI * 17) - ring + .018 * Math.sin(v * 7.3); p.bend = [wander(v * 1.1, 31) * .5, wander(v * 1.0, 32) * .5]
  p.neck = v < OFFGOES + .3 ? [lerp(.44, .36, thin) * (1 - .5 * gone), lerp(.15, .02, thin) * (1 - .6 * gone), lerp(4.4, .7, ease.out(gone)), 4.4 + 20 * gone] : null; p.spat = 0
  p.say = v < 1.78 ? { id: 'mean', now: v + .03, since: 0, drain: 0, out: prog(v, 1.0, 1.78) } : { id: 'saying', now: v + .03, since: 0, drain: 0 }
  p.rough = lerp(.30, .36, smooth(prog(v, 1.2, 2.3))); p.lampFall = .013
  // ---- the lens: first on the drop, then on the words
  const far = Math.hypot(...c.eye.map((a, i) => a - [-2.2, 2.2, 0][i])), near = Math.hypot(...c.eye.map((a, i) => a - p.ball[i])), rack = smooth(prog(v, .15, .46))
  p.dof = [lerp(near * 1.6, far, rack), lerp(24, 7, rack), lerp(26, 18, rack)]
  return p
}
export default {
  async load() { sea.load(WORDS); speak() },
  shutter: 1 / 120, blur: t => t - T0 > 2.62 && t - T0 < HIT - .01 ? 4 : 1,
  draw(g, t, film) { const k = g.getTransform().a; g.drawImage(sea.draw(voiceShot(t - T0), Math.round(W * k), Math.round(H * k)), 0, 0, W, H); film.look.bloom = .2; film.look.vignette = .16 },
}
