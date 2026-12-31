# Finds the way of the pen in the b of the icon -> data/end_icon.json {round:[x,y,...], b:[[x,y,...],...], way:[[x,y,halfwidth],...]} in the 108 units of the icon.
import json,sys
import numpy as np
from scipy.interpolate import CubicSpline
from scipy.ndimage import gaussian_filter1d
from PIL import Image,ImageDraw
from icon import fg,bg
segs=np.array([[*s[i],*s[(i+1)%len(s)]] for s in fg for i in range(len(s))])
seed=np.array([(24.7,65),(29,66.6),(35,64),(41,59.2),(46.6,49.5),(49.7,37),(46.5,29),(41.5,35),(40.3,48),(41.3,58.5),(45,65),(50.5,67),(56.5,64.2),(60.2,58),(59.5,51.3),(55.5,49.4),(51.8,53),(54.5,58),(60.5,60.6),(68,60),(76.5,56),(82.3,52.4)],float)
def resample(P,n):
    d=np.r_[0,np.cumsum(np.hypot(*np.diff(P[:,:2],axis=0).T))]; s=CubicSpline(d,P); return s(np.linspace(0,d[-1],n))
P=resample(np.c_[seed,np.full(len(seed),2.4)],240)
def cast(p,d):
    a=segs[:,:2]; e=segs[:,2:]-a; den=d[0]*e[:,1]-d[1]*e[:,0]; q=a-p
    with np.errstate(all='ignore'): t=(q[:,0]*e[:,1]-q[:,1]*e[:,0])/den; u=(q[:,0]*d[1]-q[:,1]*d[0])/den
    ok=(u>=0)&(u<=1)&(t>1e-6); return t[ok].min() if ok.any() else 99
for it in range(12):
    T=np.gradient(P[:,:2],axis=0); T/=np.hypot(*T.T)[:,None]; N=np.c_[-T[:,1],T[:,0]]
    l=np.array([cast(p,n) for p,n in zip(P[:,:2],N)]); r=np.array([cast(p,-n) for p,n in zip(P[:,:2],N)])
    ok=(l+r<6.2)&(abs(l-r)<2.6); ok[:4]=ok[-4:]=False
    # near a crossing the width jumps: do not trust the neighbours of a gap
    bad=~ok; ok=~(np.convolve(bad,np.ones(5),'same')>0)
    i=np.arange(len(P)); M=P[:,:2]+N*((l-r)/2)[:,None]; w=(l+r)/2
    k=i[ok]; k=np.r_[0,k,len(P)-1]; X=np.c_[M,w]; X[0,:2]=(24.8,65.0) if it<1 else P[0,:2]; X[-1,:2]=(82.32,52.4) if it<1 else P[-1,:2]; X[0,2]=2.83; X[-1,2]=2.43
    Q=CubicSpline(k,X[k])(i); Q=gaussian_filter1d(Q,2.0,axis=0,mode='nearest'); Q[0]=X[0]; Q[-1]=X[-1]
    P=resample(Q,240)
print('ok',ok.sum(),'w',P[::12,2].round(2))
out={'round':[round(v,3) for p in bg[0] for v in p],'b':[[round(v,3) for p in s for v in p] for s in fg],'way':[[round(float(v),3) for v in p] for p in P]}
json.dump(out,open('../../data/end_icon.json','w'))
K=16; im=Image.open('../../shots/_ev_icon.png'); d=ImageDraw.Draw(im); f=lambda x,y:((x-15)*K,(y-17)*K)
for x,y,w in P: X,Y=f(x,y); d.ellipse([X-w*K,Y-w*K,X+w*K,Y+w*K],outline=(90,200,255))
d.line([f(x,y) for x,y,w in P],fill=(255,255,0),width=4); im.save('../../shots/_ev_icon2.png')
