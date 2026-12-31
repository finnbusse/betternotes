// One sheet of paper, from its fibres to the horizon: a mesh with a real camera, used by scenes/opening.js and scenes/endless.js (one unbroken take).
// The sheet has its own places: s along the lines (reading direction, world +X), y up the page (world +Y), height = world Z. 1 unit = one ruled line.
// It lies flat, rises into hills (amp), and can curl round the way one flies (curl): the horizon bends up and closes to a ring.
// On it: words set in type (ink that runs out of the drop), one line that does not stop, ruled lines, his handwriting. Above it: the drop, a ball of wet ink.
import { hash, hash2, lerp, clamp } from './base.js'
import { word } from './type.js'
import { drawHand, hand } from './hand.js'
export const PITCH = 1, BASE = -.195, FOCAL = 1158
let gl, cv, prog = {}, vao, count, tex = {}, fbo, size = [0, 0], ready = false

const COMMON = `#version 300 es
precision highp float; precision highp int;
uniform float amp, time, curl, curlR, twist, shore; uniform vec3 wave; uniform vec2 pulse; uniform float spin; uniform vec3 eye;
/* the hills: crests that lie across the way, a valley where one flies. The same in JS below (hillAt). */
float crest(float x){ return exp(sin(x)-1.); }
float hill(vec2 p){ float va=smoothstep(1.,26.,abs(p.y-2.*sin(p.x*.031))); 
  float h=wave.y*crest(p.x*wave.x+wave.z+1.5708+.9*sin(p.y*.05)*va)+4.6*crest(p.x*.061+p.y*.088+1.3-time*.35)*va+3.8*crest(p.x*.043-p.y*.137+4.1)*va+.20*sin(p.x*.33+p.y*.21)*(.3+va)+.10*sin(p.x*.52-p.y*.61+2.);
  return amp*smoothstep(shore,shore+34.,p.x)*h; }
vec3 place(vec2 p){ float h=hill(p); if(curl<.0005) return vec3(p.x,p.y,h);
  float R=curlR/curl; float th=p.y/R; float at=abs(th); float over=max(at-3.21,0.); float r=R*(1.+.9*min(over,2.)); float a=sign(th)*min(at,3.21+over*.25)+twist*(p.x-eye.x)+spin;
  r-=h*(1.-curl*curl)+pulse.x*crest((p.x-pulse.y)*.42)*curl*curl; return vec3(p.x, sin(a)*r, R-cos(a)*r); }
`
const VS = COMMON + `
in vec2 q; uniform mat4 vp; uniform vec4 grid; /* s from, reach, power, half width */ uniform float spread; uniform vec3 sun;
out vec2 sheet; out vec3 pos, nor; out float lit;
void main(){ float b=pow(q.x,grid.z); float s=grid.x+grid.y*b; float u=q.y*2.-1.; float w=grid.w+spread*grid.y*b;
  vec2 p=vec2(s,(.22*u+.78*u*u*u)*w); sheet=p; pos=place(p);
  float e=.12+.004*grid.y*b; vec3 a=place(p+vec2(e,0.))-place(p-vec2(e,0.)), c=place(p+vec2(0.,e))-place(p-vec2(0.,e)); nor=normalize(cross(a,c));
  float occ=0., h=hill(p), d=.7; float te=sun.z/max(sun.x,.05); if(amp>.001&&sun.x>.05) for(int i=0;i<13;i++){ occ=max(occ,(hill(p+vec2(d,0.))-h-d*te)/(.05+d*.055)); d*=1.36; }
  lit=1.-smoothstep(0.,1.,occ); gl_Position=vp*vec4(pos,1.); }`
