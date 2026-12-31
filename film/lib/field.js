// Sheets of paper in space, photographed: thousands of bent pages, a sun far behind them that shines through the paper, soft shadows, haze with shafts of
// light, and a real lens (depth of field and motion blur come from many exposures, each through another point of the lens and at another moment). Used by shelf and rush.
//   const f = await field()          the pages of the app (lib/leaves.js) as textures: f.names; more with f.set(layer, canvas), f.hero(canvas) for one from very near
//   f.shoot(w, h, { n, cam: k => ({ eye, at, up, fov, focus, lens }), sheets: k => [...], sun, ... }) -> canvas      k = 0..1 over the open shutter
// A sheet: { p: [x, y, z], q: [x, y, z, w], s: width, bend, dir, wave, phase, tex: layer, spine: [r, g, b] | null, near: how fine its mesh is 0..2, lit, glow, cut }
import { leaves, strong } from './leaves.js'
import { rgb, smooth, lerp, clamp, hash2 } from './base.js'
let gl, canvas, kit
const V = '#version 300 es\nprecision highp float; precision highp int;\n'
const lin = c => c.map(v => v <= .04045 ? v / 12.92 : ((v + .055) / 1.055) ** 2.4)
// ---- the sheet: bent round an axis in its own plane, with a wave along it
const BEND = `
layout(location=0) in vec2 c; layout(location=1) in vec4 a0; layout(location=2) in vec4 a1; layout(location=3) in vec4 a2; layout(location=4) in vec4 a3; layout(location=5) in vec4 a4;
vec3 turn(vec4 q, vec3 v){ return v+2.*cross(q.xyz,cross(q.xyz,v)+q.w*v); }
void sheet(out vec3 P, out vec3 N){ float asp=a3.y; vec2 p=(c-.5)*vec2(1.,asp); float k=a2.x; vec2 d=vec2(cos(a2.y),sin(a2.y)); float s=dot(p,d); float kk=abs(k)<1e-3?1e-3:k; vec2 e=p-d*s; float al=sin(kk*s)/kk, h=(1.-cos(kk*s))/kk;
  float w=a2.z*sin(s*5.+a2.w)*.05+a2.z*.03*sin(dot(p,vec2(-d.y,d.x))*7.+a2.w*1.7); float dw=a2.z*cos(s*5.+a2.w)*.25; vec3 l=vec3(e+d*al,h+w); vec3 n=normalize(vec3(-d*(sin(kk*s)+dw),cos(kk*s)));
  P=turn(a1,l*a0.w)+a0.xyz; N=turn(a1,n); }`
