// node tools/job.mjs <folder> <scenes> <group> [group ...]   several looks with one wait for a slot. group = <width>:<t,t,t> or <width>:<from>-<to>/<count>
// writes <folder>/<width>_<t>.jpg and for ranges a sheet <folder>/<width>_<from>-<to>.png (4 columns)
import { open } from './shot.mjs'; import fs from 'fs'; import { execFileSync } from 'child_process'
const [dir, only, ...groups] = process.argv.slice(2); fs.mkdirSync(dir, { recursive: true })
for (const gr of groups) {
  const [w, what] = gr.split(':'), m = what.match(/^([\d.]+)-([\d.]+)\/(\d+)$/), ts = m ? Array.from({ length: +m[3] }, (_, i) => +(+m[1] + (m[2] - m[1]) * i / (m[3] - 1)).toFixed(3)) : what.split(',').map(Number)
  const o = await open(`w=${w}&only=${only}`), a = Date.now(), files = []
  for (const t of ts) { const f = `${dir}/${w}_${t}.jpg`; fs.writeFileSync(f, Buffer.from(await o.page.evaluate(t => film.jpeg(t, .95), t), 'base64')); files.push(f) }
  await o.close(); console.log(gr, ((Date.now() - a) / ts.length / 1000).toFixed(2), 's each')
  if (m) { execFileSync('python3', ['-I', '-c', `
import sys
from PIL import Image,ImageDraw
out,ts,*fs=sys.argv[1:]; ts=ts.split(','); w,h=480,270; c=4; s=Image.new('RGB',(c*(w+4),((len(fs)+c-1)//c)*(h+4)),(255,0,90)); q=ImageDraw.Draw(s)
for i,f in enumerate(fs):
    x,y=(i%c)*(w+4),(i//c)*(h+4); s.paste(Image.open(f).resize((w,h),Image.LANCZOS),(x,y)); q.text((x+6,y+4),ts[i],fill=(255,0,90),font_size=16)
s.save(out)`, `${dir}/${w}_${what.replace('/', 'x')}.png`, ts.join(','), ...files]); for (const f of files) fs.unlinkSync(f) }
}