const SHADE = `
uniform vec3 sun, lampCol, skyCol, haze, hazeSun, inkCol; uniform float fogNear, fogDen, lampFall, exposure; uniform vec2 lampAt;
const vec3 PAPER=vec3(.905,.893,.852);
uniform float skyUp;
vec3 air(vec3 dir){ float c=max(dot(dir,normalize(vec3(sun.x,sun.y,max(sun.z*.0,0.)))),0.); vec3 a=mix(haze,hazeSun,.55*pow(c,6.)+.45*pow(c,60.)); return mix(a,skyCol*vec3(1.06,1.03,.98)*1.42,(1.-exp(-max(dir.z,0.)*3.2))*skyUp); }
`
const FS = COMMON + SHADE + `
in vec2 sheet; in vec3 pos, nor; in float lit; out vec4 o;
uniform sampler2D fibre, notes, wordA, wordB; uniform vec4 rectA, rectB; uniform vec2 goA, goB; uniform float rough, ruleGo, noteGo, lineGo, lineW, streak, relief; uniform vec4 ball; uniform float flat_; uniform vec3 dof; uniform vec3 fwd; uniform float wetA, wetB, lineFrom, sheen, spat; uniform sampler2D sayPic; uniform vec4 sayRect, sayGo; uniform float sayOut; /* now in s, how much has run into the drop, seconds since the landing, on; sayOut = how far it has soaked away */
float h1(vec2 p){ uvec2 q=uvec2(ivec2(floor(p)))*uvec2(1597334673u,3812015801u); uint n=(q.x^q.y)*1597334673u; return float(n)*(1./float(0xffffffffu)); }
float vn(vec2 p){ vec2 i=floor(p),f=fract(p); f=f*f*(3.-2.*f); return mix(mix(h1(i),h1(i+vec2(1,0)),f.x),mix(h1(i+vec2(0,1)),h1(i+vec2(1,1)),f.x),f.y); }
/* where the one line lies: straight at first, then it wanders over the hills */
float lineY(float s){ float k=smoothstep(6.,70.,s); return -.175+k*(1.9*sin(s*.052-.4)+.8*sin(s*.021+1.)); }
vec2 wordInk(sampler2D t, vec4 r, vec2 go, vec2 p, vec2 dx, vec2 dy, float n){ vec2 uv=(p-r.xy)/r.zw; if(uv.x<0.||uv.y<0.||uv.x>1.||uv.y>1.||go.x<=0.) return vec2(0.);
  float m=textureGrad(t,uv,dx/r.zw,dy/r.zw).r; float d=length(p)+ (n-.5)*go.y; float k=1.-smoothstep(go.x-.10-go.y*.18,go.x,d); return vec2(m*k,k*(1.-k)*4.*m); }
void main(){
  vec3 v=pos-eye; float dist=length(v); vec3 dir=v/dist; float depth=dot(v,fwd);
  vec2 dx=dFdx(sheet), dy=dFdy(sheet); vec3 N=normalize(nor); if(dot(N,dir)>0.&&curl<.0005) N=-N;
  float foot=max(length(dx),length(dy));
  vec4 f=textureGrad(fibre,sheet/10.24,dx/10.24,dy/10.24); vec4 f2=textureGrad(fibre,sheet.yx/61.+.37,dx.yx/61.,dy.yx/61.);
  float calm=1./(1.+streak*streak*60.); vec2 sl=((f.xy-.502)*2.*calm+(f2.xy-.502)*.10)*rough;
  vec3 T=normalize(vec3(1.,0.,0.)-N*N.x), B=cross(N,T); vec3 n=normalize(N-T*sl.x*1.0-B*sl.y*1.0);
  /* light */
  vec3 L=curl<.0005?sun:normalize(mix(sun,vec3(.97,0.,0.)+N*.24,smoothstep(0.,.5,curl))); float d0=dot(n,L); float sh=mix(lit,1.,curl); 
  /* the drop's own shadow, and the dark where it touches */
  if(ball.w>0.){ vec3 c=ball.xyz-pos; float along=dot(c,L); float off=length(c-L*along); float pen=.10*ball.w+.09*max(along,0.); sh*=1.-.92*(1.-smoothstep(ball.w-pen,ball.w+pen,off))*step(0.,along)*(1./(1.+.12*along*along)); }
  float ao=1.; if(ball.w>0.){ float g=length(sheet-ball.xy), up=max(ball.z-ball.w*flat_,0.); ao=1.-.62*ball.w*ball.w/(g*g+ball.w*ball.w*.7+up*up*2.)*step(dist,200.); }
  float direct=max(d0,0.)*sh; float through=max(-dot(N,L),0.)*(.62+.38*sh);
  vec3 lamp=lampCol*mix(1.,exp(-dot(pos.xy-lampAt,pos.xy-lampAt)*lampFall),step(.00001,lampFall));
  float hemi=.62+.38*N.z; vec3 light=skyCol*hemi*ao*(.9+.2*f.z)+lamp*direct+lamp*through*vec3(.56,.47,.34);
  light*=mix(vec3(1.),mix(vec3(.19,.23,.33),vec3(1.12,1.10,1.05),smoothstep(0.,85.,dist)),curl*curl); vec3 c=PAPER*(.955+.09*(f.z-.5)*rough*calm+.05*(f2.z-.5))*light;
  /* ruled lines: each one shoots out of the left edge at its own moment */
  float yr=sheet.y-BASE_; float row=floor(yr+.5); float from=h1(vec2(row,3.)); float fy=max(abs(dx.y)+abs(dy.y),.0008);
  float go=ruleGo-(abs(row)*.35+from*9.)*step(-900.,ruleGo); float rule=clamp((.016+fy*.5-abs(yr-row))/fy,0.,1.)*min(1.,.032/fy); rule*=1.-smoothstep(go-.02,go,sheet.x);
  c*=mix(vec3(1.),vec3(.36,.52,.80),rule*.86);
  /* his handwriting */
  float ny=yr+.27; float nrow=mod(floor(ny)+23.,47.)-23.; float off=h1(vec2(nrow,11.))*20.48; float su=(sheet.x+off)/20.48; float cell=floor(su); float pick=floor(h1(vec2(cell,nrow)+.5)*20.); float skip=step(h1(vec2(nrow,cell)+40.5),.14);
  float ly=lineY(sheet.x); float nk=0.; float ng=noteGo-(h1(vec2(nrow,5.))*26.+abs(nrow)*.55);
  if(sheet.x<ng&&skip<.5&&dist<230.){ vec2 uv=vec2(fract(su),(fract(ny)+pick)/20.); vec2 gx=vec2(dx.x/20.48,dx.y/20.), gy=vec2(dy.x/20.48,dy.y/20.); 
    /* an open shutter: what one pixel sees is as long as the way one flies meanwhile; the anisotropic filter does the rest */
    vec2 ga=abs(gx.x)>abs(gy.x)?gx:gy, gb=abs(gx.x)>abs(gy.x)?gy:gx; float want=streak/20.48; ga.x=sign(ga.x+1e-9)*sqrt(ga.x*ga.x+want*want); nk=textureGrad(notes,uv,ga,gb).r;
    nk*=smoothstep(.55,.85,abs(sheet.y-ly))*smoothstep(ng,ng-.12,sheet.x)*(1.-smoothstep(120.,230.,dist)); nk*=smoothstep(4.0,6.5,sheet.x+abs(sheet.y+.5)*2.2); }
  vec3 blue=vec3(.030,.060,.235); c=mix(c,c*blue*1.6+vec3(.004,.008,.03),clamp(nk*1.08,0.,1.)*.93);
  /* ink: the words of type and the line. Fresh ink is dark and has a skin that mirrors the light */
  vec2 pj=sheet+(f.xy-.5)*.030*rough; vec2 A=vec2(0.),B2=vec2(0.); if(goA.x>0.&&sheet.x<9.&&dist<40.){ float nn=vn(sheet*3.1)*.6+vn(sheet*9.)*.4; A=wordInk(wordA,rectA,goA,pj,dx,dy,nn); B2=wordInk(wordB,rectB,goB,pj,dx,dy,nn); }
  float lw=lineW*(1.+.10*sin(sheet.x*.9)+.07*sin(sheet.x*2.3+1.)); float fl=max(abs(dx.y)+abs(dy.y),.001); float dl=abs(sheet.y+(f.y-.5)*.02*rough-ly); float line=clamp((lw+fl*.5-dl)/fl,0.,1.)*min(1.,2.*lw/fl); line*=(1.-smoothstep(lineGo-.08,lineGo,sheet.x+dl*dl*4.))*smoothstep(lineFrom-.02,lineFrom+.05,sheet.x);
  if(spat>0.&&dot(sheet,sheet)<2.5){ vec3 q[5]=vec3[5](vec3(.66,-.07,.030),vec3(.43,-.41,.017),vec3(-.36,-.50,.021),vec3(.97,.16,.012),vec3(.15,-.66,.011)); for(int i=0;i<5;i++){ vec2 e=normalize(q[i].xy), d=pj-q[i].xy*min(spat,1.); d=vec2(dot(d,e)*.72,dot(d,vec2(-e.y,e.x))); line=max(line,1.-smoothstep(q[i].z-foot*.6,q[i].z+foot*.6,length(d))); } }
  /* the spoken sentence. r = ink, g = the second in which it is said. After the landing a ripple runs through it, then all of it runs into the drop like water into a sink:
     what is seen at r was at sqrt(r*r + Q) before */
  vec2 S=vec2(0.); if(sayGo.w>0.){ float r=length(pj); vec2 e=pj/max(r,1e-3); float w=(r-13.*sayGo.z)/.60; float Q=sayGo.y*(.62+.76*vn(e*2.6+9.)); float r0=sqrt(r*r+Q)-(sayGo.z>0.?.26*exp(-w*w-sayGo.z*7.):0.);
    vec2 uv=(e*r0-sayRect.xy)/sayRect.zw, ux=dFdx(uv), uy=dFdy(uv); if(uv.x>0.&&uv.y>0.&&uv.x<1.&&uv.y<1.){ vec2 k=textureGrad(sayPic,uv,ux,uy).rg; float age=sayGo.x-k.g*3.2-(vn(sheet*7.)*.6+vn(sheet*21.)*.4-.5)*.07; S=vec2(k.r*smoothstep(-.004,.028,age)*(1.-smoothstep(0.,.55,sayOut*1.55-clamp((f.z-.5)*1.6+.5,0.,1.)*.45-(vn(sheet.yx*1.9+3.)*.5+vn(sheet*5.3)*.5)*.55)),.78+.22*max(exp(-max(age,0.)*2.4),min(sayGo.y*.2,1.))); } }
  float ink=max(max(max(A.x,B2.x),line),S.x); float wet=max(max(max(A.x*wetA,B2.x*wetB),line*.8),S.x*S.y);
  vec3 body=mix(vec3(.0060,.0105,.042),vec3(.0125,.024,.118),1.-wet); vec3 ni=normalize(mix(n,N,.55+.4*wet)); vec3 R=reflect(dir,ni); float fr=.04+.96*pow(1.-max(dot(-dir,ni),0.),5.); float sp=pow(max(dot(R,L),0.),mix(18.,90.,wet))*mix(.12,1.,wet)*sheen;
  float dry=1.-.95*S.x; vec3 inkc=body*(.30+.70*light)+sp*dry*.34*lampCol*sh+wet*min(fr,.35)*dry*skyCol*.40*sheen; c=mix(c,inkc,ink*(.94+.06*wet));
  /* the air between */
  float fo=1.-exp(-max(dist-fogNear,0.)*fogDen); fo=fo*fo*(1.4-.4*fo); c=mix(c,air(dir),clamp(fo,0.,1.));
  float coc=clamp(dof.y*(1./dof.x-1./max(depth,.05))*dof.x,-dof.z,dof.z); o=vec4(c*exposure,coc); }`.replaceAll('BASE_', `(${BASE.toFixed(4)})`)