const VS = V + BEND + `
uniform mat4 vp; uniform vec3 eye; out vec3 P, N; out vec2 u; flat out vec4 kind; flat out vec4 more; void main(){ sheet(P,N); u=c; kind=a3; more=a4; gl_Position=vp*vec4(P,1.); }`
const FS = V + `precision highp sampler2DArray; precision highp sampler2D; precision highp sampler2DShadow;
in vec3 P, N; in vec2 u; flat in vec4 kind; flat in vec4 more; out vec4 o;
uniform sampler2DArray pages; uniform sampler2D hero, fib; uniform sampler2DShadow dark; uniform mat4 sunVP; uniform vec3 eye, sunP, sunC, sky, ground, keyD, keyC; uniform float focus, lens, res, tanh_, n, seedK, through, deep, thick, halo, heroInk; uniform vec3 fwd, haze, far_, near_;
uniform vec3 airD; uniform vec2 airP; vec3 airOf(vec3 d){ vec3 S=dot(airD,airD)>0.?normalize(airD):normalize(sunP-eye); float m=max(dot(d,S),0.); return mix(near_,far_,pow(m,airP.x))+haze*(pow(m,airP.y)*.5+pow(m,airP.y*8.)*.5)*halo; }
float hash(vec2 p){ uvec2 q=uvec2(ivec2(p))*uvec2(1597334673u,3812015801u); uint h=(q.x^q.y)*1597334673u; h^=h>>15; h*=2246822519u; h^=h>>13; return float(h)*(1./float(0xffffffffu)); }
void main(){
  vec3 d=P-eye; float z=dot(d,fwd); vec3 v=normalize(d); float coc=lens*abs(z-focus)/max(z,.01)/focus*res/tanh_*.5;     // radius of the blur in pixels
  float step_=coc*1.7/sqrt(n);                                                                                          // what is left between two exposures
  // soft edges where one exposure would show: grains, that n exposures lay together
  vec2 px=max(fwidth(u),1e-5); vec2 e=min(u,1.-u)/px; float ed=min(e.x,e.y); float h1=hash(gl_FragCoord.xy+vec2(seedK*17.,seedK*59.)); if(ed<step_*1.2*h1) discard; if(kind.w>0. && h1<kind.w) discard;
  vec2 q=vec2(u.x,1.-(1.-u.y)*min(1.,kind.y/1.4156)); bool back=!gl_FrontFacing; float bias=log2(max(1.,step_*1.1)); vec3 al=kind.x<-.5?pow(texture(hero,vec2(q.x,q.y),bias).rgb,vec3(heroInk)):pow(texture(pages,vec3(q.x,q.y,kind.x),bias).rgb,vec3(1.75));   // the ink a little stronger, as one needs it from afar
  vec3 paper=vec3(.86,.85,.81); vec3 seen=al; if(back) seen=mix(paper,al,.13);
  if(kind.z>0.){ float w=.026; if(q.x<w && !back) seen=more.rgb; else if(back && q.x<w) seen=more.rgb*.8; }
  vec3 n=normalize(N); if(dot(n,v)>0.) n=-n;                                                                            // towards us
  vec3 L=sunP-P; float ld=length(L); L/=ld; float c=dot(n,L);
  vec4 s=sunVP*vec4(P+L*.02,1.); vec3 sc=s.xyz/s.w*.5+.5; float lit=1.; if(s.w>0. && all(greaterThan(sc.xy,vec2(0.))) && all(lessThan(sc.xy,vec2(1.)))) lit=mix(1.,texture(dark,vec3(sc.xy,sc.z-.0006)),deep);
  float g=dot(-v,-L);                                                                                                   // looking into the light: paper scatters forward
  vec3 col=seen*(sky*(.5+.5*n.y)+ground*(.5-.5*n.y));
  if(c>0.) col+=seen*sunC*c*lit;
  else { float fibre=.78+.30*texture(fib,u*vec2(1.,1.41)*1.7+kind.x*.13,bias).r; vec3 ink=pow(al,vec3(.85)); vec3 t=vec3(1.,.80,.56)*fibre*mix(ink,vec3(1.),.10); if(kind.z>0. && q.x<.026) t*=more.rgb*.7; col+=t*sunC*through*pow(-c,.8)*lit*(.55+.45*pow(max(dot(v,L),0.),6.)); }
  col+=seen*keyC*max(dot(n,keyD),0.); col*=more.w;
  // the sheen of paper at a flat angle
  float fr=pow(1.-max(dot(n,-v),0.),5.); vec3 hv=normalize(L-v); col+=lit*sunC*.05*fr*pow(max(dot(n,hv),0.),18.)*3.;
  float f=1.-exp(-pow(length(d)*thick,1.35)); o=vec4(min(mix(col,airOf(v),f),vec3(12.)),1.); }`
