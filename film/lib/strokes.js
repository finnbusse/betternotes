// Letters built of a few lines and arcs, each as points, so that a crooked hand-drawn one can snap into the perfect one, and lean, and fall flat.
import { lerp, wander, hash2 } from './base.js'
import { ribbon } from './hand.js'
export const line = (x0, y0, x1, y1) => k => [lerp(x0, x1, k), lerp(y0, y1, k)]
export const arc = (cx, cy, r, a, b, ry = r) => k => { const w = lerp(a, b, k) * Math.PI / 180; return [cx + r * Math.cos(w), cy + ry * Math.sin(w)] }
/** Several pieces one after the other as one stroke (each piece gets the same time). */
export const chain = (...f) => k => { const n = f.length, i = Math.min(n - 1, Math.floor(k * n)); return f[i](k * n - i) }
/**
 * The points of a stroke. p: how much of it is drawn. q: 0 = as a hand drew it (crooked, too long, slightly turned), 1 = exact (more than 1 swings over).
 * seed: which hand; wild: how crooked, in units.
 */
export function points(f, { p = 1, q = 1, seed = 1, wild = 16, n = 56, off = [0, 0, 0], move = null } = {}) {
  const r = [], m = Math.max(2, Math.ceil(n * p)), mid = f(.5), c = Math.cos(off[2] * (1 - q)), s = Math.sin(off[2] * (1 - q))
  for (let i = 0; i <= m; i++) {
    const k = p * i / m, a = f(k), e = 1 - q
    let x = a[0] + e * (wild * wander(k * 1.7 + seed * 7.1, seed) + wild * .16 * wander(k * 6 + seed, seed + 50) + off[0]), y = a[1] + e * (wild * wander(k * 1.6 + seed * 3.7, seed + 9) + wild * .16 * wander(k * 5.5 + seed, seed + 60) + off[1])
    const dx = x - mid[0], dy = y - mid[1]; x = mid[0] + dx * c - dy * s; y = mid[1] + dx * s + dy * c
    const w = 1 + (1 - Math.min(1, q)) * (.16 * wander(k * 4 + seed, seed + 30) - .25 * Math.max(0, 1 - k * 9) * 1 - .3 * Math.max(0, (k - .9) * 10))
    if (move) [x, y] = move(x, y)
    r.push([x, y, w])
  }
  return r
}
export function stroke(g, pts, width, color) { const path = new Path2D(); ribbon(path, pts, width / 2); g.fillStyle = color; g.fill(path) }
