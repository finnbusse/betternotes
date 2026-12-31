// The picture on the tablet at a moment: a frame of the real app if data/app/<name> is there, else a drawn stand-in (only for working).
import { clip } from './footage.js'
let used = []                                     // the clips of scenes that take turns: only the last two keep their pictures (each picture is 16 MB)
/** turns: true = this clip shares one texture ('app') with the others that say so, and lets go of its pictures when two others have come after it. */
/** standIn(canvas, state) draws the page for a state (numbers); at(f, state) gives { image, key, slot } for device(). */
export async function appClip(name, standIn, { turns = false } = {}) {
  const slot = turns ? 'app' : name
  let c = null; for (const n of [name, name + '-try']) if (!c) c = await clip(n).catch(() => null)   // the small trial version as long as the good one is not there
  if (!c || c.name.endsWith('-try')) console.log(`! ${name}: ${c ? 'only the small trial clip' : 'NO CLIP, a drawn stand-in is shown'}`)
  let canvas, was, last; const r = c ? c.fps / 60 : 1                                                    // frames are always counted at 60 a second
  return {
    real: !!c, aspect: c ? c.w / c.h : 1.6, clip: c,
    /** Load what is needed round frame f (in the scene's prepare). */
    async need(f) { f *= r; if (c && turns && used[0] !== c) { used = [c, ...used.filter(x => x !== c)]; for (const x of used.splice(2)) x.clear() } if (c) for (const i of new Set([f - 1, f, f + 1].map(x => Math.max(0, Math.min(c.n - 1, Math.round(x)))))) await c.load(i) },
    at(f, state) {
      f *= r
      if (c) { for (const d of [0, -1, 1, -2, 2]) { const b = c.at(f + d); if (b) { last = b; return { image: b, key: name + '/' + Math.max(0, Math.min(c.n - 1, Math.round(f + d))), slot } } } throw Error(`${name}: frame ${f} is not loaded`) }
      const key = state.map(x => Math.round(x * 400) / 400).join(' '); if (!canvas || was !== key) { canvas = standIn(canvas, ...state); was = key } return { image: canvas, key: name + key, slot }
    },
  }
}
