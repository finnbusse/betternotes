// The trace of fast type on a picture that stands still: many exposures of the type only (the scene itself is drawn once). smear(g, n, open, draw): draw(c, dt) paints the type as it is at
// t + dt on the canvas c (same units as g); dt runs over the open shutter, `open` seconds long. n = 1 paints straight onto g.
const kept = new Map()
export function smear(g, n, open, draw, slot = 'a') {
  if (n < 2) return draw(g, 0)
  const w = g.canvas.width, h = g.canvas.height; let k = kept.get(slot); if (!k || k.sum.width !== w || k.sum.height !== h) { const make = () => { const c = document.createElement('canvas'); c.width = w; c.height = h; return c }; k = { sum: make(), one: make() }; kept.set(slot, k) }
  const s = k.sum.getContext('2d', { colorType: 'float16' }), o = k.one.getContext('2d'); s.setTransform(1, 0, 0, 1, 0, 0); s.globalCompositeOperation = 'source-over'; s.clearRect(0, 0, w, h)
  // each exposure by itself, then added with its share of the time: premultiplied sums are the true mean
  for (let i = 0; i < n; i++) { o.setTransform(1, 0, 0, 1, 0, 0); o.clearRect(0, 0, w, h); o.setTransform(g.getTransform()); o.save(); draw(o, open * ((i + .5) / n - .5)); o.restore(); s.globalCompositeOperation = 'lighter'; s.globalAlpha = 1 / n; s.drawImage(k.one, 0, 0) }
  g.save(); g.setTransform(1, 0, 0, 1, 0, 0); g.drawImage(k.sum, 0, 0); g.restore()
}