const SKYV = `#version 300 es
in vec2 q; uniform vec3 sr, su, sf; out vec3 dirv; void main(){ vec2 p=q*4.-1.; dirv=sf+sr*p.x+su*p.y; gl_Position=vec4(p,.99999,1.); }`
const SKYF = COMMON + SHADE + `
in vec3 dirv; out vec4 o; uniform sampler2D fibre;
void main(){ vec3 d=normalize(dirv); vec3 c=air(d); 
  float a=atan(d.y,d.x); float f=texture(fibre,vec2(a*1.1,d.z*1.1)).z-.5; c*=1.+f*.035; o=vec4(c*exposure,0.); }`
const BALLV = `#version 300 es
in vec2 q; uniform mat4 vp; uniform vec3 right, upv, eye; uniform vec4 ball; uniform float flat_; out vec3 at; void main(){ vec2 p=(q*2.-1.)*1.5; at=ball.xyz+(right*p.x+upv*p.y)*ball.w; if(flat_<.999) at+=normalize(eye-ball.xyz)*ball.w*1.7; /* a flattened drop: its plane must not dip into the sheet */ gl_Position=vp*vec4(at,1.); }`
const BALLF = COMMON + SHADE + `
in vec3 at; out vec4 o; uniform vec4 ball; uniform float flat_, soft, gloss, veil, px, matte; uniform vec3 fwd; uniform vec4 pull; /* direction and length of the stretch while it falls */
void main(){ vec3 d=normalize(at-eye), k=vec3(1.,1.,1./flat_); vec3 st=pull.xyz; float stl=1.+pull.w;
  vec3 a=(eye-ball.xyz), b=d; a-=st*dot(a,st)*(1.-1./stl); b-=st*dot(b,st)*(1.-1./stl); a*=k; b*=k; float R=ball.w; float bb=dot(b,b), ab=dot(a,b); float near=dot(a,a)-ab*ab/bb; float rr=sqrt(max(near,0.)); 
  float e=max(px*1.1,soft); float al=1.-smoothstep(R-e*.75,R+e*.75,rr); if(al<.003) discard;
  float disc=max(R*R-near,0.); float t=(-ab-sqrt(disc))/bb; vec3 p=a+b*t; vec3 n=normalize(p/k/k*k*k*vec3(1.)); n=normalize(p*k);
  vec3 L=sun; vec3 r=reflect(d,n); float c=max(dot(-d,n),0.); float fr=.035+.965*pow(1.-c,5.);
  /* what it mirrors: the paper below, the room or the sky above, a window as one soft-cornered light */
  vec3 up=mix(skyCol*.75,air(r),veil); vec3 gr=PAPER*(skyCol*.8+lampCol*max(L.z,0.)*.8); float gz=smoothstep(-.12,.10,r.z); float touch=smoothstep(-1.,-.1,r.z)*.75+.25; vec3 env=mix(gr*touch,up,gz);
  vec3 lt=normalize(cross(L,vec3(.2,1.,.1))), lu=cross(lt,L); vec2 w=vec2(dot(r,lt),dot(r,lu))/max(dot(r,L),.001); w.x+=.0; float win=(1.-smoothstep(.30,.34,abs(w.x)))*(1.-smoothstep(.38,.42,abs(w.y)))*step(0.,dot(r,L)); win*=.35+.65*smoothstep(.012,.030,abs(w.x)); win*=.35+.65*smoothstep(.012,.030,abs(w.y-.02));
  vec3 body=vec3(.0045,.0085,.036)+vec3(.012,.028,.16)*pow(1.-c,2.2)*.75; 
  vec3 col=body+env*fr*mix(.55,1.,gloss)+win*lampCol*gloss*1.15*(1.-smoothstep(0.,R*1.2,soft)); col=mix(col,air(d),veil*.012+veil*.22*pow(1.-c,4.)); col=mix(col,vec3(.0037,.0080,.0382),matte); o=vec4(col*exposure,al); }`
