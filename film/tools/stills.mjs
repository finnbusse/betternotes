// node tools/stills.mjs <folder> <scenes> <width> <t> [t ...]   single pictures at any moments, one browser, each as <t>.jpg; says how long each took
import { open } from './shot.mjs'; import fs from 'fs'
const [dir, only, w, ...ts] = process.argv.slice(2); fs.mkdirSync(dir, { recursive: true }); const o = await open(`w=${w}&only=${only}`)
for (const t of ts) { const a = Date.now(), b = await o.page.evaluate(t => film.jpeg(t, .95), +t); fs.writeFileSync(`${dir}/${t}.jpg`, Buffer.from(b, 'base64')); console.log(t, Date.now() - a, 'ms') }
await o.close()
