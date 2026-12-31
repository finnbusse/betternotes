// The drop of ink itself, hanging in a dark room. drop(g, t, { x, y, r }) draws it with its middle at x, y (units of the picture), r = its radius; a = how much of it is
// there, light = how bright the room is (0 = a black round, 1 = night with a window). It turns by itself with t. Made for `breath`; free for everybody.
import { hash2 } from './base.js'
import { drawHand, hand } from './hand.js'
import * as gl from './gl.js'
// A drop of ink as a lens sees it from very near: skin that mirrors a dark room with one tall window, behind it blue that swallows the light, and in the blue the writing.
const DROP = `uniform float turn, wob, wob2, lit, fall, inside, ap; uniform vec3 pen; uniform sampler2D notes;
mat3 rot; const vec3 WD=vec3(.720,.440,-.420);
float rad(vec3 n){ vec3 q=n*rot; return 1.+wob*(1.5*n.y*n.y-.5)+wob2*(n.y*n.y*n.y*2.5-1.5*n.y)+.020*(noise3(q*1.7+3.)-.5)*2.+.007*(noise3(q*4.1+9.)-.5)*2.; }
float sd(vec3 p){ float l=length(p); return l-rad(p/l); }
vec3 nor(vec3 p){ vec2 e=vec2(.004,0.); float d=sd(p); return normalize(vec3(sd(p+e.xyy)-d,sd(p+e.yxy)-d,sd(p+e.yyx)-d)); }
float box(vec2 p, vec2 b, float s){ vec2 d=abs(p)-b; return (1.-smoothstep(-s,s,d.x))*(1.-smoothstep(-s,s,d.y)); }
// the room: night, a tall window with its cross behind on the right, a door that stands open a hand's breadth on the left, a table with a sheet of paper
vec3 room(vec3 d, float soft){ vec3 c=vec3(.0030,.0040,.0070)*(1.+.8*d.y);
  vec3 w=normalize(WD), r=normalize(cross(vec3(0.,1.,0.),w)), u=cross(w,r); float k=dot(d,w);
  if(k>.05){ vec2 q=vec2(dot(d,r),dot(d,u))/k; float g=box(q,vec2(.30,.70),.03+soft); g*=1.-.93*box(q,vec2(.013,.9),.010+soft); g*=1.-.93*box(q-vec2(0.,.20),vec2(.5,.012),.010+soft);
    float sky=mix(.20,1.,smoothstep(-.75,.75,q.y))*(.72+.56*noise(q*vec2(2.6,3.4)+4.)); c+=g*sky*mix(vec3(.42,.58,.95),vec3(.84,.92,1.),sky)*15.; c+=vec3(.10,.14,.22)*exp(-dot(q,q)*1.3)*.55; }
  vec3 w2=normalize(vec3(-.94,.02,-.40)); float k2=dot(d,w2); if(k2>.05){ vec2 q=vec2(d.x*w2.z-d.z*w2.x,d.y-w2.y*k2)/k2; c+=box(q,vec2(.020,.75),.014+soft)*vec3(.50,.66,1.)*3.4*smoothstep(-.9,.7,q.y); }
  if(d.y<-.18){ vec2 q=d.xz/-d.y; float fall=1./(1.+dot(q-vec2(1.4,-1.),q-vec2(1.4,-1.))*.5); c+=vec3(.028,.038,.060)*fall; mat2 m=mat2(.93,-.36,.36,.93); c+=box(m*(q-vec2(.55,-.55)),vec2(.42,.6),.04)*vec3(.24,.30,.40)*fall*1.1; }
  // his writing, a line of light on its left; while it falls, the brightness that comes up from below
  float h=smoothstep(.0,-.5,d.x); c+=lit*h*vec3(.80,.90,1.)*24.*exp(-pow((d.y-.06)/.085,2.)-pow(d.z/.20,2.)); c+=pen.z*vec3(1.)*70.*exp(-900.*(1.-dot(d,normalize(vec3(pen.xy,.10)))));
  c+=fall*vec3(.75,.86,1.)*smoothstep(-.55,-1.,d.y)*3.; return c; }
mat3 ry(float a){ return mat3(cos(a),0.,sin(a),0.,1.,0.,-sin(a),0.,cos(a)); } mat3 rx(float a){ return mat3(1.,0.,0.,0.,cos(a),sin(a),0.,-sin(a),cos(a)); } mat3 rz(float a){ return mat3(cos(a),sin(a),0.,-sin(a),cos(a),0.,0.,0.,1.); }
void main(){ vec2 p=(uv*2.-1.)*1.30; rot=rx(.30)*ry(turn); mat3 sh[2]=mat3[2](rx(.30)*rz(.16)*ry(turn),rx(.10)*rz(-.42)*ry(-turn*.7+2.));
  vec3 col=vec3(0.); float al=0.; const int AA=2; float px=2.6/res.x; const vec3 ABS=vec3(2.9,1.9,.55);
  for(int a=0;a<AA*AA;a++){ vec2 o2=(vec2(a%AA,a/AA)+.5)/float(AA)-.5; vec2 q=p+o2*px; vec3 rd=normalize(vec3(q*.10,-1.)), ro=vec3(q*.90,1.0); ro-=rd*1.;
    float b=dot(ro,rd), c2=dot(ro,ro)-1.20*1.20, h=b*b-c2; if(h<0.) continue; float s=-b-sqrt(h); vec3 x=ro+rd*s; bool hit=false;
    for(int i=0;i<30;i++){ float d=sd(x); if(d<.0008){ hit=true; break; } x+=rd*max(d*.8,.0012); if(dot(x,rd)>.55) break; }
    if(!hit) continue; al+=1.; vec3 n=nor(x); float co=clamp(-dot(rd,n),0.,1.), F=.021+.979*pow(1.-co,5.);
    vec3 c=room(reflect(rd,n),.022)*F;
    vec3 v=refract(rd,n,1./1.335); float bb=dot(x,v), len=max(-2.*bb*.985,.02); vec3 y=x+v*len; y+=v*(-sd(y))*.7; len=length(y-x);
    vec3 m=-nor(y); vec3 ou=refract(v,m,1.335); float co2=clamp(-dot(v,m),0.,1.); float F2=dot(ou,ou)<.5?1.:.021+.979*pow(1.-co2,5.);
    // the blue is not even: heavy ink turns slowly in it
    float dens=0.; for(int i=0;i<5;i++){ vec3 z=(x+v*len*(float(i)+.5)/5.)*rot; dens+=fbm3(z*2.1+vec3(0.,t*.05,1.)); } dens/=5.; dens=.45+2.9*smoothstep(.36,.66,dens);
    vec3 ab=exp(-len*dens*ABS); vec3 th=dot(ou,ou)<.5?vec3(0.):room(ou,.03)*(1.-F2); vec3 back=reflect(v,m); vec3 y2=y+back*max(-2.*dot(y,back),.0); vec3 o3=refract(back,-normalize(y2),1.335); if(dot(o3,o3)>.5) th+=room(o3,.05)*F2*.6*exp(-length(y2-y)*dens*ABS);
    c+=th*ab*vec3(.55,.72,1.)*.40;
    // light that has gone astray in the ink: strongest opposite the window, where the drop gathers it
    vec3 g=normalize(vec3(-.66,-.46,.30)); float gl=pow(clamp(dot(n,g)*.5+.5,0.,1.),9.); c+=vec3(.012,.040,.200)*gl*(1.15-.65*smoothstep(.2,1.6,dens)); c+=vec3(.0015,.0035,.013); c+=lit*vec3(.030,.085,.46)*(pow(clamp(dot(n,normalize(vec3(.88,-.10,.30)))*.5+.5,0.,1.),5.)*1.15+.10);
    // everything that was written: two shells of handwriting, turning against each other; the light finds only some of it
    for(int i=0;i<2;i++){ float R=.88-.25*float(i); float B=dot(x,v), C=dot(x,x)-R*R, D=B*B-C; if(D<0.) continue; float e=sqrt(D);
      for(int j=0;j<2;j++){ float s2=-B+(j==0?-e:e); vec3 wp=normalize(x+v*s2), z=wp*sh[i]; vec2 tc=vec2(fract(atan(z.x,z.z)/6.2831853+.5+float(i)*.37), asin(clamp(z.y,-1.,1.))/3.14159+.5);
        float w=textureLod(notes,tc,0.).a, edge=smoothstep(.99,.7,abs(z.y));
        float key=.10+1.25*pow(clamp(dot(wp,g)*.5+.5,0.,1.),3.5)+.55*pow(clamp(dot(wp,normalize(vec3(.8,.5,.1))),0.,1.),3.); key*=.35+1.3*smoothstep(.35,.62,fbm3(z*1.6+vec3(t*.06,2.,7.)));
        c+=inside*w*edge*key*exp(-s2*dens*ABS*vec3(.55,.55,.5))*vec3(.26,.42,.98)*(j==0?.42:.26)*(i==0?1.:.6); } }
    col+=c; }
  col/=float(AA*AA); al/=float(AA*AA); col=1.-exp(-col*ap); o=vec4(pow(col,vec3(1./2.2)),al); }`
