// The wall of handwriting on which `themselves` ends and `lost` begins (beat 32): level rows seen straight from in front, one every ROW units, night behind.
// One place for both, so that the seam fits to the pixel. y counts upward from the middle of the picture (960, 540), x to the right; at the seam 1 unit = 1 unit of the picture.
import { hash2 } from './base.js'
import { hand } from './hand.js'
import { sheet } from './script.js'
export const ROW = 54, K = 2.7                          // K = size of the writing (units of the picture for one unit of the handwriting)
let it
/** The lines in use and their pictures (made once for all scenes): {u, items, w} of lib/script.js; needs lib/hand.js loaded. */
export function notes() { return it ||= sheet(Array.from({ length: 47 }, (_, i) => 'line' + String(i).padStart(2, '0')).filter(n => hand(n).w > 440).slice(0, 32).map(name => ({ name })), { ppu: 6 }) }
/**
 * The lines of row j: [{n: number of the line in notes(), x: its middle, y: its baseline, wide: length in units of the handwriting, light: .75-1.25, off: -.6 to .6, chance}].
 * The nine rows round the middle are laid from a seam outward that jumps from row to row (between words, no gap); no sentence stands twice within eight rows where one sees the wall at beat 32.
 */
const SEAM = [-96, 148, -178, 84, 0, -118, 132, -64, 176], REACH = 110
let rows
export function row(j) {
  if (Math.abs(j) > REACH) return []
  if (!rows) { rows = new Map(); const s = notes(), N = s.w.length, last = new Float64Array(N).fill(-1e3); for (let j = -REACH; j <= REACH; j++) rows.set(j, lay(j, s, N, last)) }
  return rows.get(j)
}
function lay(j, s, N, last) {
  const out = [], y = j * ROW, near = Math.abs(j) < 5
  const go = (seed, from, dir) => { let x = from; for (let i = 0; x * dir < 6000; i++) {
    let n = Math.floor(hash2(seed * 31 + i, 5) * N + (j === 0 ? 3 : 0)) % N; const seen = x * dir < 1150 && (x + dir * 500 * K) * dir > -1150
    if (seen) { let best = n; for (let k = 0; k < N; k++) { const m = (n + k * 7) % N; if (j - last[m] > 8) { best = m; break } if (last[m] < last[best]) best = m } last[n = best] = j }   // the first one that was not there for eight rows
    const wide = s.w[n], cx = x + dir * wide * K / 2
    if (Math.hypot(cx, y) < 5700) out.push({ n, x: cx, y, wide, light: .75 + .5 * hash2(i, seed + 7), off: (hash2(seed, i + 90) - .5) * 1.2, chance: hash2(i + 40, seed) }); x += dir * (wide * K + 60 + (near && i < 1 ? 0 : 90 * hash2(i, seed + 77))) } }
  if (near) { const c = SEAM[j + 4]; go(j + 1000, c + 30, 1); go(j + 2000, c - 30, -1) } else go(j, -6000 - 1300 * hash2(j, 3) + 1, 1)
  return out
}
