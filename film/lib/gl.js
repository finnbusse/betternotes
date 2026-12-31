// Whole-picture fragment shaders. One context for all: draw the result at once (g.drawImage(gl.run(...), 0, 0, W, H)) before the next run.
let gl, canvas; const programs = new Map(), textures = new Map()
const VS = `#version 300 es
in vec2 p; out vec2 uv; void main(){ uv = p*.5+.5; gl_Position = vec4(p,0.,1.); }`
/** Common to every shader: uv 0..1 from the lower left, res, t; hash, noise, fbm. The colour goes to `o`. */
const HEAD = `#version 300 es
precision highp float; precision highp int; in vec2 uv; out vec4 o; uniform vec2 res; uniform float t;
float hash(vec2 p){ uvec2 q = uvec2(ivec2(floor(p)))*uvec2(1597334673u,3812015801u); uint n=(q.x^q.y)*1597334673u; return float(n)*(1./float(0xffffffffu)); }
float hash3(vec3 p){ uvec3 q = uvec3(ivec3(floor(p)))*uvec3(1597334673u,3812015801u,2798796415u); uint n=(q.x^q.y^q.z)*1597334673u; return float(n)*(1./float(0xffffffffu)); }
float noise(vec2 p){ vec2 i=floor(p),f=fract(p); f=f*f*f*(f*(f*6.-15.)+10.); return mix(mix(hash(i),hash(i+vec2(1,0)),f.x),mix(hash(i+vec2(0,1)),hash(i+vec2(1,1)),f.x),f.y); }
float noise3(vec3 p){ vec3 i=floor(p),f=fract(p); f=f*f*(3.-2.*f); return mix(mix(mix(hash3(i),hash3(i+vec3(1,0,0)),f.x),mix(hash3(i+vec3(0,1,0)),hash3(i+vec3(1,1,0)),f.x),f.y),mix(mix(hash3(i+vec3(0,0,1)),hash3(i+vec3(1,0,1)),f.x),mix(hash3(i+vec3(0,1,1)),hash3(i+vec3(1,1,1)),f.x),f.y),f.z); }
float fbm(vec2 p){ float a=.5,s=0.; for(int i=0;i<5;i++){ s+=a*noise(p); p=mat2(1.6,1.2,-1.2,1.6)*p+7.3; a*=.5; } return s; }
float fbm3(vec3 p){ float a=.5,s=0.; for(int i=0;i<5;i++){ s+=a*noise3(p); p=p*2.03+7.3; a*=.5; } return s; }
`
export function init() {
  canvas = document.createElement('canvas'); gl = canvas.getContext('webgl2', { premultipliedAlpha: true, preserveDrawingBuffer: true, antialias: false })
  const b = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, b); gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW)
}
function program(src) {
  let p = programs.get(src); if (p) return p
  const make = (type, s) => { const x = gl.createShader(type); gl.shaderSource(x, s); gl.compileShader(x); if (!gl.getShaderParameter(x, gl.COMPILE_STATUS)) throw Error(gl.getShaderInfoLog(x) + '\n' + s.split('\n').map((l, i) => (i + 1) + ' ' + l).join('\n').slice(0, 6000)); return x }
  p = gl.createProgram(); gl.attachShader(p, make(gl.VERTEX_SHADER, VS)); gl.attachShader(p, make(gl.FRAGMENT_SHADER, HEAD + src)); gl.bindAttribLocation(p, 0, 'p'); gl.linkProgram(p)
  if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw Error(gl.getProgramInfoLog(p))
  programs.set(src, p); return p
}
/**
 * Runs a fragment shader over w × h pixels and returns the canvas with the picture. uniforms: number, [2], [3], [4], Float32Array (float name[n]) or an
 * image/canvas (sampler2D; y already turned so that uv fits; `still: true` on the element's `dataset`-less wrapper {image, still} keeps it on the card).
 * Alpha is premultiplied: write o = vec4(rgb*a, a).
 */
export function run(src, uniforms = {}, w = 1920, h = 1080) {
  const p = program(src); if (canvas.width !== w || canvas.height !== h) { canvas.width = w; canvas.height = h }
  gl.viewport(0, 0, w, h); gl.useProgram(p); gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0); gl.clearColor(0, 0, 0, 0); gl.clear(gl.COLOR_BUFFER_BIT)
  let unit = 0; const set = (n, v) => {
    const u = gl.getUniformLocation(p, n) || gl.getUniformLocation(p, n + '[0]'); if (!u) return
    if (typeof v === 'number') gl.uniform1f(u, v)
    else if (v instanceof Float32Array) gl.uniform1fv(u, v)
    else if (v.m instanceof Float32Array && v.m.length === 9) gl.uniformMatrix3fv(u, false, v.m)   // a matrix, by columns
    else if (Array.isArray(v)) gl['uniform' + v.length + 'fv'](u, v)
    else {
      // slot: 'name' = one texture used again and again for the frames of a clip (never one per picture); key = what lies in it, the same key is not sent again; mip = with smaller copies
      const img = v.image || v, still = !!v.still, place = v.slot || img; let tx = textures.get(place), fresh = false
      if (!tx) { tx = gl.createTexture(); textures.set(place, tx); fresh = true } else if (v.key != null && tx.key !== v.key) fresh = true
      const held = !fresh && v.key != null; tx.key = v.key
      gl.activeTexture(gl.TEXTURE0 + unit); gl.bindTexture(gl.TEXTURE_2D, tx)
      if (fresh || (!still && !held)) { gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true); gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, true); gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, img); const r = v.repeat ? gl.REPEAT : gl.CLAMP_TO_EDGE; gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, r); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, r); if (still || v.mip) { gl.generateMipmap(gl.TEXTURE_2D); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR) } else gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR) }
      gl.uniform1i(u, unit++)
    }
  }
  set('res', [w, h]); for (const [n, v] of Object.entries(uniforms)) set(n, v)
  gl.drawArrays(gl.TRIANGLES, 0, 3); return canvas
}
