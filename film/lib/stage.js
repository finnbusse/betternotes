// A second WebGL stage for things in space: many quads or points at once (lib/gl.js is for shaders over the whole picture). One context for all
// who use it; draw the canvas at once after a pass (g.drawImage(stage.canvas, 0, 0, W, H)). Colours are premultiplied, the background is empty.
let gl, canvas; const programs = new Map()
export function stage(w, h) {
  if (!gl) { canvas = document.createElement('canvas'); gl = canvas.getContext('webgl2', { premultipliedAlpha: true, preserveDrawingBuffer: true, antialias: false, depth: false }); if (!gl) throw Error('no webgl2') }
  if (w && (canvas.width !== w || canvas.height !== h)) { canvas.width = w; canvas.height = h }
  gl.bindFramebuffer(gl.FRAMEBUFFER, null); gl.viewport(0, 0, canvas.width, canvas.height)
  return { gl, canvas }
}
export function program(vs, fs) {
  const key = vs + '\u0001' + fs; let p = programs.get(key); if (p) return p
  const make = (type, s) => { const x = gl.createShader(type); gl.shaderSource(x, '#version 300 es\nprecision highp float; precision highp int; precision highp sampler2D;\n' + s); gl.compileShader(x); if (!gl.getShaderParameter(x, gl.COMPILE_STATUS)) throw Error(gl.getShaderInfoLog(x) + '\n' + s.split('\n').map((l, i) => (i + 3) + ' ' + l).join('\n').slice(0, 5000)); return x }
  p = gl.createProgram(); gl.attachShader(p, make(gl.VERTEX_SHADER, vs)); gl.attachShader(p, make(gl.FRAGMENT_SHADER, fs)); gl.linkProgram(p); if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw Error(gl.getProgramInfoLog(p))
  const u = {}; for (let i = 0; i < gl.getProgramParameter(p, gl.ACTIVE_UNIFORMS); i++) { const a = gl.getActiveUniform(p, i), n = a.name.replace('[0]', ''); u[n] = { at: gl.getUniformLocation(p, a.name), type: a.type } }
  p.u = u; programs.set(key, p); return p
}
/** Sets uniforms by name: number, array (vec or mat), or a texture ({tx}). */
export function uniforms(p, o) {
  gl.useProgram(p); let unit = 0
  for (const [n, v] of Object.entries(o)) {
    const u = p.u[n]; if (!u) continue
    if (v && v.tx) { gl.activeTexture(gl.TEXTURE0 + unit); gl.bindTexture(gl.TEXTURE_2D, v.tx); gl.uniform1i(u.at, unit++) }
    else if (u.type === gl.FLOAT) typeof v === 'number' ? gl.uniform1f(u.at, v) : gl.uniform1fv(u.at, v)
    else if (u.type === gl.INT || u.type === gl.BOOL) gl.uniform1i(u.at, v)
    else if (u.type === gl.FLOAT_VEC2) gl.uniform2fv(u.at, v)
    else if (u.type === gl.FLOAT_VEC3) gl.uniform3fv(u.at, v)
    else if (u.type === gl.FLOAT_VEC4) gl.uniform4fv(u.at, v)
    else if (u.type === gl.FLOAT_MAT3) gl.uniformMatrix3fv(u.at, false, v)
    else if (u.type === gl.FLOAT_MAT4) gl.uniformMatrix4fv(u.at, false, v)
  }
}
/** One-channel texture out of a canvas (its red), or an empty one to be drawn into. */
export function mask(src, w, h, { mips = false } = {}) {
  const tx = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, tx); gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false); gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, true); gl.pixelStorei(gl.UNPACK_ALIGNMENT, 1)
  if (src) gl.texImage2D(gl.TEXTURE_2D, 0, gl.R8, gl.RED, gl.UNSIGNED_BYTE, src); else gl.texImage2D(gl.TEXTURE_2D, 0, gl.R8, w, h, 0, gl.RED, gl.UNSIGNED_BYTE, null)
  if (mips) gl.generateMipmap(gl.TEXTURE_2D)
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, mips ? gl.LINEAR_MIPMAP_LINEAR : gl.LINEAR); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE)
  return { tx, w, h }
}
const FULL = `out vec2 uv; void main(){ vec2 p=vec2(gl_VertexID==1?3.:-1.,gl_VertexID==2?3.:-1.); uv=p*.5+.5; gl_Position=vec4(p,0.,1.); }`
const DISC = `in vec2 uv; out vec4 o; uniform sampler2D src; uniform vec2 r; uniform float n, lod;
void main(){ float s=0.,k=0.; for(float i=0.;i<n;i++){ float q=sqrt((i+.5)/n), a=i*2.399963; s+=textureLod(src,uv+q*r*vec2(cos(a),sin(a)),lod).r; k++; } o=vec4(s/k,0.,0.,1.); }`
/** The texture (with smaller copies: mips) seen through a lens: every point becomes an even disc of radius r (pixels of the source), drawn at 1/down of its size. */
export function outOfFocus(src, r, down, n = 32) {
  const w = Math.max(1, Math.round(src.w / down)), h = Math.max(1, Math.round(src.h / down)), t = mask(null, w, h), f = gl.createFramebuffer(), p = program(FULL, DISC)
  gl.bindFramebuffer(gl.FRAMEBUFFER, f); gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, t.tx, 0); gl.viewport(0, 0, w, h); gl.disable(gl.BLEND)
  gl.bindVertexArray(null); uniforms(p, { src, r: [r / src.w, r / src.h], n, lod: Math.max(0, Math.log2(r * Math.sqrt(Math.PI / n)) - .3) }); gl.drawArrays(gl.TRIANGLES, 0, 3)
  gl.bindFramebuffer(gl.FRAMEBUFFER, null); gl.deleteFramebuffer(f); gl.viewport(0, 0, canvas.width, canvas.height); return t
}
/** A camera: {eye, to, up?, roll, f}: f = pixels at 1920 wide for a thing of size 1 at distance 1. Gives {eye, right, up, fwd, f, see(p) -> [x, y, depth] in 1920 x 1080 units}. */
export function camera({ eye, to, roll = 0, f = 1500, cx = 960, cy = 540, up = [0, 1, 0] }) {
  const sub = (a, b) => [a[0] - b[0], a[1] - b[1], a[2] - b[2]], dot = (a, b) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2], cross = (a, b) => [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]], norm = a => { const l = Math.hypot(...a) || 1; return [a[0] / l, a[1] / l, a[2] / l] }
  const fwd = norm(sub(to, eye)), r0 = norm(cross(fwd, up)), u0 = cross(r0, fwd), c = Math.cos(roll), s = Math.sin(roll)
  const right = [0, 1, 2].map(i => r0[i] * c + u0[i] * s), u = [0, 1, 2].map(i => u0[i] * c - r0[i] * s)
  return { eye, right, up: u, fwd, f, cx, cy, see: p => { const d = sub(p, eye), z = dot(d, fwd); return [cx + f * dot(d, right) / z, cy - f * dot(d, u) / z, z] } }
}