const SVS = V + BEND + `uniform mat4 vp; out vec2 u; void main(){ vec3 P,N; sheet(P,N); u=c; gl_Position=vp*vec4(P,1.); }`
const SFS = V + `in vec2 u; void main(){}`
// ---- the air behind the sheets: haze that takes the light of the sun, with the shadows of the sheets in it; once a picture, for what the sheets leave free
const AIR = V + `precision highp sampler2D; precision highp sampler2DShadow; in vec2 uv; out vec4 o; uniform sampler2D pic; uniform sampler2DShadow dark; uniform mat4 sunVP, inv; uniform vec3 eye, sunP, sunC, haze, far_, near_; uniform float disc, shaft, halo;
uniform vec3 airD; uniform vec2 airP; vec3 airOf(vec3 d){ vec3 S=dot(airD,airD)>0.?normalize(airD):normalize(sunP-eye); float m=max(dot(d,S),0.); return mix(near_,far_,pow(m,airP.x))+haze*(pow(m,airP.y)*.5+pow(m,airP.y*8.)*.5)*halo; }
float hash(vec2 p){ uvec2 q=uvec2(ivec2(p))*uvec2(1597334673u,3812015801u); uint h=(q.x^q.y)*1597334673u; h^=h>>15; h*=2246822519u; h^=h>>13; return float(h)*(1./float(0xffffffffu)); }
void main(){ vec4 c=texture(pic,uv); if(c.a>.998){ o=c; return; } vec4 w=inv*vec4(uv*2.-1.,1.,1.); vec3 d=normalize(w.xyz/w.w-eye); vec3 air=airOf(d);
  if(shaft>0.){ float l=0.; float j=hash(gl_FragCoord.xy); for(int i=0;i<14;i++){ vec3 p=eye+d*90.*(float(i)+j)/14.; vec4 s=sunVP*vec4(p,1.); vec3 q=s.xyz/s.w*.5+.5; l+=(s.w>0.&&q.x>0.&&q.x<1.&&q.y>0.&&q.y<1.)?texture(dark,q):1.; } air*=mix(1.,.40+.66*l/14.,shaft); }
  if(disc>0.){ float a=acos(clamp(dot(d,normalize(sunP-eye)),-1.,1.)); air+=sunC*3.*smoothstep(disc*1.03,disc*.97,a); }
  o=vec4(c.rgb+(1.-c.a)*air,1.); }`
