// Time, easing, noise. Everything in the film is a function of the time alone: the same t always gives the same picture.
export const W = 1920, H = 1080, BPM = 90, BEAT = 60 / BPM, BAR = 4 * BEAT
export const beat = n => n * BEAT
export const clamp = (x, a = 0, b = 1) => x < a ? a : x > b ? b : x
export const lerp = (a, b, k) => a + (b - a) * k
/** 0 before a, 1 after b, a straight line between them. */
export const prog = (t, a, b) => clamp((t - a) / (b - a))
export const smooth = k => k * k * (3 - 2 * k)
export const ease = {
  in: k => k * k * k, out: k => 1 - (1 - k) ** 3, inOut: k => k < .5 ? 4 * k ** 3 : 1 - (-2 * k + 2) ** 3 / 2,
  outExpo: k => k >= 1 ? 1 : 1 - 2 ** (-10 * k), inExpo: k => k <= 0 ? 0 : 2 ** (10 * k - 10),
  inOutExpo: k => k <= 0 ? 0 : k >= 1 ? 1 : k < .5 ? 2 ** (20 * k - 10) / 2 : (2 - 2 ** (-20 * k + 10)) / 2,
  outBack: (k, s = 1.70158) => 1 + (s + 1) * (k - 1) ** 3 + s * (k - 1) ** 2,
}
/** A spring let go at s = 0 seconds: goes from 0 to 1. f = swings a second, d = damping (1 = no overshoot, .5 = lively). */
export function spring(s, f = 2.2, d = .7) {
  if (s <= 0) return 0
  const w = 2 * Math.PI * f
  if (d >= 1) return 1 - Math.exp(-w * s) * (1 + w * s)
  const wd = w * Math.sqrt(1 - d * d)
  return 1 - Math.exp(-d * w * s) * (Math.cos(wd * s) + d * w / wd * Math.sin(wd * s))
}
export const hash = n => { let x = Math.imul((n | 0) ^ 0x9E3779B9, 0x85EBCA6B); x ^= x >>> 13; x = Math.imul(x, 0xC2B2AE35); x ^= x >>> 16; return (x >>> 0) / 4294967296 }
export const hash2 = (a, b) => hash(Math.imul(a | 0, 374761393) + Math.imul(b | 0, 668265263))
/** Smooth noise -1..1 along x; `seed` picks another curve. */
export function wander(x, seed = 0) { const i = Math.floor(x), f = smooth(x - i); return lerp(hash2(i, seed), hash2(i + 1, seed), f) * 2 - 1 }
export function noise2(x, y, seed = 0) { const i = Math.floor(x), j = Math.floor(y), u = smooth(x - i), v = smooth(y - j), h = (a, b) => hash2(a + b * 7919, seed); return lerp(lerp(h(i, j), h(i + 1, j), u), lerp(h(i, j + 1), h(i + 1, j + 1), u), v) * 2 - 1 }
/** The colours. INK is the ink of the film, PAPER its paper, NIGHT the dark; CLAY is the round of the app's icon: at most once in a picture. */
export const C = { paper: '#F3F2ED', white: '#FBFAF7', ink: '#171412', royal: '#1E3A8F', deep: '#0C1637', night: '#0B0C10', clay: '#C4694A', grey: '#8A8781' }
export const rgb = h => [1, 3, 5].map(i => parseInt(h.slice(i, i + 2), 16) / 255)
export const mixc = (a, b, k) => { const x = rgb(a), y = rgb(b); return `rgb(${x.map((v, i) => Math.round(255 * lerp(v, y[i], k))).join(',')})` }
