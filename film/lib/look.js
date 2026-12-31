// What lies over the whole film: paper, and the last pass that makes it look photographed.
import * as gl from './gl.js'
import { W, H } from './base.js'
let tile
const FIBRE = `
void main(){ vec2 q=uv*res; float f=0.;
  for(int i=0;i<4;i++){ float a=float(i)*.83+.3; mat2 m=mat2(cos(a),-sin(a),sin(a),cos(a)); vec2 z=m*q; f+=noise(vec2(z.x*.018,z.y*.33)+float(i)*31.)*.25; }
  float c=noise(q*.045)*.5+noise(q*.11)*.3+noise(q*.6)*.2; float v=.5+(f-.5)*.55+(c-.5)*.5; o=vec4(vec3(v),1.); }`
const SHEET = `uniform sampler2D fibre; uniform vec3 paper; uniform vec2 light, move; uniform float rough, zoom, dim;
void main(){ vec2 px=(uv-.5)*res/zoom+move; vec2 q=px/vec2(1024.); vec2 e=vec2(1.3/1024.,0.);
  float a=texture(fibre,q).r, dx=texture(fibre,q+e).r-a, dy=texture(fibre,q+e.yx).r-a;
  vec2 l=uv-light; float far=length(l*vec2(res.x/res.y,1.)); vec2 d=normalize(l+1e-4);
  float relief=dot(vec2(dx,dy),d)*rough*2.4; float fall=1.055-.13*smoothstep(0.,1.5,far);
  vec3 c=paper*(fall+relief*.42+(a-.5)*rough*.07); c=mix(c,c*vec3(.972,.976,1.),smoothstep(.2,1.6,far)); o=vec4(c*(1.-dim),1.); }`
/** Fills the picture with paper: light = where the lamp is (0..1, may lie outside), move = pixels the sheet has moved, zoom = how near, rough 0..2. */
export function paper(g, { color = [.953, .949, .929], light = [.22, 1.12], move = [0, 0], zoom = 1, rough = 1, dim = 0 } = {}) {
  if (!tile) { const c = gl.run(FIBRE, {}, 1024, 1024); tile = document.createElement('canvas'); tile.width = tile.height = 1024; const k = tile.getContext('2d'); k.drawImage(c, 0, 0)
    // make its edges meet: fade in a copy moved by half
    const m = document.createElement('canvas'); m.width = m.height = 1024; const q = m.getContext('2d'); for (const x of [-512, 512]) for (const y of [-512, 512]) q.drawImage(c, x, y); q.globalCompositeOperation = 'destination-in'; const r = q.createRadialGradient(512, 512, 330, 512, 512, 500); r.addColorStop(0, 'transparent'); r.addColorStop(1, '#000'); q.fillStyle = r; q.fillRect(0, 0, 1024, 1024); k.drawImage(m, 0, 0) }
  g.drawImage(gl.run(SHEET, { fibre: { image: tile, still: true, repeat: true }, paper: color, light, move, zoom, rough, dim }), 0, 0, W, H)
}
const POST = `uniform sampler2D pic, soft; uniform float grain, vignette, bloom, fringe, fade, warm; uniform vec3 to;
vec3 at(vec2 u){ return texture(pic,u).rgb; }
void main(){ vec2 c=uv-.5; float r=dot(c,c); vec2 s=c*r*fringe*.012; vec3 k=vec3(at(uv+s).r,at(uv).g,at(uv-s).b);
  vec3 b=texture(soft,uv).rgb; k+=max(b-.62,0.)*bloom*1.5*(1.-k); 
  k*=1.-vignette*smoothstep(.12,.62,r*1.35); k*=mix(vec3(1.),vec3(1.03,1.,.955),warm);
  vec2 q=floor(uv*res/res.y*1080.); float n=hash(q+floor(t*24.)*vec2(37.,17.))+hash(q*1.0+floor(t*24.)*vec2(11.,71.)+5.)-1.; float lum=dot(k,vec3(.3,.6,.1)); k+=n*grain*mix(.55,1.,1.-abs(lum*2.-1.));
  k=mix(k,to,fade); o=vec4(k,1.); }`
/** The last pass. look: grain .045, vignette .22, bloom .35, fringe 1, warm 0..1, fade 0..1 to the colour `to`. */
export function finish(out, pic, soft, look, t) { out.drawImage(gl.run(POST, { pic, soft, t, to: [0, 0, 0], ...look }, pic.width, pic.height), 0, 0) }
