// The one unbroken take of the first 10.7 seconds: where the camera is, where the drop is, what lies on the paper. scenes/opening.js shows
// beats 0-8 of it, scenes/endless.js beats 8-16. All of it a function of the time alone.
import { BEAT, prog, lerp, clamp, ease, spring, wander, smooth } from './base.js'
import * as sea from './sea.js'
// Every word has another typeface; in each of them the drop is a round part of the word: the full stop after What, the dot of the i, the end of the r, the dot of the question.
export const WORDS = {
  what: { text: 'What', font: 'bodoni', size: 2.9, ball: [2.625, -.062], bleed: .008 },
  if: { text: 'if', font: 'playfair-italic', size: 3.0, ball: [.255, -.697], bare: true },
  paper: { text: 'paper', font: 'typewriter', size: 2.65, ball: [.726, -.368] },
  never: { text: 'never', font: 'instrument', size: 4.1, ball: [1.833, -.468] },
  ended: { text: 'ended?', font: 'serif', size: 2.45, ball: [2.966, -.061], bare: true },
}
// The sentence that is spoken before the music (scene `voice`, seconds v of its own): it lies on the sheet, the point of its question mark is missing at 0, 0. The seconds of the words are
// measured in the sound track. The type follows the voice: "best" is the loudest and highest, then the voice sinks into its creak, and the line sinks with it to the place where the drop falls.
const run = (a, b, n) => Array.from({ length: n }, (_, i) => a + (b - a) * i / Math.max(n - 1, 1))
export const HIT = 3.0067, MEAN = [{ text: 'I mean,', font: 'serif-italic', size: 1.62, x: -4.72, y: 2.45, turn: .06, at: [.40, .44, ...run(.47, .66, 4), .70] }], MEANRECT = [-5.8, 1.2, 6.8, 3.6]
export const SAYING = [
  { text: 'what\u2019s the', font: 'serif', size: 1.22, x: -5.0, y: 5.12, at: [...run(1.825, 1.93, 6), 1.96, ...run(1.985, 2.05, 3)] },
  { text: 'best', font: 'serif-black', size: 2.6, x: -5.7, y: 2.98, at: [2.215, 2.25, 2.37, 2.43] },
  { text: 'that could', font: 'serif', size: 1.22, x: -5.35, y: 1.60, at: [2.53, 2.55, 2.57, 2.60, 2.63, ...run(2.665, 2.76, 5)] },
  { text: 'happen?', font: 'serif-italic', size: 1.9, dot: true, at: [2.78, 2.805, 2.83, 2.855, 2.88, 2.905, 2.93] }], SAYRECT = [-7.2, -1.9, 8.6, 8.4], TURN = .055
/** Puts both on the sheet (once). */
export const speak = () => { sea.setSaying('mean', MEAN, MEANRECT); sea.setSaying('saying', SAYING, SAYRECT, { turn: TURN }) }
const SAY = [['what', 2], ['if', 3], ['paper', 4], ['never', 5], ['ended', 6]]
const mix3 = (a, b, k) => a.map((v, i) => lerp(v, b[i], k)), norm = a => { const l = Math.hypot(...a); return a.map(v => v / l) }
const bump = (s, up = .05, down = 5) => s < 0 ? 0 : s < up ? smooth(s / up) : Math.exp(-(s - up) * down)
/** How far one has flown (units) and how fast (units a second). */
const V = [[7.3, 0], [8.2, 14], [9, 20], [12, 22], [13, 26], [14.5, 48], [16, 95]]
export function speed(b) { if (b <= V[0][0]) return 0; for (let i = 1; i < V.length; i++) if (b <= V[i][0]) return lerp(V[i - 1][1], V[i][1], smooth((b - V[i - 1][0]) / (V[i][0] - V[i - 1][0]))); return V.at(-1)[1] }
const way = [0]; for (let i = 1; i <= 1000; i++) way.push(way[i - 1] + (speed((i - 1) / 100 + 7) + speed(i / 100 + 7)) / 2 * .01 * BEAT)
export const flown = b => { const x = clamp((b - 7) * 100, 0, 999.9), i = Math.floor(x); return lerp(way[i], way[i + 1], x - i) }

