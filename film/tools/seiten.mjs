// node tools/seiten.mjs <out.png>   all pages of lib/pages.js on one sheet
import { open } from './shot.mjs'; import fs from 'fs'
const o = await open('w=960&only=none'); const b = await o.page.evaluate(async () => { const { PAGES, drawPage } = await import('./lib/pages.js'); const n = PAGES.length, cols = 7, s = .48, c = document.createElement('canvas'); c.width = cols * 300; c.height = Math.ceil(n / cols) * 420; const g = c.getContext('2d'); g.fillStyle = '#666'; g.fillRect(0, 0, c.width, c.height); PAGES.forEach((p, i) => { g.save(); g.translate((i % cols) * 300 + 7, Math.floor(i / cols) * 420 + 7); g.scale(s, s); drawPage(g, p); g.restore() }); return c.toDataURL('image/png').split(',')[1] })
fs.writeFileSync(process.argv[2], Buffer.from(b, 'base64')); await o.close()
