// The handwriting of the owner: real strokes, written in their order. Names: data/hand.json.
import { clamp, hash2 } from './base.js'
let data = {}
export async function loadHand() {
  data = await (await fetch('data/hand.json')).json()
  for (const h of Object.values(data)) {
    let total = 0; h.parts = []
    let last = null
    for (const s of h.strokes) {
      const n = s.length / 2, len = new Float32Array(n), wid = new Float32Array(n); let l = 0
      for (let i = 1; i < n; i++) { l += Math.hypot(s[2 * i] - s[2 * i - 2], s[2 * i + 1] - s[2 * i - 1]); len[i] = l }
      if (last) total += .35 * Math.hypot(s[0] - last[0], s[1] - last[1]) + 1.2     // the way through the air
      // heavier on the way down, lighter on the way up, thinner where the pen lands and lifts
      for (let i = 0; i < n; i++) { const a = Math.max(0, i - 2), b = Math.min(n - 1, i + 2), dx = s[2 * b] - s[2 * a], dy = s[2 * b + 1] - s[2 * a + 1], d = Math.hypot(dx, dy) || 1; wid[i] = 1 + .22 * dy / d }
      for (let pass = 0; pass < 3; pass++) for (let i = 1; i < n - 1; i++) wid[i] = (wid[i - 1] + 2 * wid[i] + wid[i + 1]) / 4
      for (let i = 0; i < n; i++) { const e = Math.min(len[i], l - len[i]); wid[i] *= .62 + .38 * clamp(e / 2.2) }
      h.parts.push({ s, n, len, wid, l: Math.max(l, .8), from: total }); total += Math.max(l, .8); last = [s[2 * n - 2], s[2 * n - 1]]
    }
    h.total = total
  }
}
export const hand = name => data[name]
/** Where the pen is after the part p (0..1) of the writing, in the units of the data: {x, y, down}. */
export function tipOf(name, p) {
  const h = data[name], at = clamp(p) * h.total; let prev = null
  for (const q of h.parts) {
    if (at < q.from) { if (!prev) return { x: q.s[0], y: q.s[1], down: false }; const a = prev.s, k = clamp((at - prev.from - prev.l) / (q.from - prev.from - prev.l)); return { x: a[2 * prev.n - 2] + (q.s[0] - a[2 * prev.n - 2]) * k, y: a[2 * prev.n - 1] + (q.s[1] - a[2 * prev.n - 1]) * k, down: false } }
    if (at <= q.from + q.l) { const d = at - q.from; let i = 1; while (i < q.n - 1 && q.len[i] < d) i++; const a = q.len[i - 1], k = q.len[i] > a ? clamp((d - a) / (q.len[i] - a)) : 1; return { x: q.s[2 * i - 2] + (q.s[2 * i] - q.s[2 * i - 2]) * k, y: q.s[2 * i - 1] + (q.s[2 * i + 1] - q.s[2 * i - 1]) * k, down: true } }
    prev = q
  }
  return { x: prev.s[2 * prev.n - 2], y: prev.s[2 * prev.n - 1], down: false }
}
/**
 * Writes `name` up to the part p. x, y: left end of the writing line (align 'center': its middle). scale: 1 = as in the PDF (letters about 8 high).
 * width: of the line in the data's units (1.5 = fineliner). move(x, y) may bend every point (data units) before it is placed.
 */
export function drawHand(g, name, { x = 0, y = 0, scale = 6, align = 'left', color = '#171412', width = 1.45, p = 1, from = 0, a = 1, move = null } = {}) {
  const h = data[name], end = clamp(p) * h.total, start = clamp(from) * h.total
  g.save(); g.globalAlpha *= a; g.translate(x, y); g.scale(scale, scale); if (align === 'center') g.translate(-h.w / 2, 0)
  g.fillStyle = color; const path = new Path2D()
  for (const q of h.parts) {
    if (q.from >= end || q.from + q.l <= start) continue
    const s = q.s, lim = Math.min(q.l, end - q.from), low = Math.max(0, start - q.from), pts = []
    for (let i = 0; i < q.n; i++) {
      if (q.len[i] < low) continue
      if (q.len[i] <= lim) { pts.push([s[2 * i], s[2 * i + 1], q.wid[i]]); continue }
      if (i > 0) { const k = clamp((lim - q.len[i - 1]) / (q.len[i] - q.len[i - 1])); pts.push([s[2 * i - 2] + (s[2 * i] - s[2 * i - 2]) * k, s[2 * i - 1] + (s[2 * i + 1] - s[2 * i - 1]) * k, q.wid[i]]) }
      break
    }
    if (move) for (const o of pts) { const m = move(o[0], o[1]); o[0] = m[0]; o[1] = m[1]; if (m[2] != null) o[2] *= m[2] }
    ribbon(path, pts, width / 2)
  }
  g.fill(path); g.restore()
}
/** A line with a width of its own at every point [x, y, w], with round ends, added to a path (nonzero winding). */
export function ribbon(path, pts, half) {
  const n = pts.length; if (!n) return
  const dot = (o) => { path.moveTo(o[0] + half * o[2], o[1]); path.arc(o[0], o[1], half * o[2], 0, 7) }
  if (n < 2) return dot(pts[0])
  const L = [], R = []
  for (let i = 0; i < n; i++) {
    const a = pts[Math.max(0, i - 1)], b = pts[Math.min(n - 1, i + 1)]; let dx = b[0] - a[0], dy = b[1] - a[1]; const d = Math.hypot(dx, dy) || 1; dx /= d; dy /= d
    const r = half * pts[i][2]; L.push([pts[i][0] - dy * r, pts[i][1] + dx * r]); R.push([pts[i][0] + dy * r, pts[i][1] - dx * r])
  }
  // quads one by one and a round at every point: no holes where a line crosses itself or turns sharply
  for (let i = 1; i < n; i++) { const q = [L[i - 1], L[i], R[i], R[i - 1]]; path.moveTo(q[0][0], q[0][1]); for (let k = 1; k < 4; k++) path.lineTo(q[k][0], q[k][1]); path.closePath() }
  for (let i = 0; i < n; i++) { const a = pts[Math.max(0, i - 1)], o = pts[i], b = pts[Math.min(n - 1, i + 1)]; const c = (o[0] - a[0]) * (b[0] - o[0]) + (o[1] - a[1]) * (b[1] - o[1]), l = Math.hypot(o[0] - a[0], o[1] - a[1]) * Math.hypot(b[0] - o[0], b[1] - o[1]); if (i === 0 || i === n - 1 || c < .985 * l) { path.moveTo(o[0] + half * o[2], o[1]); path.arc(o[0], o[1], half * o[2], 0, 2 * Math.PI, true) } }
}
/** A piece of a line as a writing of its own: the strokes a to b (b included) of `name`, from now on known as `as`. E.g. cutHand('line12', 24, 29, 'Write'). */
export function cutHand(name, a, b, as) {
  if (data[as]) return data[as]
  const ps = data[name].parts.slice(a, b + 1), x0 = Math.min(...ps.map(p => { let m = 1e9; for (let i = 0; i < p.n; i++) m = Math.min(m, p.s[2 * i]); return m })), f0 = ps[0].from; let x1 = 0
  const parts = ps.map(p => { const s = Array.from(p.s); for (let i = 0; i < p.n; i++) { s[2 * i] -= x0; x1 = Math.max(x1, s[2 * i]) } return { ...p, s, from: p.from - f0 } }), z = parts[parts.length - 1]
  return data[as] = { w: x1, strokes: parts.map(p => p.s), parts, total: z.from + z.l }
}