// the waves across the way: one is on top of the first on beat 10, of the second on beat 12
const S10 = flown(10) - 9.5, S12 = flown(12) - 9.5, WAVE = 2 * Math.PI / (S12 - S10), START = -S10 * WAVE
const RING = 2 * Math.PI / .42 // from ring to ring in the tube; one flies past us on every half beat from 13 on, faster towards the end
const T0 = 44 * Math.PI / 180
/** How large the sun is on the screen (radius, units of the picture) from beat 14 to 16. */
export const sunR = b => 46 * (300 / 46) ** (prog(b, 14, 16) ** 2.6)
/** voiced: the spoken sentence came before; it still lies there when the drop lands and runs into it. */
export function shot(t, voiced = false) {
  const p = take(t, voiced), v = t - BEAT + HIT; if (!voiced || v > HIT + .72) return p
  // the eye of the three seconds before still holds the whole sentence when the drop lands, and only then goes over to the drop
  const c = eyeOf(v), k = ease.inOut(prog(v, HIT + .26, HIT + .72)), E = c.eye.map((a, i) => lerp(a, p.cam.eye[i], k)), L = c.look.map((a, i) => lerp(a, p.lookAt[i], k)), far = Math.hypot(...E.map((a, i) => a - lerp([-2.2, 2.2, 0][i], p.ball[i], k)))
  p.cam = sea.camera({ eye: E, look: L, roll: c.roll * (1 - k), f: sea.FOCAL }); p.dof = [lerp(far, p.dof[0], k), lerp(7, p.dof[1], k), lerp(18, p.dof[2], k)]; p.rough = lerp(.36, p.rough, k); p.lampFall = lerp(.013, p.lampFall, k)
  return p
}
// az, tilt, distance and the place looked at: near the drop; past it down to "I mean,"; the whole question. And when it goes from one to the next.
const EYE = [[-72, 65, 1.16, -.25, .13, 2.31], [-82, 57, 1.95, -.72, .62, 1.92], [-86, 38, 8.1, -1.85, 2.15, 0]], WHEN = [[-1.2, 1.2], [1.05, 2.12]]
export function eyeOf(v) {
  const e = EYE[0].map((a, i) => a + WHEN.reduce((s, [x, y], j) => s + (EYE[j + 1][i] - EYE[j][i]) * ease.inOut(prog(v, x, y)), 0)), q = v - HIT
  e[0] += 1.0 * wander(v * .8, 21) + 5 * smooth(prog(v, 1.9, 3.4)); e[1] += .8 * wander(v * .7, 22) + 3 * smooth(prog(v, 1.9, 3.4)); e[2] *= (1 - .06 * smooth(prog(v, 1.9, 3.4))) * (1 - .025 * bump(v - 2.215, .06, 6)) * (1 - .035 * bump(q, .035, 9))
  const az = e[0] * Math.PI / 180, ti = e[1] * Math.PI / 180, look = e.slice(3)
  return { look, eye: [look[0] + e[2] * Math.cos(az) * Math.sin(ti), look[1] + e[2] * Math.sin(az) * Math.sin(ti), look[2] + e[2] * Math.cos(ti)], roll: .014 * wander(v * .6, 23) + .010 * bump(q, .03, 10) * Math.sin(q * 60) }
}
function take(t, voiced) {
  const b = t / BEAT, p = {}
  // ---- the land
  const land = { amp: ease.inOut(prog(b, 8.0, 9.7)) * (1 - smooth(prog(b, 12, 13.5))), time: t * .8, shore: 5, wave: [WAVE, 4.5, START] }
  const curl = b < 11.4 ? 0 : Math.exp(lerp(Math.log(.0045), 0, smooth(prog(b, 11.4, 14)))) * smooth(prog(b, 11.4, 11.8))
  // ---- the camera
  const rise = ease.inOut(prog(b, .85, 2.1)), swoop = prog(b, 6.8, 8.7), sk = ease.inOut(swoop), sd = smooth(prog(b, 6.75, 8.5))
  let tilt = lerp(44, 25, rise) + 5 * smooth(prog(b, 2, 7)), dist = lerp(7.2, 11.9, rise) - .5 * smooth(prog(b, 2, 7)), az = lerp(-72, -90, rise) - 3 * smooth(prog(b, 2, 7))
  for (const [, at] of SAY) dist -= .32 * bump((b - at) * BEAT, .05, 4.5)
  tilt += .5 * wander(t * .9, 3); az += .8 * wander(t * .7, 4)
  const T = tilt * Math.PI / 180, rho0 = dist * Math.sin(T), z0 = dist * Math.cos(T), phi = lerp(az, -180, sk) * Math.PI / 180
  const rho = lerp(rho0, 9.5, sd), go = flown(b); let ex = Math.cos(phi) * rho + go, ey = Math.sin(phi) * rho
  const ground = sea.hillAt(ex - 1, 0, land) * .25 + sea.hillAt(ex + 2, 0, land) * .4 + sea.hillAt(ex + 5, 0, land) * .35
  const top = (.5 + .5 * Math.cos(clamp((b - 10) / 2, -1, 1) * 2 * Math.PI)) ** 1.6 * smooth(prog(b, 9.2, 9.8)) * (1 - smooth(prog(b, 12.2, 13)))
  const above = 1.75 + 2.3 * top + .25 * wander(t * .8, 7) * (1 - curl) + 1.6 * curl + 4.1 * smooth(prog(b, 13.1, 15.1))
  const zf = Math.max(ground + above, sea.hillAt(ex + .5, ey, land) + 1.0); let ez = lerp(z0, zf, sk)
  const sway = sk * (1 - .8 * curl) * (1 - smooth(prog(b, 13.5, 15))) * (sea.lineY(ex + 9) * .55 + .7 * Math.sin(t * 1.1)); ey += sway
  const eye = [ex, ey, ez]
  const foc = sea.FOCAL * lerp(1, .86, smooth(prog(b, 12, 15)))
  // ---- the drop: hangs, falls, lies in the words, runs away along the line, is the sun
  const hit = BEAT, s = t - hit; let R = .17, flat = .62, ball, pull = [0, 0, 1, 0], soft = 0
  const dfar = lerp(1800, 100, smooth(prog(b, 11, 13.4)))
  const px = b < 9 ? lerp(17, 30, smooth(prog(b, 7, 9))) : b < 14 ? lerp(30, 46, smooth(prog(b, 9, 14))) : 46 * (300 / 46) ** (prog(b, 14, 16) ** 2.6)
  const far = prog(b, 6.95, 8.9), ahead = far > 0 ? Math.exp(Math.log(1801) * ease.in(far) ** .62) - 1 : 0
  let neck = null; const e0 = [Math.cos(-72 * Math.PI / 180) * 7.2 * Math.sin(T0), Math.sin(-72 * Math.PI / 180) * 7.2 * Math.sin(T0), 7.2 * Math.cos(T0)], a0 = norm(e0.map(v => -v))
  if (s < 0) { // it hangs right before the lens, swells, the neck breaks, and it falls away from us
    const fall = prog(t, .20, hit) ** 1.9, h0 = e0.map((v, i) => v + a0[i] * 2.0 + [.03, 0, .12][i]); ball = h0.map((v, i) => lerp(v, [0, 0, .1][i], fall)); flat = 1; R = .17 * lerp(.90, 1, smooth(prog(t, 0, .2)))
    const thin = prog(t, 0, .2), gone = prog(t, .2, .36); neck = [lerp(.62, .42, thin) * (1 - .5 * gone), lerp(.17, .02, thin) * (1 - .6 * gone), lerp(4.4, .7, ease.out(gone)), 4.4 + 20 * gone] }
  else {
    const sq = spring(s, 4.2, .30); flat = lerp(.18, .62, sq); R = .17 * lerp(1.55, 1, spring(s, 4.2, .34))
    for (const [, at] of SAY) R *= 1 + .16 * bump((b - at) * BEAT + .11, .11, 9)
    if (voiced) R *= 1 + .42 * smooth(prog(s, .32, .58)) * (1 - smooth(prog(s, .66, .90))) // the drop has drunk the sentence; the first word empties it again
    flat = lerp(flat, 1, smooth(prog(b, 6.7, 7.1)))
    ball = [ahead, 0, 0]; if (b > 9) ball[0] = ex + (b < 11 ? 1800 : px < 46.1 ? dfar : 100 * 46 / px * (1 + 0 * px))
  }
  if (s >= 0) { const lift = smooth(prog(b, 7.9, 9.2)), up = lerp(.42, 2.1, smooth(prog(b, 9.1, 10))) * (1 - smooth(prog(b, 12.3, 14))), d = Math.hypot(ball[0] - ex, (ball[1] - ey) * (1 - lift), ez * (1 - lift)); const Rf = d * Math.sin(Math.atan(px / foc)); R = lerp(R, Rf, smooth(prog(b, 6.8, 7.4))); ball[2] = lerp(R * flat, ez + R * up, lift); if (lift > 0) ball[1] = lerp(0, ey, lift) }
  const look = s < 0 ? [0, 0, .1] : [...ball]
  const slope = (sea.hillAt(ex + 4, 0, land) - sea.hillAt(ex - 2, 0, land)) / 6; if (s >= 0 && b > 7.5) look[2] += Math.hypot(ball[0] - ex, 1) * .22 * slope * (1 - curl)
  const roll = sk * (1 - curl * .5) * (.055 * Math.sin(t * 1.1 + 1.9) + .012 * wander(t * 2.2, 9)) + .10 * Math.sin(Math.PI * swoop)
  const aside = 3.7 * smooth(prog(b, 1, 1.9)) * (1 - ease.inOut(prog(b, 2.5, 3.1))); eye[0] -= aside; look[0] -= aside // "What" lies to the left of its full stop: the whole of it is in the middle, then the drop is again
  p.cam = sea.camera({ eye, look, roll, f: foc }); p.lookAt = look
  if (voiced && s >= 0 && s < .65) p.say = { id: 'saying', now: HIT + .03 + s, since: s, drain: 105 * prog(s, .27, .635) ** 1.9 }
  // ---- light: a lamp from the upper left over the page, then the low light behind the drop
  const day = smooth(prog(b, 6.9, 8.6)), end = smooth(prog(b, 14.6, 15.9))
  p.sun = norm(mix3([-.62, .60, .40], [1, 0, .15], day)); const on = lerp(.70, .50, day) / Math.max(p.sun[2], .12); p.lampCol = mix3([1.03, 1, .93], [1.04, 1, .89], day).map(v => v * on); p.skyCol = mix3([.30, .315, .34], [.345, .385, .455], day)
  p.lampAt = [-2.4, 2.2]; p.lampFall = b < 6.9 ? lerp(.022, .0075, rise) + 1e-5 : .0075 * (1 - smooth(prog(b, 6.9, 7.7))) + 1e-5
  p.haze = mix3([.62, .67, .74], [.9115, .8975, .838], end); p.hazeSun = mix3([1.10, 1.01, .84], [.9115, .8975, .838], end); p.skyUp = 1 - smooth(prog(b, 11.8, 13.2))
  p.fogNear = lerp(26, 0, end); p.fogDen = lerp(lerp(.0105, .016, curl), .22, end ** 3)
  Object.assign(p, land, { curl, curlR: 47 / (2 * Math.PI), twist: .013 * curl, spin: curl * curl * (.35 * smooth(prog(b, 13.5, 16)) * 2 * Math.PI * .5), pulse: [.85 * smooth(prog(b, 13, 14)) * (1 - smooth(prog(b, 15.2, 15.8))), ex - RING * (.25 + 2 * (b - 13) + 1.0 * Math.max(0, b - 14.5) ** 2)], rough: lerp(voiced ? lerp(.72, 1, smooth(prog(b, 6, 7.6))) : 1, .07, day), sheen: 1 - .8 * day, spat: s < 0 ? 0 : ease.out(prog(s, 0, .12)), matte: smooth(prog(b, 14.2, 15.7)), ball: [...ball, R], flat_: flat, pull, soft: 0, veil: smooth(prog(b, 7.3, 8.8)), gloss: 1 - .6 * smooth(prog(b, 13, 15.5)) })
  // ---- the words: the ink runs out of the drop, and back into it before the next one comes
  const said = []; SAY.forEach(([id, at], i) => { const wd = sea.words[id], s = (b - at) * BEAT; if (s < 0) return; const next = i + 1 < SAY.length ? SAY[i + 1][1] : 99; const e = (next - b) * BEAT; if (e < -.05) return
    const out = e < .13 ? ease.in(prog(e, -.03, .13)) : 1; said.push({ id, go: wd.reach * 1.12 * Math.min(ease.out(prog(s, 0, .30)), out), rag: 1.1, wet: 1 - .75 * prog(s, .1, 1.3) }) })
  p.a = said[0]; p.b = said[1]
  // ---- the line that does not stop, the ruled lines, the writing
  p.lineFrom = -.62; p.lineGo = b < 6.7 ? -1000 : lerp(-.62, 0, ease.inOut(prog(b, 6.7, 7))) + (b < 6.95 ? 0 : Math.min(ahead, 1700)); p.lineW = lerp(.028, .055, smooth(prog(b, 7, 8.5)))
  p.ruleGo = b < 6.85 ? -1000 : -14 + 900 * prog(b, 6.85, 9.2) ** 2.2
  p.noteGo = b < 7.3 ? -1000 : -4 + 800 * prog(b, 7.3, 9.6) ** 2
  p.streak = speed(b) / 200; p.fine = b < 7.8
  p.grid = [Math.min(eye[0] - 14, lerp(-60, eye[0] - 14, sk)), 420, 2.4, lerp(60, 34, sk)]; p.spread = lerp(.9, .75, curl)
  // ---- the lens
  const fd = Math.hypot(...eye.map((v, i) => v - (s < 0 ? [0, 0, .1] : ball)[i])); p.dof = b < 7 ? [fd, lerp(30, 20, rise), lerp(30, 14, rise)] : [lerp(fd, 9, smooth(prog(b, 7, 8.2))), lerp(20, 5, smooth(prog(b, 7, 8.2))), lerp(14, 7, smooth(prog(b, 7, 8.2)))]
  if (s < 0) { const zc = Math.hypot(...eye.map((v, i) => v - ball[i])); p.dof = [lerp(zc, fd, prog(t, .42, .62) ** 2), lerp(40, 30, prog(t, .42, .62)), lerp(34, 30, prog(t, .42, .62))]; if (t < .5) p.neck = neck }
  return p
}