let notes
// the sheet that is wound into the drop: lines of his notes
function sheet() {
  if (notes) return notes
  notes = document.createElement('canvas'); notes.width = 2048; notes.height = 1024; const g = notes.getContext('2d'); let k = 0
  for (let row = 0; row < 14; row++) { let x = -hash2(row, 4) * 300; while (x < 2048) { const n = `line${String(Math.floor(hash2(k++, 8) * 47)).padStart(2, '0')}`, h = hand(n); if (!h) continue; drawHand(g, n, { x, y: 78 + row * 69 + 14 * (hash2(k, 9) - .5), scale: 3.9, width: 1.25, color: '#fff', a: .35 + .65 * hash2(k, 10) }); x += h.w * 3.9 + 90 + 260 * hash2(k, 11) ** 2 } }
  return notes
}
export function drop(g, t, { x = 960, y = 540, r = 128, a = 1, light = 1, wob = .008, wob2 = .01, lit = 0, pen = [-1, 0, 0], fall = 0, inside = 1 } = {}) {
  const real = r * 2.6 * g.getTransform().a, size = Math.min(720, Math.max(96, Math.ceil(real / 32) * 32))
  const c = gl.run(DROP, { t, turn: t * .32, wob, wob2, lit, pen, fall, inside, ap: 1.7 * light, notes: { image: sheet(), still: true } }, size, size)
  g.save(); g.globalAlpha *= a; g.drawImage(c, x - r * 1.3, y - r * 1.3, r * 2.6, r * 2.6); g.restore()
}
