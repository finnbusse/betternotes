# The app's icon as numbers: outline of the round, outline of the b (with its holes), and the way the pen went (centre line with its half width).
import re,json,sys
import numpy as np
from PIL import Image,ImageDraw
R='/home/user/betternotes/app/src/main/res/drawable/'
def subs(s):
    out=[]
    for part in re.findall(r'M([^Z]*)Z',s):
        out.append([tuple(map(float,p.split(','))) for p in part.split()])
    return out
fg=subs(re.search(r'pathData="([^"]*)"',open(R+'ic_launcher_foreground.xml').read()).group(1))
bg=[subs(x) for x in re.findall(r'pathData="(M78[^"]*)"',open(R+'ic_launcher_background.xml').read())][0]
if __name__=='__main__':
    K=16
    im=Image.new('RGB',(108*K,108*K),(233,232,227)); d=ImageDraw.Draw(im)
    d.polygon([(x*K,y*K) for x,y in bg[0]],fill=(196,105,74))
    m=Image.new('1',im.size,0)
    for s in fg:
        l=Image.new('1',im.size,0); ImageDraw.Draw(l).polygon([(x*K,y*K) for x,y in s],fill=1)
        m=Image.fromarray(np.logical_xor(np.array(m),np.array(l)))
    im.paste((23,20,18),mask=m.convert('L'))
    for i in range(20,90,10):
        d.line([(i*K,0),(i*K,108*K)],fill=(120,160,220)); d.line([(0,i*K),(108*K,i*K)],fill=(120,160,220)); d.text((i*K,18*K),str(i),fill=(0,0,200),font_size=22); d.text((16*K,i*K),str(i),fill=(0,0,200),font_size=22)
    im.crop((15*K,17*K,92*K,88*K)).save(sys.argv[1])
