// The pages of the real app as pictures of paper (data/app/pages, until they are there data/leaves), for things made of many pages.
import { image } from './footage.js'
import { SPINES } from './pages.js'
import { rgb } from './base.js'
const colour = { art: 9, astronomy: 6, biology: 3, chemistry: 4, dream: 7, english: 6, geography: 5, geometry: 1, history: 0, ideas: 1, maths: 0, mountain: 9, music: 7, philosophy: 4, physics: 5, travel: 2, waves: 5 }
let kept
/** [{ name, image, spine: '#...' (the colour of its notebook) }] */
export const leaves = () => kept ||= (async () => {
  let list, dir = 'data/app/pages/'
  try { const r = await fetch(dir + 'index.json'); if (!r.ok) throw 0; list = await r.json(); if (!Array.isArray(list)) list = Object.keys(list) } catch { dir = 'data/leaves/'; list = await (await fetch(dir + 'index.json')).json() }
  const skip = ['geometry_rough', 'write_line']
  return Promise.all(list.filter(n => !skip.includes(n)).map(async (name, i) => ({ name, image: await image(dir + name + '.jpg'), spine: SPINES[colour[name] ?? i % 10] })))
})()
/** The page drawn on w x h pixels with its lines a little stronger, as one needs it from afar. */
export function strong(img, w, h, by = .8, dark = false) { const c = document.createElement('canvas'); c.width = w; c.height = h; const g = c.getContext('2d'); g.imageSmoothingQuality = 'high'; g.drawImage(img, 0, 0, w, h); if (by > 0) { g.globalCompositeOperation = dark ? 'lighten' : 'darken'; for (const [x, y] of [[by, 0], [-by, 0], [0, by], [0, -by]]) g.drawImage(img, x, y, w, h) } return c }
