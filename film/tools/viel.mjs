// several sheets out of one browser: node tools/viel.mjs <width> <scenes> 'out@t1,t2,..|a-b*n@cols@w@{"json":1}' ...   (the json lies in window.P while the sheet is drawn; times in BEATS if they begin with b)
import { open } from './shot.mjs'
import fs from 'fs'; import { execFileSync } from 'child_process'
const [px, only, ...jobs] = process.argv.slice(2), o = await open(`w=${px}&only=${only}`); let N = 0, t0 = Date.now()
for (const j of jobs) {
  let [out, ts, cols = '3', w = '640', P = '{}'] = j.split('@'); const B = ts[0] === 'b' ? 2 / 3 : 1; ts = ts.replace(/^b/, ''); const m = ts.match(/^([\d.]+)-([\d.]+)\*(\d+)$/), T = (m ? Array.from({ length: +m[3] }, (_, i) => +m[1] + (m[2] - m[1]) * i / (m[3] - 1)) : ts.split(',').map(Number)).map(x => x * B)
  const dir = fs.mkdtempSync('/tmp/shot-'); await o.page.evaluate(p => { window.P = JSON.parse(p) }, P)
  for (const [i, t] of T.entries()) { N++; fs.writeFileSync(`${dir}/${String(i).padStart(3, '0')}.jpg`, Buffer.from(await o.page.evaluate(t => film.jpeg(t, .96), t), 'base64')) }
  execFileSync('python3', ['-I', '-c', `
import sys,glob
from PIL import Image,ImageDraw
d,out,cols,w,times=sys.argv[1],sys.argv[2],int(sys.argv[3]),int(sys.argv[4]),sys.argv[5].split(',')
f=[Image.open(x) for x in sorted(glob.glob(d+'/*.jpg'))]
if len(f)==1: f[0].save(out); sys.exit()
h=w*9//16; s=Image.new('RGB',(cols*(w+4),((len(f)+cols-1)//cols)*(h+4)),(255,0,90)); q=ImageDraw.Draw(s)
for i,m in enumerate(f):
    x,y=(i%cols)*(w+4),(i//cols)*(h+4); s.paste(m.resize((w,h),Image.LANCZOS),(x,y)); q.text((x+6,y+4),times[i],fill=(255,0,90),font_size=16)
s.save(out)`, dir, `shots/${out}.png`, cols, w, T.map(t => t.toFixed(2) + '=' + (t * 1.5).toFixed(2)).join(',')])
  fs.rmSync(dir, { recursive: true }); console.log(out)
}
console.log(`${N} pictures, ${((Date.now() - t0) / N / 1000).toFixed(2)} s each at ${px}`); await o.close(); process.exit(0)
