// CLOCK=<zeit.json with beats: [s of beat 0, 1, 2 ...]>: the film's clock follows the true beats of the music (frames are counted in the time of the music)
// node tools/render.mjs <out folder> <from s> <to s> [fps 60] [width 1920] [helpers 2] [scenes|all]   one JPEG a frame, %05d counted from second 0 of the film; frames that are there are kept
import fs from 'fs'; import { open } from './shot.mjs'
const [out, a, z, fps = '60', w = '1920', helpers = '2', only = 'all'] = process.argv.slice(2), first = Math.round(a * fps), last = Math.round(z * fps); fs.mkdirSync(out, { recursive: true })
const clock = process.env.CLOCK ? JSON.parse(fs.readFileSync(process.env.CLOCK)) : {}, beats = clock.beats || null
// time of the music -> time of the film (90 beats a minute): through the beats, smooth between them (monotone cubic), so that nothing jerks on a beat
// or {map: [[from s, to s, first film beat, last film beat] ...]}: pieces of the film, each at its own even speed, with jumps between them
const film_t = clock.map ? t => { const m = clock.map.find(m => t < m[1] - 1e-6) || clock.map.at(-1); return (m[2] + (t - m[0]) / (m[1] - m[0]) * (m[3] - m[2])) * 2 / 3 } : !beats ? t => t : (() => {
  const n = beats.length, d = beats.slice(1).map((b, i) => 1 / (b - beats[i])), m = beats.map((_, i) => i === 0 ? d[0] : i === n - 1 ? d[n - 2] : 2 * d[i - 1] * d[i] / (d[i - 1] + d[i]))
  return t => {
    if (t <= beats[0]) return Math.max(0, (t - beats[0]) * m[0] * 2 / 3)
    if (t >= beats[n - 1]) return (n - 1 + (t - beats[n - 1]) * m[n - 1]) * 2 / 3
    let i = 0; while (beats[i + 1] <= t) i++
    const h = beats[i + 1] - beats[i], u = (t - beats[i]) / h
    return (i + u * u * (3 - 2 * u) + h * (m[i] * u * (1 - u) ** 2 - m[i + 1] * u * u * (1 - u))) * 2 / 3
  }
})()
let next = first, done = 0; const t0 = Date.now(), name = i => `${out}/${String(i).padStart(5, '0')}.jpg`
await Promise.all(Array.from({ length: +helpers }, async () => {
  const o = await open(`w=${w}` + (only === 'all' ? '' : `&only=${only}`))
  while (next < last) { const i = next++; if (fs.existsSync(name(i))) continue; const b = await o.page.evaluate(([t, n]) => film.jpeg(t, .97, n), [film_t(i / fps), Math.floor(i / fps * 30 + .01)]); fs.writeFileSync(name(i) + '.part', Buffer.from(b, 'base64')); fs.renameSync(name(i) + '.part', name(i)); if (++done % (process.env.EVERY || 60) == 0) console.log(`${done}/${last - first} ${((Date.now() - t0) / done / 1000).toFixed(2)} s a frame`) }
  await o.close()
}))
console.log('done', done)