const PENDV = `#version 300 es
in vec2 q; uniform mat4 vp; uniform vec3 right; uniform vec4 ball; out vec3 at; void main(){ at=ball.xyz+right*(q.x*2.-1.)*ball.w*2.6+vec3(0.,0.,mix(-2.7,26.,q.y))*ball.w; gl_Position=vp*vec4(at,1.); }`
const PENDF = COMMON + SHADE + `
in vec3 at; out vec4 o; uniform vec4 ball, neck; uniform float px, shake; uniform vec2 bend; uniform vec3 right, upv, fwd; /* neck: thick at the drop, thick where it is thinnest, up to where the lower part goes, from where the upper part begins */
float smin(float a, float b, float k){ float h=max(k-abs(a-b),0.)/k; return min(a,b)-h*h*k*.25; }
/* a cone with round ends along z, from za (radius ra) to zb (radius rb); exact */
float cone(vec3 p, float za, float ra, float zb, float rb){ float h=zb-za, b=(ra-rb)/h, a=sqrt(max(1.-b*b,0.)); vec2 q=vec2(length(p.xy),p.z-za); float k=dot(q,vec2(-b,a)); if(k<0.) return length(q)-ra; if(k>a*h) return length(q-vec2(0.,h))-rb; return dot(q,vec2(a,b))-ra; }
float df(vec3 p){ float up=max(p.z,0.); p.xy+=bend*up*up*.02/(1.+up*.06); vec3 b=p*vec3(1.+shake,1.+shake,1.-1.6*shake); float d=length(b)-1.; d=smin(d,cone(p,.40,neck.x,neck.z,neck.y),.78); return smin(d,cone(p,neck.w,neck.y,neck.w+16.,.34),neck.y*.22+.001); }
void main(){ vec3 d=normalize(at-eye), a=(eye-ball.xyz)/ball.w; float t0=max(dot(at-eye,d)/ball.w-3.,0.), t=t0, m=9.; for(int i=0;i<60;i++){ float h=df(a+d*t); m=min(m,h); if(h<.0008||t>t0+8.) break; t+=h*.92; }
  float e=px/ball.w; float al=1.-smoothstep(0.,e*1.3,max(m-.0012,0.)); if(al<.004) discard; vec3 p=a+d*t; vec2 k=vec2(.012,-.012); vec3 n=normalize(k.xyy*df(p+k.xyy)+k.yyx*df(p+k.yyx)+k.yxy*df(p+k.yxy)+k.xxx*df(p+k.xxx));
  vec3 r=reflect(d,n); float c=max(dot(-d,n),0.); float fr=.016+.80*pow(1.-c,5.); vec3 L=sun;
  vec3 pap=PAPER*(skyCol+lampCol*max(L.z,0.)); float gz=smoothstep(-.10,.16,r.z); vec3 env=mix(pap*1.05,skyCol*.55,gz);
  vec3 Q=normalize(-fwd*1.-right*1.25+upv*.42), lt=normalize(cross(Q,vec3(0.,0.,1.))), lu=cross(lt,Q); vec2 w=vec2(dot(r,lt),dot(r,lu))/max(dot(r,Q),.001); float win=(1.-smoothstep(.40,.43,abs(w.x)))*(1.-smoothstep(.66,.70,abs(w.y)))*step(0.,dot(r,Q)); win*=smoothstep(.020,.036,abs(w.x))*.9+.1; win*=.72+.28*smoothstep(-.6,.6,w.y);
  vec3 body=vec3(.0040,.0075,.032)+vec3(.008,.026,.19)*pow(1.-c,3.)*.7+vec3(.012,.040,.27)*pow(max(dot(n,normalize(right*.62-upv*.78+fwd*.10)),0.),6.); vec3 col=body+env*fr+win*lampCol*1.1; o=vec4(col*exposure,al); }`
const POSTV = `#version 300 es
in vec2 q; out vec2 uv; void main(){ uv=q*2.; gl_Position=vec4(q*4.-1.,0.,1.); }`
const POSTF = `#version 300 es
precision highp float; in vec2 uv; out vec4 o; uniform sampler2D pic; uniform vec2 res; uniform float maxc, unit, time;
float h1(vec2 p){ uvec2 q=uvec2(ivec2(floor(p)))*uvec2(1597334673u,3812015801u); uint n=(q.x^q.y)*1597334673u; return float(n)*(1./float(0xffffffffu)); }
vec3 tone(vec3 c){ c=max(c,0.); vec3 s=mix(c,1.-exp(-(c-.78)/.22)*.22,step(.78,c)); return mix(12.92*s,1.055*pow(max(s,vec3(1e-5)),vec3(1./2.4))-.055,step(.0031308,s)); }
void main(){ vec4 m=texture(pic,uv); vec3 c=m.rgb; if(maxc>.4){ float R=maxc*unit; vec3 s=m.rgb; float w=1.; float a0=h1(gl_FragCoord.xy)*6.283; 
    /* how far may anything reach me: look around coarsely first */
    float reach=abs(m.a); for(int i=0;i<6;i++){ float a=float(i)*1.047; reach=max(reach,abs(texture(pic,uv+vec2(cos(a),sin(a))*R*.6/res).a)*.95); } reach*=unit;
    if(reach>.6){ for(int i=1;i<=34;i++){ float r=sqrt(float(i)/34.)*reach; float a=float(i)*2.39996+a0; vec2 u=uv+vec2(cos(a),sin(a))*r/res; vec4 k=texture(pic,u); float kc=k.a>m.a+.3?min(abs(k.a),abs(m.a)):abs(k.a); /* what lies behind never spills over what is sharp in front */ float g=smoothstep(r-1.5,r+.5,kc*unit); s+=k.rgb*g; w+=g; } } c=mix(c,s/w,smoothstep(.5,4.,reach)); }
  o=vec4(tone(c),1.); }`

