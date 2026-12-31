// node tools/shot.mjs <out.png> <scene,scene|all> <from s> <to s> [count 12] [cols 4] [width of one 480] [size of the picture that is drawn 960]
// Draws `count` moments between two times and lays them on one sheet, each with its second. With count 1: one picture in full size (1920).
import { createRequire } from 'module'; const { chromium } = createRequire(import.meta.url)('playwright'); import http from 'http'; import fs from 'fs'; import path from 'path'; import { fileURLToPath } from 'url'; import { execFileSync } from 'child_process'
const root = path.dirname(path.dirname(fileURLToPath(import.meta.url)))
// At most two browsers at a time (tools/slots says how many) over all who work here, or memory runs out.
async function slot() { const base = '/tmp/bn-film-slots'; fs.mkdirSync(base, { recursive: true }); for (;;) { for (let i = 1; i <= +fs.readFileSync(path.join(root, 'tools/slots'), 'utf8'); i++) { const f = `${base}/${i}`; try { fs.writeFileSync(f, String(process.pid), { flag: 'wx' }); process.on('exit', () => { try { if (fs.readFileSync(f, 'utf8') === String(process.pid)) fs.unlinkSync(f) } catch {} }); return } catch { try { const p = +fs.readFileSync(f, 'utf8'); if (p) { try { process.kill(p, 0) } catch { fs.unlinkSync(f) } } } catch {} } } await new Promise(r => setTimeout(r, 1000 + Math.random() * 1000)) } }
let has
export async function open(q) {
  await (has ||= slot())
  const types = { '.js': 'text/javascript', '.html': 'text/html', '.json': 'application/json', '.ttf': 'font/ttf', '.png': 'image/png', '.jpg': 'image/jpeg', '.webp': 'image/webp' }
  const srv = http.createServer((r, a) => { const f = path.join(root, decodeURIComponent(r.url.split('?')[0]).replace(/\/$/, '/index.html')); fs.readFile(f, (e, b) => { if (e) { a.writeHead(404); a.end() } else { a.writeHead(200, { 'content-type': types[path.extname(f)] || 'application/octet-stream' }); a.end(b) } }) }).listen(0)
  await new Promise(r => srv.once('listening', r))
  const b = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', '--js-flags=--max-old-space-size=3000'] }), p = await b.newPage()
  p.on('console', m => { if ((m.type() === 'error' || m.type() === 'warning' || m.text().startsWith('!')) && !m.text().includes('GPU stall')) console.log(m.type() + ': ' + m.text().slice(0, 1500)) }); p.on('pageerror', e => console.log('page error: ' + e.message.slice(0, 1500)))
  await p.goto(`http://localhost:${srv.address().port}/index.html?${q}`); const ids = await p.evaluate(() => film.ready)
  return { page: p, ids, close: async () => { await b.close(); srv.close() } }
}
if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const [out, only, a, z, count = '12', cols = '4', w = '480', size] = process.argv.slice(2), n = +count, px = n === 1 ? 1920 : +(size || 960)
  const o = await open(`w=${px}` + (only === 'all' ? '' : `&only=${only}`)), dir = fs.mkdtempSync('/tmp/shot-'), t0 = Date.now(), times = []
  for (let i = 0; i < n; i++) { const t = n === 1 ? +a : +a + (+z - +a) * i / (n - 1); times.push(t.toFixed(2)); fs.writeFileSync(`${dir}/${String(i).padStart(3, '0')}.jpg`, Buffer.from(await o.page.evaluate(t => film.jpeg(t, .96), t), 'base64')) }
  await o.close(); console.log(`${n} pictures, ${((Date.now() - t0) / n / 1000).toFixed(2)} s each at ${px}`)
  execFileSync('python3', ['-I', '-c', `
import sys,glob
from PIL import Image,ImageDraw
d,out,cols,w,times=sys.argv[1],sys.argv[2],int(sys.argv[3]),int(sys.argv[4]),sys.argv[5].split(',')
f=[Image.open(x) for x in sorted(glob.glob(d+'/*.jpg'))]
if len(f)==1: f[0].save(out); sys.exit()
h=w*9//16; s=Image.new('RGB',(cols*(w+4),((len(f)+cols-1)//cols)*(h+4)),(255,0,90)); q=ImageDraw.Draw(s)
for i,m in enumerate(f):
    x,y=(i%cols)*(w+4),(i//cols)*(h+4); s.paste(m.resize((w,h),Image.LANCZOS),(x,y)); q.text((x+6,y+4),times[i],fill=(255,0,90),font_size=16)
s.save(out)`, dir, out, cols, w, times.join(',')])
  fs.rmSync(dir, { recursive: true })
}