const QVS = V + `out vec2 uv; void main(){ vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2); uv=p; gl_Position=vec4(p*2.-1.,0.,1.); }`
const ADD = V + `precision highp sampler2D; in vec2 uv; out vec4 o; uniform sampler2D pic; uniform float k; void main(){ o=texture(pic,uv)*k; }`
const DEVELOP = V + `precision highp sampler2D; in vec2 uv; out vec4 o; uniform sampler2D pic, soft; uniform float expo, glow, contrast, clear_; uniform vec3 tint;
void main(){ vec4 q=texture(pic,uv); float A=clear_>.5?clamp(q.a,0.,1.):1.; vec3 c=q.rgb/max(A,1e-4)*expo; c+=max(texture(soft,uv).rgb*expo-.0,0.)*glow; c*=tint; c=(c*(2.51*c+.03))/(c*(2.43*c+.59)+.14); c=clamp(c,0.,1.); c=pow(c,vec3(1./2.2)); c=mix(c,c*c*(3.-2.*c),contrast); o=vec4(c*A,A); }`
const SOFT = V + `precision highp sampler2D; in vec2 uv; out vec4 o; uniform sampler2D pic; uniform vec2 d; void main(){ vec3 s=vec3(0.); float w=0.; for(int i=-10;i<=10;i++){ float g=exp(-float(i*i)/36.); s+=min(texture(pic,uv+d*float(i)).rgb,vec3(6.))*g; w+=g; } o=vec4(s/w,1.); }`
function prog(vs, fs) { const m = (t, s) => { const x = gl.createShader(t); gl.shaderSource(x, s); gl.compileShader(x); if (!gl.getShaderParameter(x, gl.COMPILE_STATUS)) throw Error('field: ' + gl.getShaderInfoLog(x)); return x }, p = gl.createProgram(); gl.attachShader(p, m(gl.VERTEX_SHADER, vs)); gl.attachShader(p, m(gl.FRAGMENT_SHADER, fs)); gl.linkProgram(p); if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw Error('field: ' + gl.getProgramInfoLog(p)); const u = {}; for (let i = 0; i < gl.getProgramParameter(p, gl.ACTIVE_UNIFORMS); i++) { const a = gl.getActiveUniform(p, i); u[a.name] = [gl.getUniformLocation(p, a.name), a.type] } return { p, u } }
function use(P, o) { gl.useProgram(P.p); let unit = 0; for (const [n, [at, ty]] of Object.entries(P.u)) { const v = o[n]; if (v == null) throw Error('field: no ' + n); if (v.tx) { gl.activeTexture(gl.TEXTURE0 + unit); gl.bindTexture(v.on || gl.TEXTURE_2D, v.tx); gl.uniform1i(at, unit++) } else if (ty === gl.FLOAT) gl.uniform1f(at, v); else if (ty === gl.FLOAT_VEC2) gl.uniform2fv(at, v); else if (ty === gl.FLOAT_VEC3) gl.uniform3fv(at, v); else if (ty === gl.FLOAT_MAT4) gl.uniformMatrix4fv(at, false, v) } }
// ---- vectors
export const sub = (a, b) => [a[0] - b[0], a[1] - b[1], a[2] - b[2]], add = (a, b, k = 1) => [a[0] + b[0] * k, a[1] + b[1] * k, a[2] + b[2] * k], cross = (a, b) => [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]], dot3 = (a, b) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2], norm = a => { const l = Math.hypot(...a) || 1; return [a[0] / l, a[1] / l, a[2] / l] }
export const quat = (ax, a) => { const n = norm(ax), s = Math.sin(a / 2); return [n[0] * s, n[1] * s, n[2] * s, Math.cos(a / 2)] }
export const qmul = (a, b) => [a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1], a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0], a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3], a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2]]
export const qmix = (a, b, k) => { let s = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3] < 0 ? -1 : 1; const r = a.map((v, i) => v * (1 - k) + b[i] * s * k), l = Math.hypot(...r) || 1; return r.map(v => v / l) }
const mul4 = (a, b) => { const r = new Float32Array(16); for (let i = 0; i < 4; i++) for (let j = 0; j < 4; j++) { let s = 0; for (let k = 0; k < 4; k++) s += a[k * 4 + j] * b[i * 4 + k]; r[i * 4 + j] = s } return r }
const inv4 = m => { const r = new Float64Array(16), a = Float64Array.from(m), b = r; for (let i = 0; i < 16; i++) b[i] = i % 5 ? 0 : 1; for (let c = 0; c < 4; c++) { let p = c; for (let i = c; i < 4; i++) if (Math.abs(a[i + c * 4]) > Math.abs(a[p + c * 4])) p = i; for (let k = 0; k < 4; k++) { let t = a[c + k * 4]; a[c + k * 4] = a[p + k * 4]; a[p + k * 4] = t; t = b[c + k * 4]; b[c + k * 4] = b[p + k * 4]; b[p + k * 4] = t } const d = a[c + c * 4]; for (let k = 0; k < 4; k++) { a[c + k * 4] /= d; b[c + k * 4] /= d } for (let i = 0; i < 4; i++) if (i !== c) { const f = a[i + c * 4]; for (let k = 0; k < 4; k++) { a[i + k * 4] -= f * a[c + k * 4]; b[i + k * 4] -= f * b[c + k * 4] } } } return Float32Array.from(b) }
const view = (eye, R, U, F) => new Float32Array([R[0], U[0], -F[0], 0, R[1], U[1], -F[1], 0, R[2], U[2], -F[2], 0, -dot3(R, eye), -dot3(U, eye), dot3(F, eye), 1])
const basis = (eye, at, up = [0, 1, 0], roll = 0) => { const F = norm(sub(at, eye)); let R = norm(cross(F, up)), U = cross(R, F); if (roll) { const c = Math.cos(roll), s = Math.sin(roll), r = R.map((v, i) => v * c + U[i] * s); U = U.map((v, i) => v * c - R[i] * s); R = r } return [R, U, F] }
const frustum = (l, r, b, t, n, f) => new Float32Array([2 * n / (r - l), 0, 0, 0, 0, 2 * n / (t - b), 0, 0, (r + l) / (r - l), (t + b) / (t - b), -(f + n) / (f - n), -1, 0, 0, -2 * f * n / (f - n), 0])
/** Where a point in space is seen in the picture (units of 1920 x 1080): [x, y, scale at that depth]. */
export function look(cam, p) { const [R, U, F] = basis(cam.eye, cam.at, cam.up, cam.roll), d = sub(p, cam.eye), z = dot3(d, F), k = 540 / Math.tan(cam.fov / 2) / z; return [960 + dot3(d, R) * k, 540 - dot3(d, U) * k, k] }
const SIZE = 640, HIGH = 906, LAYERS = 24, PW = 640, PH = 906
export const field = () => kit ||= make()
async function make() {
  const all = (await leaves()).slice(0, LAYERS - 2), names = all.map(l => l.name)
  canvas = document.createElement('canvas'); gl = canvas.getContext('webgl2', { alpha: true, premultipliedAlpha: true, antialias: false, depth: false, preserveDrawingBuffer: true }); if (!gl.getExtension('EXT_color_buffer_float')) throw Error('field: no float pictures'); gl.getExtension('OES_texture_float_linear'); gl.getExtension('EXT_float_blend')
  const P = { sheet: prog(VS, FS), shade: prog(SVS, SFS), air: prog(QVS, AIR), add: prog(QVS, ADD), dev: prog(QVS, DEVELOP), soft: prog(QVS, SOFT) }
  // meshes of three finenesses
  const mesh = [[2, 2], [6, 8], [24, 34]].map(([a, b]) => { const v = [], ix = []; for (let j = 0; j <= b; j++) for (let i = 0; i <= a; i++) v.push(i / a, j / b); for (let j = 0; j < b; j++) for (let i = 0; i < a; i++) { const k = j * (a + 1) + i; ix.push(k, k + 1, k + a + 1, k + 1, k + a + 2, k + a + 1) } const vao = gl.createVertexArray(); gl.bindVertexArray(vao); const vb = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, vb); gl.bufferData(gl.ARRAY_BUFFER, new Float32Array(v), gl.STATIC_DRAW); gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0); const ib = gl.createBuffer(); gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, ib); gl.bufferData(gl.ELEMENT_ARRAY_BUFFER, new Uint16Array(ix), gl.STATIC_DRAW); const inst = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, inst); for (let i = 0; i < 5; i++) { gl.enableVertexAttribArray(1 + i); gl.vertexAttribPointer(1 + i, 4, gl.FLOAT, false, 80, i * 16); gl.vertexAttribDivisor(1 + i, 1) } gl.bindVertexArray(null); return { vao, inst, n: ix.length } })
  const pages = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D_ARRAY, pages); gl.texStorage3D(gl.TEXTURE_2D_ARRAY, 10, gl.SRGB8_ALPHA8, SIZE, HIGH, LAYERS); gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR)
  const aniso = gl.getExtension('EXT_texture_filter_anisotropic'); if (aniso) gl.texParameteri(gl.TEXTURE_2D_ARRAY, aniso.TEXTURE_MAX_ANISOTROPY_EXT, 4); gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE); gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE)
  const c = document.createElement('canvas'); c.width = SIZE; c.height = HIGH; const g = c.getContext('2d')
  const layers = names.length
  all.forEach((l, i) => { const c = strong(l.image, SIZE, HIGH, 1, l.name === 'astronomy'); gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true); gl.bindTexture(gl.TEXTURE_2D_ARRAY, pages); gl.texSubImage3D(gl.TEXTURE_2D_ARRAY, 0, 0, 0, i, SIZE, HIGH, 1, gl.RGBA, gl.UNSIGNED_BYTE, c) }); gl.generateMipmap(gl.TEXTURE_2D_ARRAY)
  const tex = (w, h, fmt, filter = gl.LINEAR) => { const t = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, t); gl.texStorage2D(gl.TEXTURE_2D, 1, fmt, w, h); for (const [k, v] of [[gl.TEXTURE_MIN_FILTER, filter], [gl.TEXTURE_MAG_FILTER, filter], [gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE], [gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE]]) gl.texParameteri(gl.TEXTURE_2D, k, v); return t }
  const fbo = (color, depth) => { const f = gl.createFramebuffer(); gl.bindFramebuffer(gl.FRAMEBUFFER, f); if (color) gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, color, 0); if (depth?.rb) gl.framebufferRenderbuffer(gl.FRAMEBUFFER, gl.DEPTH_ATTACHMENT, gl.RENDERBUFFER, depth.rb); else if (depth) gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.DEPTH_ATTACHMENT, gl.TEXTURE_2D, depth, 0); return f }
  const DARK = 1024, dark = tex(DARK, DARK, gl.DEPTH_COMPONENT24); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_COMPARE_MODE, gl.COMPARE_REF_TO_TEXTURE); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_COMPARE_FUNC, gl.LEQUAL); const darkF = fbo(null, dark)
  let T = null; const size = (w, h) => { if (T && T.w === w && T.h === h) return; if (T) { T.all.forEach(x => gl.deleteTexture(x)); gl.deleteRenderbuffer(T.rb) } const rb = gl.createRenderbuffer(); gl.bindRenderbuffer(gl.RENDERBUFFER, rb); gl.renderbufferStorage(gl.RENDERBUFFER, gl.DEPTH_COMPONENT24, w, h); const pic = tex(w, h, gl.RGBA16F, gl.NEAREST), air = tex(w, h, gl.RGBA16F), sum = tex(w, h, gl.RGBA16F), sw = 320, sh = 180, s1 = tex(sw, sh, gl.RGBA16F), s2 = tex(sw, sh, gl.RGBA16F); T = { w, h, sw, sh, rb, all: [pic, air, sum, s1, s2], pic, air, sum, s1, s2, fp: fbo(pic, { rb }), fa: fbo(air), fs: fbo(sum), f1: fbo(s1), f2: fbo(s2) } }
  // how paper looks against the light: clouds of fibre
  const fib = gl.createTexture(); { const m = 256, d = new Uint8Array(m * m), nz = (x, y, f, k) => { const X = x / m * f, Y = y / m * f, i = Math.floor(X), j = Math.floor(Y), u = smooth(X - i), v = smooth(Y - j), h = (a, b) => hash2((a % f) + (b % f) * 977, k); return lerp(lerp(h(i, j), h(i + 1, j), u), lerp(h(i, j + 1), h(i + 1, j + 1), u), v) }; for (let y = 0; y < m; y++) for (let x = 0; x < m; x++) d[y * m + x] = 255 * clamp(.45 * nz(x, y, 14, 1) + .35 * nz(x, y, 37, 2) + .3 * nz(x, y, 90, 3) + .1 * (hash2(x, y) - .5)); gl.bindTexture(gl.TEXTURE_2D, fib); gl.pixelStorei(gl.UNPACK_ALIGNMENT, 1); gl.texImage2D(gl.TEXTURE_2D, 0, gl.R8, m, m, 0, gl.RED, gl.UNSIGNED_BYTE, d); gl.pixelStorei(gl.UNPACK_ALIGNMENT, 4); gl.generateMipmap(gl.TEXTURE_2D); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR) }
  const empty = gl.createVertexArray(), hero = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, hero); gl.texImage2D(gl.TEXTURE_2D, 0, gl.SRGB8_ALPHA8, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array([255, 255, 255, 255])); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR)
  const quad = (P, o, f, w, h) => { gl.bindFramebuffer(gl.FRAMEBUFFER, f); gl.viewport(0, 0, w, h); gl.disable(gl.DEPTH_TEST); use(P, o); gl.bindVertexArray(empty); gl.drawArrays(gl.TRIANGLES, 0, 3) }
  let heroIs = null
  return { layers, names, spines: all.map(l => lin(rgb(l.spine))),
    /** The one sheet that is seen from very near (tex: -1): a canvas or picture. key = what is on it. */
    hero(img, key) { if (key != null && key === heroIs) return; heroIs = key ?? null; gl.bindTexture(gl.TEXTURE_2D, hero); gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true); gl.texImage2D(gl.TEXTURE_2D, 0, gl.SRGB8_ALPHA8, gl.RGBA, gl.UNSIGNED_BYTE, img); gl.generateMipmap(gl.TEXTURE_2D); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR); if (aniso) gl.texParameteri(gl.TEXTURE_2D, aniso.TEXTURE_MAX_ANISOTROPY_EXT, 4); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE) },
    /** clear: true in shoot() = only the sheets, see-through round them (premultiplied), without air. */
    /** Puts another picture on the layer i (up to 27). */
    set(i, img) { g.setTransform(1, 0, 0, 1, 0, 0); g.drawImage(img, 0, 0, SIZE, HIGH); gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true); gl.bindTexture(gl.TEXTURE_2D_ARRAY, pages); gl.texSubImage3D(gl.TEXTURE_2D_ARRAY, 0, 0, 0, i, SIZE, HIGH, 1, gl.RGBA, gl.UNSIGNED_BYTE, c); gl.generateMipmap(gl.TEXTURE_2D_ARRAY) },
    shoot(w, h, o) {
      const { n = 16, cam, sheets, sun = [0, 0, -200], sunSize = 6, sunColor = [3, 2.7, 2.3], sunAt = [0, 0, 0], sunWide = 60, sky = [.05, .06, .09], ground = [.03, .03, .04], key = [0, 0, 1], keyColor = [0, 0, 0], through = 1, haze = [1, .85, .6], farColor = [.4, .35, .3], nearColor = [.05, .06, .09], thick = .01, disc = .02, shaft = .6, halo = 1, expo = 1, glow = .15, contrast = .2, deep = 1, airAt = [0, 0, 0], airPow = [3, 24], tint = [1, 1, 1], far = 400 } = o
      size(w, h); gl.bindFramebuffer(gl.FRAMEBUFFER, T.fs); gl.clearColor(0, 0, 0, 0); gl.clear(gl.COLOR_BUFFER_BIT)
      const G = 2.39996; let was = null, lists      // sheets(k) may give the same list again: then it is not sent anew
      for (let s = 0; s < n; s++) {
        const k = (s + .5) / n, C = cam(k), S = sheets(k), [R, U, F] = basis(C.eye, C.at, C.up, C.roll), th = Math.tan(C.fov / 2)
        // the lens: a golden spiral, in another order than the time, so that both are spread
        const j = (s * 7) % n, rr = Math.sqrt((j + .5) / n) * C.lens, a = j * G, lx = rr * Math.cos(a), ly = rr * Math.sin(a), eye = add(add(C.eye, R, lx), U, ly)
        const nearP = C.near || .05, farP = C.far || 900, sh = nearP / C.focus, jx = (((s * .7548) % 1) - .5) * 2 / w, jy = (((s * .5698) % 1) - .5) * 2 / h, X = th * w / h * nearP, Y = th * nearP
        const pr = frustum(-X - lx * sh + jx * X, X - lx * sh + jx * X, -Y - ly * sh + jy * Y, Y - ly * sh + jy * Y, nearP, farP), vp = mul4(pr, view(eye, R, U, F))
        // the sun, another point of it for every exposure
        const j2 = (s * 5) % n, r2 = Math.sqrt((j2 + .5) / n) * sunSize, sb = basis(sun, sunAt, [0, 1, .01]), se = add(add(sun, sb[0], r2 * Math.cos(j2 * G + 1)), sb[1], r2 * Math.sin(j2 * G + 1)), sd = Math.hypot(...sub(sunAt, sun)), st = sunWide / sd, sn = Math.max(1, sd - (o.sunDeep || sd * .95)), svp = mul4(frustum(-st * sn, st * sn, -st * sn, st * sn, sn, sd + (o.sunDeep || sd * .95)), view(se, ...basis(se, sunAt, [0, 1, .01])))
        if (S !== was) { was = S; lists = [[], [], []]; for (const q of S) lists[q.near || 0].push(q)
        const data = lists.map(l => { const d = new Float32Array(l.length * 20); l.forEach((q, i) => { d.set([q.p[0], q.p[1], q.p[2], q.s, q.q[0], q.q[1], q.q[2], q.q[3], q.bend || 0, q.dir || 0, q.wave || 0, q.phase || 0, q.tex, q.asp || PH / PW, q.spine ? 1 : 0, q.cut || 0, ...(q.spine || [0, 0, 0]), q.lit ?? 1], i * 20) }); return d })
        lists.forEach((l, i) => { if (l.length) { gl.bindBuffer(gl.ARRAY_BUFFER, mesh[i].inst); gl.bufferData(gl.ARRAY_BUFFER, data[i], gl.STREAM_DRAW) } }) }
        const each = (P, u) => { use(P, u); lists.forEach((l, i) => { if (!l.length) return; gl.bindVertexArray(mesh[i].vao); gl.drawElementsInstanced(gl.TRIANGLES, mesh[i].n, gl.UNSIGNED_SHORT, 0, l.length) }) }
        gl.enable(gl.DEPTH_TEST); gl.disable(gl.BLEND); gl.bindFramebuffer(gl.FRAMEBUFFER, darkF); gl.viewport(0, 0, DARK, DARK); gl.clear(gl.DEPTH_BUFFER_BIT); gl.enable(gl.POLYGON_OFFSET_FILL); gl.polygonOffset(2, 4); each(P.shade, { vp: svp }); gl.disable(gl.POLYGON_OFFSET_FILL)
        gl.bindFramebuffer(gl.FRAMEBUFFER, T.fp); gl.viewport(0, 0, w, h); gl.clearColor(0, 0, 0, 0); gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT)
        each(P.sheet, { vp, eye, pages: { tx: pages, on: gl.TEXTURE_2D_ARRAY }, hero: { tx: hero }, fib: { tx: fib }, dark: { tx: dark }, sunVP: svp, sunP: sun, sunC: sunColor, sky, ground, keyD: norm(key), keyC: keyColor, focus: C.focus, lens: C.lens, res: h, tanh_: th, n, seedK: s, heroInk: o.heroInk ?? 1.4, through, deep, thick, halo, haze, far_: farColor, near_: nearColor, airD: airAt, airP: airPow, fwd: F })
        gl.enable(gl.BLEND); gl.blendFunc(gl.ONE, gl.ONE); quad(P.add, { pic: { tx: T.pic }, k: 1 / n }, T.fs, w, h); gl.disable(gl.BLEND)
        if (s === n - 1 && !o.clear) quad(P.air, { pic: { tx: T.sum }, dark: { tx: dark }, sunVP: svp, inv: inv4(vp), eye, sunP: sun, sunC: sunColor, haze, far_: farColor, near_: nearColor, airD: airAt, airP: airPow, disc, shaft, halo }, T.fa, w, h)
      }
      const base = o.clear ? T.sum : T.air; quad(P.soft, { pic: { tx: base }, d: [2.2 / T.sw, 0] }, T.f1, T.sw, T.sh); quad(P.soft, { pic: { tx: T.s1 }, d: [0, 2.2 / T.sh] }, T.f2, T.sw, T.sh)
      if (canvas.width !== w || canvas.height !== h) { canvas.width = w; canvas.height = h }
      quad(P.dev, { pic: { tx: base }, soft: { tx: T.s2 }, clear_: o.clear ? 1 : 0, expo, glow, contrast, tint }, null, w, h); gl.bindVertexArray(null); return canvas
    } }
}
