// The owner's lines of handwriting as textures for lib/stage.js: sharp, and in five steps out of focus (as a lens does it: discs, not a haze).
import { drawHand, hand } from './hand.js'
import * as st from './stage.js'
export const LEVELS = [0, .5, 1, 2, 4, 8]         // radius of the blur in units of the handwriting (a small letter is about 5 high)
/** items: [{name, from, to, without}] parts of lines (without = a path in the line's units that is left out); cells are laid out in `cols` columns. ppu = pixels a unit, wide/high = size of a cell in units, base = where the writing line lies in it. */
export function sheet(items, { ppu = 6, wide = 512, high = 52, base = 29, cols = 2, width = 1.5 } = {}) {
  const { gl } = st.stage(16, 16), rows = Math.ceil(items.length / cols), c = document.createElement('canvas'); c.width = cols * wide * ppu; c.height = rows * high * ppu
  const q = c.getContext('2d', { willReadFrequently: true }); q.fillStyle = '#000'; q.fillRect(0, 0, c.width, c.height)
  const pad = 9; items.forEach((it, i) => { q.save(); q.beginPath(); q.rect((i % cols) * wide * ppu, (i / cols | 0) * high * ppu, wide * ppu, high * ppu); q.clip(); drawHand(q, it.name, { x: ((i % cols) * wide + pad - (it.from || 0)) * ppu, y: ((i / cols | 0) * high + base) * ppu, scale: ppu, color: '#fff', width }); if (it.without) { q.translate(((i % cols) * wide + pad - (it.from || 0)) * ppu, ((i / cols | 0) * high + base) * ppu); q.scale(ppu, ppu); q.fillStyle = q.strokeStyle = '#000'; q.lineWidth = .9; q.fill(it.without); q.stroke(it.without) } q.restore() })
  const sharp = st.mask(c, c.width, c.height, { mips: true }); c.width = c.height = 1
  const lv = [sharp]; const down = [1, 2, 2, 4, 8, 8]
  for (let i = 1; i < 6; i++) lv.push(st.outOfFocus(sharp, LEVELS[i] * ppu, down[i], [0, 12, 18, 30, 44, 64][i]))
  const u = { t0: lv[0], t1: lv[1], t2: lv[2], t3: lv[3], t4: lv[4], t5: lv[5], cell: [cols, rows, wide, high], place: [pad, base, ppu] }
  return { u, items, w: items.map(it => (it.to ?? hand(it.name).w) - (it.from || 0)) }
}
/** GLSL for the vertex side: uvOf(index, units along the line, units below the line). */
export const VERT = `uniform vec4 cell; uniform vec3 place;
vec2 uvOf(float i, vec2 q){ float c=mod(i,cell.x), r=floor(i/cell.x+.001); return vec2((c*cell.z+place.x+q.x)/(cell.x*cell.z), (r*cell.w+place.y+q.y)/(cell.y*cell.w)); }
`
/** GLSL for the fragment side: ink(uv, c) = how much ink lies here when it is out of focus by c units. */
export const FRAG = `uniform sampler2D t0,t1,t2,t3,t4,t5; uniform vec4 cell; uniform vec3 place;
float ink(vec2 uv, float c){ vec2 size=vec2(cell.x*cell.z,cell.y*cell.w)*place.z; vec2 dx=dFdx(uv)*size, dy=dFdy(uv)*size; float foot=sqrt(max(dot(dx,dx),dot(dy,dy)));
  float a=texture(t0,uv,-.35).r; if(foot<1.) a=clamp((a-.5)/max(foot,.12)+.5,0.,1.);
  float l=c<.5?c*2.:min(2.+log2(c),5.); if(l<=0.) return a; float b1=textureLod(t1,uv,0.).r; if(l<1.) return mix(a,b1,l);
  float b2=textureLod(t2,uv,0.).r; if(l<2.) return mix(b1,b2,l-1.); float b3=textureLod(t3,uv,0.).r; if(l<3.) return mix(b2,b3,l-2.);
  float b4=textureLod(t4,uv,0.).r; if(l<4.) return mix(b3,b4,l-3.); return mix(b4,textureLod(t5,uv,0.).r,l-4.); }
`
