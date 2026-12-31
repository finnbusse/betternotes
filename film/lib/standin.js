// Only until the pictures of the real app are there: a white page with rules and his handwriting. Must not be in the finished film.
import { drawHand } from './hand.js'
const EDITOR = await createImageBitmap(await (await fetch('data/standin_editor.png')).blob())
/** now: how much of the last line is written (0..1). y0: where the notes begin; grid: squared paper. */
export function standIn(c, lines = 9, now = 1, extra = null, { grid = false, y0 = 330 } = {}) {
  c ||= document.createElement('canvas'); if (c.width !== 2560) { c.width = 2560; c.height = 1600 } const g = c.getContext('2d')
  g.drawImage(EDITOR, 0, 0); g.fillStyle = '#FFFFFF'; g.fillRect(24, 184, 2512, 1416)
  g.strokeStyle = grid ? '#ECECEA' : '#DCDCDA'; g.lineWidth = 2; const d = grid ? 60 : 107.6
  for (let y = grid ? 214 : 507 - 2 * 107.6; y < 1600; y += d) { g.beginPath(); g.moveTo(24, y); g.lineTo(2536, y); g.stroke() }
  if (grid) for (let x = 54; x < 2536; x += d) { g.beginPath(); g.moveTo(x, 184); g.lineTo(x, 1600); g.stroke() }
  for (let i = 0; i < lines; i++) drawHand(g, 'line' + String(5 + i).padStart(2, '0'), { x: 260, y: 507 - 107.6 + i * 107.6, scale: 4.6, color: '#1b1b1b', width: 1.3, p: i === lines - 1 ? now : 1 })
  extra?.(g); g.drawImage(EDITOR, 520, 1440, 1520, 140, 520, 1440, 1520, 140); return c
}
import { points, line, stroke } from './strokes.js'
/** A triangle, rough (q 0) or exact (q 1), its top corner pulled by (dx, dy); show: how much of the labels is there. */
export const TRI = { a: [1460, 1120], b: [1810, 520], c: [2160, 1120] }
export function standInTriangle(c, p, q, dx, dy, show) {
  return standIn(c, 0, 1, g => {
    const { a, b, c: d } = TRI, t = [b[0] + dx, b[1] + dy], col = '#1b1b1b'
    ;[[a, t], [t, d], [d, a]].forEach(([u, v], i) => { const k = Math.max(0, Math.min(1, p * 3 - i)); if (k > 0) stroke(g, points(line(u[0], u[1], v[0], v[1]), { p: k, q, seed: 5 + i, wild: 34, off: [16 - i * 14, 18, .06] }), 15, col) })
    if (show > 0) { g.globalAlpha = show; g.fillStyle = '#1E3A8F'; g.font = '44px sans'; g.textAlign = 'center'; const len = (u, v) => (Math.hypot(u[0] - v[0], u[1] - v[1]) / 100).toFixed(1).replace('.', ',') + ' cm'
      g.fillText(len(a, t), (a[0] + t[0]) / 2 - 110, (a[1] + t[1]) / 2); g.fillText(len(t, d), (t[0] + d[0]) / 2 + 110, (t[1] + d[1]) / 2); g.fillText(len(a, d), (a[0] + d[0]) / 2, a[1] + 70)
      g.fillStyle = '#fff'; g.strokeStyle = '#1E3A8F'; g.lineWidth = 6; for (const o of [a, t, d]) { g.beginPath(); g.arc(o[0], o[1], 20, 0, 7); g.fill(); g.stroke() } g.globalAlpha = 1 }
  }, { grid: true })
}
/** y = a sin(x) with its axes in a frame on the page; grow 0..1 out of the origin. */
export const GRAPH = { o: [1420, 900], u: 130, box: [330, 420, 2330, 1450] }
export function standInGraph(c, a, grow, eq) {
  return standIn(c, 0, 1, g => {
    const { o, u, box: [x0, y0, x1, y1] } = GRAPH
    drawHand(g, 'm_yasin', { x: 330, y: 350, scale: 7, color: '#1b1b1b', width: 1.3, p: eq })
    if (grow <= 0) return
    g.save(); g.beginPath(); g.rect(x0, y0, x1 - x0, y1 - y0); g.clip(); g.fillStyle = '#fff'; g.fillRect(x0, y0, x1 - x0, y1 - y0); g.strokeStyle = '#E4E7EC'; g.lineWidth = 2; for (let k = -12; k < 12; k++) { g.beginPath(); g.moveTo(o[0] + k * u, y0); g.lineTo(o[0] + k * u, y1); g.moveTo(x0, o[1] + k * u); g.lineTo(x1, o[1] + k * u); g.stroke() }
    g.strokeStyle = '#55524d'; g.lineWidth = 4; g.beginPath(); g.moveTo(x0, o[1]); g.lineTo(x1, o[1]); g.moveTo(o[0], y0); g.lineTo(o[0], y1); g.stroke()
    g.strokeStyle = '#2F55D4'; g.lineWidth = 11; g.lineJoin = 'round'; g.beginPath(); for (let x = Math.max(x0, o[0] - grow * 1500); x <= Math.min(x1, o[0] + grow * 1500); x += 6) g.lineTo(x, o[1] - a * u * Math.sin((x - o[0]) / u)); g.stroke(); g.restore()
    g.strokeStyle = '#D5D2CC'; g.lineWidth = 8; g.beginPath(); g.moveTo(1500, 340); g.lineTo(2300, 340); g.stroke(); g.fillStyle = '#2F55D4'; g.beginPath(); g.arc(1500 + 800 * (a + 1) / 4, 340, 30, 0, 7); g.fill()
  }, { grid: true })
}
