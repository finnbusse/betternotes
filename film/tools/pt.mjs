// node tools/pt.mjs <prefix> <scenes> <width> <t,t,t...>   several single pictures with one browser
import fs from 'fs'; import { open } from './shot.mjs'
const [pre, only, w, ts] = process.argv.slice(2); const o = await open(`w=${w}&only=${only}`)
for (const t of ts.split(',')) { const a = Date.now(); fs.writeFileSync(`${pre}${t}.jpg`, Buffer.from(await o.page.evaluate(t => film.jpeg(t, .95), +t), 'base64')); console.log(t, Date.now() - a) }
await o.close()
