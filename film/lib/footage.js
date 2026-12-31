// Pictures of the real app, taken frame by frame: data/app/<name>/000.jpg ... with data/app/<name>/clip.json {n, fps, w, h}.
const clips = new Map()
/** A clip: {n, fps, w, h, at(i)}. Load what a moment needs in the scene's async prepare(t): await clip.load(i); then draw clip.at(i). */
export async function clip(name) {
  let c = clips.get(name); if (c) return c
  const info = await (await fetch(`data/app/${name}/clip.json`)).json(), held = new Map()
  c = { ...info, name,
    async load(i) { i = Math.max(0, Math.min(info.n - 1, Math.round(i))); if (held.has(i)) { const b = held.get(i); held.delete(i); held.set(i, b); return b } const b = await createImageBitmap(await (await fetch(`data/app/${name}/${String(i).padStart(3, '0')}.jpg`)).blob()); held.set(i, b); if (held.size > 6) { const k = held.keys().next().value; held.get(k).close(); held.delete(k) } return b },
    /** Lets go of the pictures it holds (they are loaded again when needed). */
    clear() { for (const b of held.values()) b.close(); held.clear() },
    at(i) { return held.get(Math.max(0, Math.min(info.n - 1, Math.round(i)))) } }
  clips.set(name, c); return c
}
export const image = async url => createImageBitmap(await (await fetch(url)).blob())
