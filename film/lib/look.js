// What lies over the whole film: paper, and the last pass that makes it look photographed.
import * as gl from './gl.js'
import { W, H } from './base.js'
let tile
const FIBRE = `
float fib(vec2 q){ float f=0.;
  for(int i=0;i<4;i++){ float a=float(i)*.83+.3; mat2 m=mat2(cos(a),-sin(a),sin(a),cos(a)); vec2 z=m*q; f+=noise(vec2(z.x*.018,z.y*.33)+float(i)*31.)*.25; }
  float c=noise(q*.045)*.5+noise(q*.11)*.3+noise(q*.6)*.2; return (f-.5)*.55+(c-.5)*.5; }
// its edges meet: four sheets run into each other over the whole tile, as strong everywhere
void main(){ vec2 q=uv*res, n=res*vec2(1.,0.); vec4 w=vec4((1.-uv.x)*(1.-uv.y),uv.x*(1.-uv.y),(1.-uv.x)*uv.y,uv.x*uv.y);
  float v=dot(w,vec4(fib(q+res),fib(q+n.yx),fib(q+n.xy),fib(q)))/length(w); o=vec4(vec3(.5+v),1.); }`
const SHEET = `uniform sampler2D fibre; uniform vec3 paper; uniform vec2 light, move; uniform float rough, zoom, dim;
void main(){ vec2 px=(uv-.5)*res/zoom+move; vec2 q=px/vec2(1024.); vec2 e=vec2(1.3/1024.,0.);
  float a=texture(fibre,q).r, dx=texture(fibre,q+e).r-a, dy=texture(fibre,q+e.yx).r-a;
  vec2 l=uv-light; float far=length(l*vec2(res.x/res.y,1.)); vec2 d=normalize(l+1e-4);
  float relief=dot(vec2(dx,dy),d)*rough*2.4; float fall=1.055-.13*smoothstep(0.,1.5,far);
  vec3 c=paper*(fall+relief*.42+(a-.5)*rough*.07); c=mix(c,c*vec3(.972,.976,1.),smoothstep(.2,1.6,far)); o=vec4(c*(1.-dim),1.); }`
/** Fills the picture with paper: light = where the lamp is (0..1, may lie outside), move = pixels the sheet has moved, zoom = how near, rough 0..2. */
export function paper(g, { color = [.953, .949, .929], light = [.22, 1.12], move = [0, 0], zoom = 1, rough = 1, dim = 0 } = {}) {
  if (!tile) { const c = gl.run(FIBRE, {}, 1024, 1024); tile = document.createElement('canvas'); tile.width = tile.height = 1024; const k = tile.getContext('2d'); k.drawImage(c, 0, 0) }
  g.drawImage(gl.run(SHEET, { fibre: { image: tile, still: true, repeat: true }, paper: color, light, move, zoom, rough, dim }), 0, 0, W, H)
}
const POST = `uniform sampler2D pic, soft; uniform float grain, vignette, bloom, fringe, fade, warm, shot; uniform vec3 to;
vec3 at(vec2 u){ return texture(pic,u).rgb; }
void main(){ vec2 c=uv-.5; float r=dot(c,c); vec2 s=c*r*fringe*.012; vec3 k=vec3(at(uv+s).r,at(uv).g,at(uv-s).b);
  vec3 b=texture(soft,uv).rgb; k+=max(b-.62,0.)*bloom*1.5*(1.-k); 
  k*=1.-vignette*smoothstep(.12,.62,r*1.35); k*=mix(vec3(1.),vec3(1.03,1.,.955),warm);
  vec2 q=floor(uv*res/res.y*1080.); float n=hash(q+shot*vec2(37.,17.))+hash(q*1.0+shot*vec2(11.,71.)+5.)-1.; float lum=dot(k,vec3(.3,.6,.1)); k+=n*grain*mix(.55,1.,1.-abs(lum*2.-1.));
  k=mix(k,to,fade); o=vec4(k,1.); }`
/** The last pass. look: grain .045, vignette .22, bloom .35, fringe 1, warm 0..1, fade 0..1 to the colour `to`. */
/** shot = the number of the grain: a new one 30 times a second of what is seen, however fast the film's own clock runs. */
export function finish(out, pic, soft, look, t, shot = Math.floor(t * 30 + .01)) { out.drawImage(gl.run(POST, { pic, soft, t, shot: shot % 997, to: [0, 0, 0], ...look }, pic.width, pic.height), 0, 0) }