function make(vs, fs) {
  const p = gl.createProgram(); for (const [type, s] of [[gl.VERTEX_SHADER, vs], [gl.FRAGMENT_SHADER, fs]]) { const x = gl.createShader(type); gl.shaderSource(x, s); gl.compileShader(x); if (!gl.getShaderParameter(x, gl.COMPILE_STATUS)) throw Error(gl.getShaderInfoLog(x) + '\n' + s.split('\n').map((l, i) => (i + 1) + ' ' + l.slice(0, 260)).join('\n')); gl.attachShader(p, x) }
  gl.bindAttribLocation(p, 0, 'q'); gl.linkProgram(p); if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw Error(gl.getProgramInfoLog(p))
  const n = gl.getProgramParameter(p, gl.ACTIVE_UNIFORMS), u = {}; for (let i = 0; i < n; i++) { const a = gl.getActiveUniform(p, i); u[a.name] = [gl.getUniformLocation(p, a.name), a.type] }
  return { p, u }
}
function use(pr, vals) {
  gl.useProgram(pr.p); let unit = 0
  for (const [n, [loc, type]] of Object.entries(pr.u)) { const v = vals[n]
    if (type === gl.SAMPLER_2D) { gl.activeTexture(gl.TEXTURE0 + unit); gl.bindTexture(gl.TEXTURE_2D, v || tex.none); gl.uniform1i(loc, unit++) }
    else if (v == null) throw Error('sea: no value for ' + n)
    else if (type === gl.FLOAT) gl.uniform1f(loc, v); else if (type === gl.FLOAT_VEC2) gl.uniform2fv(loc, v); else if (type === gl.FLOAT_VEC3) gl.uniform3fv(loc, v); else if (type === gl.FLOAT_VEC4) gl.uniform4fv(loc, v); else if (type === gl.FLOAT_MAT4) gl.uniformMatrix4fv(loc, false, v) }
}
const canvas = (w, h) => { const c = document.createElement('canvas'); c.width = w; c.height = h; return c }
function texture(img, { repeat = false, one = true, aniso = 8 } = {}) {
  const t = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, t); gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true)
  if (img.data) { gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false); gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, img.width, img.height, 0, gl.RGBA, gl.UNSIGNED_BYTE, img.data) } else gl.texImage2D(gl.TEXTURE_2D, 0, one ? gl.R8 : gl.RGBA, one ? gl.RED : gl.RGBA, gl.UNSIGNED_BYTE, img)
  gl.generateMipmap(gl.TEXTURE_2D); const r = repeat ? gl.REPEAT : gl.CLAMP_TO_EDGE; gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, r); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, r); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR)
  const x = gl.getExtension('EXT_texture_filter_anisotropic'); if (x) gl.texParameterf(gl.TEXTURE_2D, x.TEXTURE_MAX_ANISOTROPY_EXT, aniso)
  return t
}
/** The body of the paper, 10.24 units wide, without a seam: pulp in clouds, a fine tooth, long soft fibres that lie over each other. rg = slope, b = height. */
function fibres(n = 2048) {
  const c = canvas(n, n), g = c.getContext('2d', { willReadFrequently: true }); g.fillStyle = '#808080'; g.fillRect(0, 0, n, n)
  const grain = (cells, a, seed) => { const s = canvas(cells, cells), k = s.getContext('2d'), im = k.createImageData(cells, cells); for (let i = 0; i < cells * cells; i++) { const v = 255 * hash2(i, seed); im.data.set([v, v, v, 255], 4 * i) } k.putImageData(im, 0, 0); g.globalAlpha = a; g.imageSmoothingEnabled = true; g.imageSmoothingQuality = 'high'; const p = g.createPattern(s, 'repeat'); p.setTransform(new DOMMatrix().scale(n / cells)); g.fillStyle = p; g.fillRect(0, 0, n, n); g.globalAlpha = 1 }
  grain(24, .10, 1); grain(90, .05, 2); grain(420, .10, 4); grain(1024, .34, 5)
  const strand = (i, len, wide, alpha, seed) => { let x = hash2(i, seed) * n, y = hash2(i, seed + 1) * n, a = hash2(i, seed + 2) * 6.283, turn = (hash2(i, seed + 3) - .5) * .05; const l = len * (.4 + 1.2 * hash2(i, seed + 4)), pts = [[x, y]]; let x0 = x, x1 = x, y0 = y, y1 = y
    for (let d = 0; d < l; d += 9) { a += turn + (hash2(i * 97 + d | 0, seed + 5) - .5) * .25; x += Math.cos(a) * 9; y += Math.sin(a) * 9; pts.push([x, y]); x0 = Math.min(x0, x); x1 = Math.max(x1, x); y0 = Math.min(y0, y); y1 = Math.max(y1, y) }
    const w = wide * (.5 + hash2(i, seed + 6)), light = hash2(i, seed + 7) < .62
    for (const ox of [0, n, -n]) for (const oy of [0, n, -n]) { if (x1 + ox < -20 || x0 + ox > n + 20 || y1 + oy < -20 || y0 + oy > n + 20) continue; g.beginPath(); pts.forEach((p, k) => k ? g.lineTo(p[0] + ox, p[1] + oy) : g.moveTo(p[0] + ox, p[1] + oy)); g.lineWidth = w; g.strokeStyle = light ? `rgba(255,255,255,${alpha})` : `rgba(0,0,0,${alpha * .8})`; g.stroke() } }
  g.lineCap = g.lineJoin = 'round'; for (let i = 0; i < 12000; i++) strand(i, 80, 1.7, .10, 20); for (let i = 0; i < 1600; i++) strand(i, 190, 2.2, .10, 60); for (let i = 0; i < 46; i++) strand(i, 120, 2.2, .30, 90)
  const d = g.getImageData(0, 0, n, n).data; c.width = c.height = 1; const H = new Float32Array(n * n), S = new Float32Array(n * n); for (let i = 0; i < n * n; i++) H[i] = d[4 * i] / 255
  for (let y = 0; y < n; y++) { const u = ((y + n - 1) % n) * n, m = y * n, l = ((y + 1) % n) * n; for (let x = 0; x < n; x++) { const a = (x + n - 1) % n, b = (x + 1) % n; S[m + x] = (H[m + x] * 4 + (H[m + a] + H[m + b] + H[u + x] + H[l + x]) * 2 + H[u + a] + H[u + b] + H[l + a] + H[l + b]) / 16 } }
  // take away every bump wider than a few hairs: felt, not plaster
  const box = (A, rad) => { const T = new Float32Array(n * n), O = new Float32Array(n * n), w = 2 * rad + 1; for (let y = 0; y < n; y++) { const m = y * n; let a = 0; for (let k = -rad; k <= rad; k++) a += A[m + ((k + n) % n)]; for (let x = 0; x < n; x++) { T[m + x] = a / w; a += A[m + ((x + rad + 1) % n)] - A[m + ((x - rad + n) % n)] } } const c = new Float32Array(n); for (let k = -rad; k <= rad; k++) { const m = ((k + n) % n) * n; for (let x = 0; x < n; x++) c[x] += T[m + x] } for (let y = 0; y < n; y++) { const m = y * n, p = ((y + rad + 1) % n) * n, q = ((y - rad + n) % n) * n; for (let x = 0; x < n; x++) { O[m + x] = c[x] / w; c[x] += T[p + x] - T[q + x] } } return O }
  const low = box(box(S, 9), 9); for (let i = 0; i < n * n; i++) S[i] = .5 + (S[i] - low[i]) * 1.25 + (low[i] - .5) * .16
  const out = new Uint8Array(4 * n * n); for (let y = 0; y < n; y++) { const u = ((y + n - 1) % n) * n, m = y * n, l = ((y + 1) % n) * n; for (let x = 0; x < n; x++) { const a = (x + n - 1) % n, b = (x + 1) % n, i = 4 * (m + x); out[i] = clamp(.502 + (S[m + b] - S[m + a]) * 3.4) * 255; out[i + 1] = clamp(.502 + (S[l + x] - S[u + x]) * 3.4) * 255; out[i + 2] = clamp(.5 + (S[m + x] - .5) * 1.6) * 255; out[i + 3] = 255 } }
  return { data: out, width: n, height: n }
}
/** Twenty rows of his notes, each 20.48 units long. */
function notes() {
  const n = 4096, c = canvas(n, n), g = c.getContext('2d'), row = n / 20, k = row / 24.4; g.fillStyle = '#000'; g.fillRect(0, 0, n, n)
  const long = []; for (let i = 0; i < 47; i++) { const id = 'line' + String(i).padStart(2, '0'); if (hand(id)?.w > 400) long.push(id) }
  for (let r = 0; r < 20; r++) { const top = r * row; g.save(); g.beginPath(); g.rect(0, top, n, row); g.clip(); const id = long[(r * 7) % long.length], h = hand(id), sc = Math.min(k, (n - 60) / h.w); drawHand(g, id, { x: 24 + hash(r + 5) * Math.max(0, n - 60 - h.w * sc), y: top + row * .74, scale: sc, color: '#fff', width: 1.55 }); g.restore() }
  return c
}
export const words = {}, opt = { ms: 4, off: {} }
/** A letter without the outline that lies round the point ball. */
function without(l, ball) {
  const parts = []; for (const c of l.cmds) { if (c.type === 'M') parts.push([]); parts.at(-1).push(c) }
  const p = new Path2D(); for (const part of parts) { const x = part.filter(c => c.x != null).map(c => c.x + l.x), y = part.filter(c => c.x != null).map(c => c.y); if (Math.max(...x) - Math.min(...x) < 220 && Math.min(...x) < ball[0] * 1000 && Math.max(...x) > ball[0] * 1000 && Math.min(...y) < ball[1] * 1000 && Math.max(...y) > ball[1] * 1000) continue
    for (const c of part) c.type === 'M' ? p.moveTo(c.x, c.y) : c.type === 'L' ? p.lineTo(c.x, c.y) : c.type === 'Q' ? p.quadraticCurveTo(c.x1, c.y1, c.x, c.y) : c.type === 'C' ? p.bezierCurveTo(c.x1, c.y1, c.x2, c.y2, c.x, c.y) : p.closePath() }
  return p
}
/** A word of type lying on the sheet so that a round part of it (ball, in em from its left end and baseline) lies under the drop at 0, 0. size in units. */
function setWord(id, text, { font, size, ball, bleed = .006, track = 0, bare = false }) {
  const px = 200, w = word(text, { font, size: 1000, track }), k = size * px / 1000, m = .6 * px, W = Math.ceil(w.w * k + 2 * m), up = 1.02 * size * px, H = Math.ceil(up + .36 * size * px), c = canvas(W, H), g = c.getContext('2d')
  g.fillStyle = '#000'; g.fillRect(0, 0, W, H); g.translate(m, up); g.scale(k, k); g.fillStyle = g.strokeStyle = '#fff'; g.lineWidth = bleed * 2000; g.lineJoin = 'round'
  for (const l of w.letters) { const path = bare ? without(l, ball) : l.path; g.save(); g.translate(l.x, 0); g.fill(path); g.stroke(path); g.restore() }
  const x0 = -ball[0] * size - m / px, y1 = -ball[1] * -size; words[id] = { tex: texture(c, { aniso: 8 }), rect: [x0, ball[1] * size - (H - up) / px, W / px, H / px], size, base: ball[1] * size, reach: Math.hypot(Math.max(ball[0], w.w / 1000 - ball[0]) * size, size) + .4 }
  c.width = c.height = 1
}
/**
 * A spoken sentence on the sheet: words [{text, font, size, x, y (left edge and baseline, units), turn, at: [second of each letter], dot}]. dot: the word ends in "?", its point is left out
 * and the word lies so that the point belongs to 0, 0. rect = [left, bottom, width, height] of the piece of sheet. Shown with p.say = {id, now, drain, since}.
 */
