import * as gl from './lib/gl.js'
import * as look from './lib/look.js'
import { loadFonts } from './lib/type.js'
import { loadHand } from './lib/hand.js'
import { W, H, beat, clamp } from './lib/base.js'
import plan from './plan.js'
const q = new URLSearchParams(location.search), size = +(q.get('w') || 1920), only = q.get('only')?.split(',')
const make = (w, h) => { const c = document.createElement('canvas'); c.width = w; c.height = h; return c }
const pic = make(size, size * H / W), out = document.getElementById('out'), soft = make(240, 135), sum = make(pic.width, pic.height)
out.width = pic.width; out.height = pic.height
const g = pic.getContext('2d', { willReadFrequently: false }), og = out.getContext('2d'), sg = soft.getContext('2d'), ag = sum.getContext('2d')
gl.init()
const film = { W, H, look: {}, canvas: make, scenes: [] }
window.film = film
/** Paints the moment t. blur = how many moments of an open shutter (half a frame at 60 a second, or `film.shutter` seconds) are laid over each other. */
function paint(t) {
  film.look = { grain: .045, vignette: .22, bloom: .3, fringe: 1, warm: 0, fade: 0, to: [0, 0, 0] }
  g.setTransform(1, 0, 0, 1, 0, 0); g.globalAlpha = 1; g.globalCompositeOperation = 'source-over'; g.filter = 'none'; g.fillStyle = '#000'; g.fillRect(0, 0, pic.width, pic.height)
  g.setTransform(size / W, 0, 0, size / W, 0, 0)
  for (const s of film.scenes) if (t >= s.from && t < s.to) { g.save(); s.draw(g, t, film); g.restore() }
}
film.frame = async (t, shot) => {
  for (const s of film.scenes) if (s.prepare && t >= s.from - .03 && t < s.to + .03) await s.prepare(t, film)
  const s = film.scenes.findLast(s => t >= s.from && t < s.to), n = s?.blur ? Math.max(1, s.blur(t) | 0) : 1
  if (n > 1 && !film.fast) { // never beyond the cut: the neighbour would shine through
    const open = (s.shutter || 1 / 90); for (let i = 0; i < n; i++) { paint(Math.min(s.to - 1e-4, Math.max(s.from, t + open * (i / n - .5)))); ag.globalAlpha = 1 / (i + 1); ag.drawImage(pic, 0, 0) } g.setTransform(1, 0, 0, 1, 0, 0); g.drawImage(sum, 0, 0) } else paint(t)
  sg.clearRect(0, 0, 240, 135); sg.filter = 'blur(5px)'; sg.drawImage(pic, 0, 0, 240, 135)
  look.finish(og, pic, soft, film.look, t, shot)
}
film.jpeg = async (t, quality = .95, shot) => { await film.frame(t, shot); const b = await new Promise(r => out.toBlob(r, 'image/jpeg', quality)); const a = new Uint8Array(await b.arrayBuffer()); let s = ''; for (let i = 0; i < a.length; i += 32768) s += String.fromCharCode(...a.subarray(i, i + 32768)); return btoa(s) }
film.ready = (async () => {
  await Promise.all([loadFonts(), loadHand()])
  for (const [file, from, to] of plan) {
    if (only && !only.includes(file)) continue
    try { const s = (await import(`./scenes/${file}.js`)).default; const scene = { ...s, id: file, from: beat(from), to: beat(to) }; if (s.load) await s.load(film, scene); film.scenes.push(scene) }
    catch (e) { console.error(`scene ${file}: ${e.message}`); if (only) throw e }
  }
  return film.scenes.map(s => s.id)
})()
// To watch it in a window: ?play=12 plays from second 12.
if (q.has('play')) film.ready.then(() => { const a = performance.now(), t0 = +q.get('play'); const f = async () => { await film.frame(t0 + (performance.now() - a) / 1000); requestAnimationFrame(f) }; f() })
