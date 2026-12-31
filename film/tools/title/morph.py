# Bakes data/title/morph.json: his written "better" as N drops a letter, each with its place in the set "Better" (Newsreader). Also the mask of the written word for the fluid (tools/fluid).
import json,random,subprocess,sys,os
import numpy as np
from PIL import Image,ImageDraw,ImageFont
root=os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))); N=700; random.seed(4)
HAND='better1'; HS=21.0; HX=960-46.85*HS/2; HY=636; SIZE=284; BASE=636; WID=1.5; SS=2
d=json.load(open(root+'/data/hand.json'))[HAND]; f=ImageFont.truetype(root+'/fonts/serif.ttf',SIZE*SS); F1=ImageFont.truetype(root+'/fonts/serif.ttf',1000)
def adv(s): return F1.getlength(s)*SIZE/1000
total=adv('BetterNotes'); LEFT=960-total/2
def strokes(parts,grow=1.0):
    im=Image.new('L',(1920*SS,1080*SS),0); q=ImageDraw.Draw(im); r=WID/2*HS*SS*grow
    for s,a,b in parts:
        s=d['strokes'][s]; n=len(s)//2; p=[((HX+s[2*i]*HS)*SS,(HY+s[2*i+1]*HS)*SS) for i in range(int(a*n),int(b*n))]
        for i,(x,y) in enumerate(p):
            q.ellipse((x-r,y-r,x+r,y+r),fill=255)
            if i: q.line([p[i-1],p[i]],fill=255,width=int(2*r))
    return im
s5=d['strokes'][5]; n5=len(s5)//2; xs=[s5[2*i] for i in range(n5)]; cut=next(i for i in range(n5) if xs[i]>33.2)/n5
letters=[[(0,0,1)],[(1,0,1)],[(2,0,1),(3,0,1)],[(4,0,1),(5,0,cut)],[(5,cut,1)],[(6,0,1)]]
def sample(im):
    m=np.asarray(im)>127; ar=m.sum(); sp=(ar/N/.866)**.5
    while True:
        P=[]; y=0.; r=0; ys,xs_=np.nonzero(m); y0,y1,x0,x1=ys.min(),ys.max(),xs_.min(),xs_.max(); y=y0+sp*.3
        while y<=y1:
            x=x0+(sp/2 if r%2 else 0)+sp*.2
            while x<=x1:
                if m[int(y),int(x)]: P.append((x/SS,y/SS))
                x+=sp
            y+=sp*.866; r+=1
        if len(P)>=N: break
        sp*=.992
    random.shuffle(P); return P[:N],sp/SS
if not os.path.exists('/tmp/claude-0/s/745118160438/scratchpad/breath/pair'): subprocess.check_call(['g++','-O3','-march=native',root+'/tools/title/pair.cpp','-o','/tmp/claude-0/s/745118160438/scratchpad/breath/pair'])
out=[]; inp=''; keep=[]
for i,ch in enumerate('Better'):
    A,ra=sample(strokes(letters[i])); im=Image.new('L',(1920*SS,1080*SS),0); x=LEFT+adv('Better'[:i+1])-adv(ch); ImageDraw.Draw(im).text((x*SS,BASE*SS),ch,font=f,fill=255,anchor='ls'); B,rb=sample(im)
    ca=np.mean(A,0); cb=np.mean(B,0); sa=np.std(A,0); sb=np.std(B,0); keep.append((A,B,ra,rb))
    inp+=f'{N}\n'+'\n'.join(f'{(p[0]-ca[0])/sa[0]*sb[0]} {(p[1]-ca[1])/sa[1]*sb[1]}' for p in A)+'\n'+'\n'.join(f'{p[0]-cb[0]} {p[1]-cb[1]}' for p in B)+'\n'
res=subprocess.run(['/tmp/claude-0/s/745118160438/scratchpad/breath/pair'],input=inp,capture_output=True,text=True).stdout.strip().split('\n')
for (A,B,ra,rb),l in zip(keep,res):
    k=list(map(int,l.split())); out.append(dict(ra=round(ra,2),rb=round(rb,2),p=[round(v,1) for i in range(N) for v in (*A[i],*B[k[i]])]))
json.dump(dict(hand=HAND,scale=HS,x=round(HX,2),y=HY,width=WID,size=SIZE,base=BASE,left=round(LEFT,2),total=round(total,2),letters=out),open(root+'/data/title/morph.json','w'),separators=(',',':'))
mask=strokes([(i,0,1) for i in range(len(d['strokes']))],1.25).resize((1920,1080),Image.LANCZOS); mask.save(sys.argv[1] if len(sys.argv)>1 else '/tmp/claude-0/s/745118160438/scratchpad/breath/mask.pgm')
print('left',LEFT,'total',total,'cut',cut,[ (round(o['ra'],1),round(o['rb'],1)) for o in out])