export function setSaying(id, list, rect, { px = 180, turn = 0 } = {}) {
  if (words[id]) return; const W = Math.round(rect[2] * px), H = Math.round(rect[3] * px), pic = f => { const c = canvas(W, H), g = c.getContext('2d', { willReadFrequently: true }); g.fillStyle = f; g.fillRect(0, 0, W, H); return [c, g] }, [c, g] = pic('#000'), [c2, g2] = pic('#fff'), at = {}
  for (const s of list) { const w = word(s.text, { font: s.font, size: 1000, track: s.track || 0 }), k = s.size * px / 1000; let x = s.x, y = s.y, hole = null
    if (s.dot) { const l = w.letters.at(-1), parts = []; for (const q of l.cmds) { if (q.type === 'M') parts.push([]); parts.at(-1).push(q) } const box = parts.map(p => { const X = p.filter(q => q.x != null).map(q => q.x), Y = p.filter(q => q.x != null).map(q => q.y); return [Math.min(...X), Math.min(...Y), Math.max(...X), Math.max(...Y)] }), low = box.reduce((a, b, i) => b[1] > box[a][1] ? i : a, 0), b = box[low]; hole = [l.x + (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, (b[2] - b[0]) / 2000 * s.size]; x = -hole[0] / 1000 * s.size; y = hole[1] / 1000 * s.size }
    at[s.text] = { x, y, w: w.w / 1000 * s.size, hole: hole?.[2] }
    for (const [q, fat] of [[g2, 46], [g2, 0], [g, 0]]) { q.save(); q.translate(-rect[0] * px, H + rect[1] * px); q.rotate(-turn); q.translate(x * px, -y * px); q.rotate(-(s.turn || 0)); q.scale(k, k); q.lineJoin = 'round'
      w.letters.forEach((l, i) => { const path = s.dot && i === w.letters.length - 1 ? without(l, [hole[0] / 1000, 0]) : l.path; q.save(); q.translate(l.x, (s.rise?.[i] || 0) * -1000); if (q === g2) { const a = s.at[i], b = a + (s.over ?? .05), v = t => { const u = Math.round(clamp(t / 3.2) * 255); return `rgb(${u},${u},${u})` }, r = q.createLinearGradient(0, 0, l.w, 0); r.addColorStop(0, v(a)); r.addColorStop(1, v(b)); q.fillStyle = q.strokeStyle = r } else q.fillStyle = q.strokeStyle = '#fff'
        q.lineWidth = (fat || 0) / k + (s.bleed ?? .004) * 2000; q.fill(path); q.stroke(path); q.restore() }); q.restore() } }
  const a = g.getImageData(0, 0, W, H), b = g2.getImageData(0, 0, W, H).data; for (let i = 0; i < b.length; i += 4) { a.data[i + 1] = b[i]; a.data[i + 2] = 0 } g.putImageData(a, 0, 0); words[id] = { tex: texture(c, { one: false, aniso: 8 }), rect, at }; c.width = c.height = c2.width = c2.height = 1
}
export function load(list) {
  if (!ready) {
    cv = canvas(16, 9); gl = cv.getContext('webgl2', { antialias: false, alpha: false, preserveDrawingBuffer: true }); gl.getExtension('EXT_color_buffer_float'); gl.getExtension('OES_texture_float_linear')
    prog = { land: make(VS, FS), sky: make(SKYV, SKYF), ball: make(BALLV, BALLF), pend: make(PENDV, PENDF), post: make(POSTV, POSTF) }
    const nx = 360, ny = 340, v = new Float32Array(2 * (nx + 1) * (ny + 1)); let i = 0; for (let y = 0; y <= ny; y++) for (let x = 0; x <= nx; x++) { v[i++] = x / nx; v[i++] = y / ny }
    const idx = new Uint32Array(6 * nx * ny); i = 0; for (let x = nx - 1; x >= 0; x--) for (let y = 0; y < ny; y++) { const a = y * (nx + 1) + x, b = a + 1, c = a + nx + 1, d = c + 1; idx.set([a, b, c, b, d, c], i); i += 6 } count = idx.length
    const buf = (data, target, ix) => { const b = gl.createBuffer(); gl.bindBuffer(target, b); gl.bufferData(target, data, gl.STATIC_DRAW); if (!ix) { gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0) } }
    vao = gl.createVertexArray(); gl.bindVertexArray(vao); buf(v, gl.ARRAY_BUFFER); buf(idx, gl.ELEMENT_ARRAY_BUFFER, true)
    tex.quad = gl.createVertexArray(); gl.bindVertexArray(tex.quad); buf(new Float32Array([0, 0, 1, 0, 0, 1, 1, 0, 1, 1, 0, 1]), gl.ARRAY_BUFFER)
    tex.none = texture(canvas(2, 2)); tex.fibre = texture(fibres(), { repeat: true, aniso: 4 }); const sheet = notes(); tex.notes = texture(sheet, { aniso: 8 }); sheet.width = sheet.height = 1; ready = true // the big canvas goes back at once: memory is short
  }
  for (const [id, w] of Object.entries(list || {})) if (!words[id]) setWord(id, w.text, w)
}
function target(w, h) {
  if (size[0] === w && size[1] === h) return; size = [w, h]; cv.width = w; cv.height = h
  if (fbo) { gl.deleteFramebuffer(fbo.ms); gl.deleteFramebuffer(fbo.one); gl.deleteRenderbuffer(fbo.c); gl.deleteRenderbuffer(fbo.d); gl.deleteTexture(fbo.t) }
  const rb = f => { const r = gl.createRenderbuffer(); gl.bindRenderbuffer(gl.RENDERBUFFER, r); gl.renderbufferStorageMultisample(gl.RENDERBUFFER, opt.ms, f, w, h); return r }
  fbo = { c: rb(gl.RGBA16F), d: rb(gl.DEPTH_COMPONENT32F), ms: gl.createFramebuffer(), one: gl.createFramebuffer(), t: gl.createTexture() }
  gl.bindFramebuffer(gl.FRAMEBUFFER, fbo.ms); gl.framebufferRenderbuffer(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.RENDERBUFFER, fbo.c); gl.framebufferRenderbuffer(gl.FRAMEBUFFER, gl.DEPTH_ATTACHMENT, gl.RENDERBUFFER, fbo.d)
  gl.bindTexture(gl.TEXTURE_2D, fbo.t); gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA16F, w, h, 0, gl.RGBA, gl.HALF_FLOAT, null); for (const [a, b] of [[gl.TEXTURE_MIN_FILTER, gl.LINEAR], [gl.TEXTURE_MAG_FILTER, gl.LINEAR], [gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE], [gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE]]) gl.texParameteri(gl.TEXTURE_2D, a, b)
  gl.bindFramebuffer(gl.FRAMEBUFFER, fbo.one); gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, fbo.t, 0)
}
const sub = (a, b) => a.map((v, i) => v - b[i]), dot = (a, b) => a.reduce((s, v, i) => s + v * b[i], 0), cross = (a, b) => [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]], unit = a => { const l = Math.hypot(...a); return a.map(v => v / l) }
const sm = (a, b, x) => { const k = clamp((x - a) / (b - a)); return k * k * (3 - 2 * k) }, crest = x => Math.exp(Math.sin(x) - 1)
/** Height of the hills at s, y (the same formula as in the shader). */
export function hillAt(s, y, { amp, time, shore, wave }) {
  const va = sm(1, 26, Math.abs(y - 2 * Math.sin(s * .031)))
  return amp * sm(shore, shore + 34, s) * (wave[1] * crest(s * wave[0] + wave[2] + Math.PI / 2 + .9 * Math.sin(y * .05) * va) + 4.6 * crest(s * .061 + y * .088 + 1.3 - time * .35) * va + 3.8 * crest(s * .043 - y * .137 + 4.1) * va + .2 * Math.sin(s * .33 + y * .21) * (.3 + va) + .1 * Math.sin(s * .52 - y * .61 + 2))
}
export const lineY = s => { const k = sm(6, 70, s); return -.175 + k * (1.9 * Math.sin(s * .052 - .4) + .8 * Math.sin(s * .021 + 1)) }
/** The camera: right, up, forward and the matrix. f = pixels at 1080 high. */
export function camera({ eye, look, roll = 0, f = FOCAL, near = .08, far = 4000, shift = [0, 0] }) {
  const fwd = unit(sub(look, eye)); let r = unit(cross(fwd, [0, 0, 1])), u = cross(r, fwd); const c = Math.cos(roll), s = Math.sin(roll);[r, u] = [r.map((v, i) => v * c + u[i] * s), u.map((v, i) => v * c - r[i] * s)]
  const X = f / 960, Y = f / 540, A = (far + near) / (near - far), B = 2 * far * near / (near - far), n = fwd.map(v => -v)
  const V = [r[0], u[0], n[0], 0, r[1], u[1], n[1], 0, r[2], u[2], n[2], 0, -dot(r, eye), -dot(u, eye), -dot(n, eye), 1], P = [X, 0, 0, 0, 0, Y, 0, 0, -shift[0], -shift[1], A, -1, 0, 0, B, 0]
  const m = new Float32Array(16); for (let i = 0; i < 4; i++) for (let j = 0; j < 4; j++) for (let k = 0; k < 4; k++) m[j * 4 + i] += P[k * 4 + i] * V[j * 4 + k]
  // for the sky: from the picture to a direction
  const a = 1 / X, b = 1 / Y, cols = [r.map(v => v * a), u.map(v => v * b), [0, 0, 0], fwd.map((v, i) => v - shift[0] * a * r[i] - shift[1] * b * u[i])]
  return { m, r, u, fwd, eye, f, sky: cols }
}
let fineNow = null
const NONE = { rect: [0, 0, 1, 1], tex: null }
/** Draws the land as p says (see the scenes) and returns the canvas. */
export function draw(p, w = 1920, h = 1080) {
  target(w, h); const cam = p.cam, A = p.a ? words[p.a.id] : NONE, B = p.b ? words[p.b.id] : NONE
  const vals = { amp: 0, time: 0, curl: 0, curlR: 7, twist: 0, wave: [.2, 3, 0], pulse: [0, 0], spin: 0, matte: 0, shore: 6, eye: cam.eye, vp: cam.m, fwd: cam.fwd, right: cam.r, upv: cam.u, grid: [cam.eye[0] - 40, 420, 2.4, 40], spread: .9,
    sun: [0, 0, 1], lampCol: [1, 1, 1], skyCol: [.3, .3, .3], haze: [.8, .8, .8], hazeSun: [1, 1, 1], inkCol: [0, 0, 0], fogNear: 40, fogDen: .012, lampFall: 0, lampAt: [0, 0], exposure: 1, skyUp: 1,
    fibre: tex.fibre, notes: tex.notes, wordA: A.tex, wordB: B.tex, rectA: A.rect, rectB: B.rect, goA: p.a ? [p.a.go, p.a.rag ?? .8] : [0, 0], goB: p.b ? [p.b.go, p.b.rag ?? .8] : [0, 0], wetA: p.a?.wet ?? 0, wetB: p.b?.wet ?? 0,
    sayPic: p.say ? words[p.say.id].tex : null, sayRect: p.say ? words[p.say.id].rect : [0, 0, 1, 1], sayGo: p.say ? [p.say.now, p.say.drain, p.say.since, 1] : [0, 0, 0, 0], sayOut: p.say?.out ?? 0, shake: 0, bend: [0, 0],
    rough: 1, relief: 1, ruleGo: -1000, noteGo: -1000, lineGo: -1000, lineFrom: 0, sheen: 1, spat: 0, lineW: .05, streak: 0, ball: [0, 0, 0, 0], flat_: 1, soft: 0, gloss: 1, veil: 0, pull: [0, 0, 1, 0], px: 0, dof: [10, 0, 0], time2: 0, ...p }
  const near = Math.hypot(...sub(vals.ball.slice(0, 3), cam.eye)); vals.px = near / (cam.f * h / 1080)
  gl.bindFramebuffer(gl.FRAMEBUFFER, fbo.ms); gl.viewport(0, 0, w, h); gl.enable(gl.DEPTH_TEST); gl.depthFunc(gl.LEQUAL); gl.disable(gl.BLEND); gl.clearColor(0, 0, 0, 0); gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT)
  if (p.fine !== fineNow) { fineNow = p.fine; const x = gl.getExtension('EXT_texture_filter_anisotropic'); gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, tex.fibre); if (x) gl.texParameterf(gl.TEXTURE_2D, x.TEXTURE_MAX_ANISOTROPY_EXT, p.fine ? 4 : 1) }
  gl.bindVertexArray(vao); use(prog.land, vals); if (!opt.off.land) gl.drawElements(gl.TRIANGLES, count, gl.UNSIGNED_INT, 0)
  gl.bindVertexArray(tex.quad); const s = cam.sky; use(prog.sky, { ...vals, sr: s[0], su: s[1], sf: s[3] }); gl.drawArrays(gl.TRIANGLES, 0, 3)
  if (vals.ball[3] > 0 && !opt.off.ball) { gl.enable(gl.BLEND); gl.blendFuncSeparate(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA, gl.ZERO, gl.ONE_MINUS_SRC_ALPHA); gl.depthMask(false); use(vals.neck ? prog.pend : prog.ball, vals); gl.drawArrays(gl.TRIANGLES, 0, 6); gl.depthMask(true); gl.disable(gl.BLEND) }
  gl.disable(gl.DEPTH_TEST); gl.bindFramebuffer(gl.READ_FRAMEBUFFER, fbo.ms); gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, fbo.one); gl.blitFramebuffer(0, 0, w, h, 0, 0, w, h, gl.COLOR_BUFFER_BIT, gl.NEAREST)
  gl.bindFramebuffer(gl.FRAMEBUFFER, null); gl.viewport(0, 0, w, h); use(prog.post, { pic: fbo.t, res: [w, h], maxc: vals.dof[2], unit: h / 1080, time: vals.time }); gl.drawArrays(gl.TRIANGLES, 0, 3)
  return cv
}
/** For measuring: how finely slanted textures are read. */
export function aniso(n, f) { const x = gl.getExtension('EXT_texture_filter_anisotropic'); for (const [t, v] of [[tex.notes, n], [tex.fibre, f]]) { gl.bindTexture(gl.TEXTURE_2D, t); gl.texParameterf(gl.TEXTURE_2D, x.TEXTURE_MAX_ANISOTROPY_EXT, v) } }
