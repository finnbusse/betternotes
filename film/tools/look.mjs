// node tools/look.mjs <out.png> <scene> <t,t,t…|from:to:count> [cols 3] [width 640] [drawn at 960] [fast]   like shot.mjs, but times by hand, and `fast` leaves the open shutter out
import { open } from './shot.mjs'; import fs from 'fs'; import { execFileSync } from 'child_process'
const [out, only, ts, cols = '3', w = '640', size = '960', fast] = process.argv.slice(2)
const times = ts.includes(':') ? (([a, z, n]) => Array.from({ length: n }, (_, i) => a + (z - a) * i / Math.max(1, n - 1)))(ts.split(':').map(Number)) : ts.split(',').map(Number)
const o = await open(`w=${size}&only=${only}`), dir = fs.mkdtempSync('/tmp/look-'); if (fast) await o.page.evaluate(() => { film.fast = true })
const t0 = Date.now(); for (let i = 0; i < times.length; i++) fs.writeFileSync(`${dir}/${String(i).padStart(3, '0')}.jpg`, Buffer.from(await o.page.evaluate(t => film.jpeg(t, .96), times[i]), 'base64'))
await o.close(); console.log(`${times.length} pictures, ${((Date.now() - t0) / times.length / 1000).toFixed(2)} s each`)
execFileSync('python3', ['-I', '-c', `
import sys,glob
from PIL import Image,ImageDraw
d,out,cols,w,times=sys.argv[1],sys.argv[2],int(sys.argv[3]),int(sys.argv[4]),sys.argv[5].split(',')
f=[Image.open(x) for x in sorted(glob.glob(d+'/*.jpg'))]
if len(f)==1: f[0].save(out); sys.exit()
h=w*9//16; s=Image.new('RGB',(cols*(w+4),((len(f)+cols-1)//cols)*(h+4)),(255,0,90)); q=ImageDraw.Draw(s)
for i,m in enumerate(f):
    x,y=(i%cols)*(w+4),(i//cols)*(h+4); s.paste(m.resize((w,h),Image.LANCZOS),(x,y)); q.text((x+6,y+4),times[i],fill=(255,0,90),font_size=16)
s.save(out)`, dir, out, cols, w, times.map(x => x.toFixed(3)).join(',')])
fs.rmSync(dir, { recursive: true })
