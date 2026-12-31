// It hits. Royal blue ink in white water, a real flow (tools/fluid/ink.cpp -> data/fluid), the biggest moment of the film.
// FIRST picture (beat 56): the night has turned white, the drop stands where it was (960, 540), as ink. LAST picture (beat 64): exactly the first picture of `write`: the ink has
// opened from the middle and uncovered the page. The letters are nothing but clear water in the ink: one looks through them on the page beneath, so they need not go away, the ink does.
// 57 Introducing; 57.4-58 the cloud runs backwards into order: the grains that stand in his word at 58 were marked, and leave their places free on the way there; 59.5 it snaps into the set word; 60 Notes.
import { W, H, beat, prog, lerp, ease, spring, wander, clamp, smooth } from '../lib/base.js'
import { word, drawWord } from '../lib/type.js'
import { drawHand } from '../lib/hand.js'
import * as gl from '../lib/gl.js'
const cx = W / 2, cy = H / 2, T0 = beat(56), S = (t, b) => t - beat(b)
let info, m, held = new Map(), page, pageOf, dot
const WATER = `uniform sampler2D ink, ink2, page, text, shade; uniform float mid; uniform vec2 shake; uniform float zoom, dens, show, front, has, hard, gather, expo;
float code(float v){ return -log(max(1.-v,.0035))/.42; }
vec3 at(sampler2D k, vec2 u){ float a=texture(k,vec2(u.x,.6+u.y*.4)).r, b=texture(k,vec2(u.x,.2+u.y*.4)).r, c=texture(k,vec2(min(u.x,.998)*.5,.0004+u.y*.1992)).r; return vec3(code(a),b*b*2.,code(c)); }
vec3 atl(vec2 u){ u=clamp(u,vec2(.0006),vec2(.9994)); vec3 a=at(ink,u); return mid>.001?mix(a,at(ink2,u),mid):a; }
void main(){ vec2 u=(uv-.5)/zoom+.5+shake; vec3 k=atl(u); float d=k.x*dens*has, l=k.y*expo, f=k.z*dens*has;
  float m=texture(text,uv).a, sh=texture(shade,uv+vec2(-.0045,.010)).a*has; d+=gather*sh*(.42+.58*smoothstep(0.,1.6,d))*dens;
  // what one sees through: red goes first, then green; a little is always violet, as school ink is
  vec3 SIG=vec3(1.26,.93,.40); vec3 T=exp(-SIG*d);
  float r=length((uv-vec2(.42,.62))*vec2(1.78,1.)); vec3 water=mix(vec3(.990,.991,.990),vec3(.918,.934,.958),smoothstep(.30,1.45,r));
  vec3 bg=mix(water,texture(page,uv).rgb,show);
  // what the ink throws back: deep in the folds, royal where the light lies on it, pale only at the very crest
  float e=clamp(l,0.,1.6); vec3 body=mix(vec3(.010,.016,.070),vec3(.040,.088,.335),smoothstep(.06,.80,e)); body=mix(body,vec3(.105,.210,.610),smoothstep(.74,1.42,e)); body+=vec3(.20,.22,.20)*smoothstep(1.30,1.75,l);
  float solid=1.-exp(-d*.62);
  vec3 c=bg*T+body*solid*(1.-hard*sh*(1.-m)); vec3 hole=bg*exp(-SIG*f*front); c=mix(c,hole,m); o=vec4(c,1.); }`
function flowing(l) { const p = l.p, n = p.length / 4, d = l.d = new Float32Array(2 * n); for (let i = 0; i < n; i++) { let sx = 0, sy = 0, sw = 0; for (let j = 0; j < n; j++) { const dx = p[j * 4] - p[i * 4], dy = p[j * 4 + 1] - p[i * 4 + 1], q = (dx * dx + dy * dy) / 784; if (q > 7) continue; const w = Math.exp(-q); sw += w; sx += w * (p[j * 4 + 2] - p[j * 4]); sy += w * (p[j * 4 + 3] - p[j * 4 + 1]) } d[2 * i] = sx / sw; d[2 * i + 1] = sy / sw } }
const name = i => `data/${info.dir}/${String(i).padStart(4, '0')}.jpg`
// which pictures of the flow stand round this moment, and how far between them we are (the clock of the film may be bent to the music, so any moment can be asked for).
// Where only every second one was kept, it looks half a picture later: then every frame of the film lies between two, always equally soft.
function around(t) { const L = info.frames, find = f => { let i = 0, j = L.length - 1; while (i < j) { const n = (i + j + 1) >> 1; if (L[n] <= f + 1e-4) i = n; else j = n - 1 } return i }
  let f = clamp(Math.max(0, t - T0) * 60, 0, L.at(-1)), i = find(f); if (L[i + 1] - L[i] === 2) { f = Math.min(f + .5, L.at(-1)); i = find(f) }
  const a = L[i], b = L[Math.min(i + 1, L.length - 1)]; if (b === a) return [a, a, 0]; const k = (f - a) / (b - a); return b - a === 1 && k < .15 ? [a, a, 0] : b - a === 1 && k > .85 ? [b, b, 0] : [a, b, k] }
async function load(i) { if (held.has(i)) return held.get(i); const b = await createImageBitmap(await (await fetch(name(i))).blob(), { imageOrientation: 'flipY' }); held.set(i, b); while (held.size > 4) { const k = held.keys().next().value; held.get(k).close?.(); held.delete(k) } return b }
/** The six letters on their way from his hand into type; k 0..1 may overshoot. As drops that hold together: soft rounds laid over each other, their skin is drawn where they are thick enough. */
const SKIN = `uniform sampler2D a; void main(){ float v=texture(a,uv).a; float w=fwidth(v)*.9+.02; o=vec4(smoothstep(.5-w,.5+w,v)); }`
function morph(film, k, dx, dy, sc) {
  if (!dot) { dot = film.canvas(64, 64); const q = dot.getContext('2d'), r = q.createRadialGradient(32, 32, 0, 32, 32, 32); for (let i = 0; i <= 10; i++) { const x = i / 10; r.addColorStop(x, `rgba(255,255,255,${(1 - x * x) ** 2})`) } q.fillStyle = r; q.fillRect(0, 0, 64, 64) }
  const c = film.drops ||= film.canvas(W, H), g = c.getContext('2d'); g.setTransform(1, 0, 0, 1, 0, 0); g.clearRect(0, 0, W, H); g.translate(cx + dx, cy + dy); g.scale(sc, sc); g.translate(-cx, -cy)
  m.letters.forEach((l, n) => { const kk = k(n), c01 = clamp(kk), goo = 1 + 1.05 * Math.sin(Math.PI * c01) ** .6, r = lerp(l.ra, l.rb, c01) * 1.95 * goo, p = l.p, d = l.d, own = smooth(prog(c01, .22, .78)); g.globalAlpha = .42 / goo ** 1.45
    for (let i = 0; i < p.length; i += 4) { const x = p[i] + lerp(d[i / 2], p[i + 2] - p[i], own) * kk, y = p[i + 1] + lerp(d[i / 2 + 1], p[i + 3] - p[i + 1], own) * kk; g.drawImage(dot, x - r, y - r, 2 * r, 2 * r) } })
  return gl.run(SKIN, { a: { image: c, slot: 'title-drops' } }, g.canvas.width, g.canvas.height)
}
export default {
  async load(film) { info = await (await fetch('data/fluid/clip.json')).json(); if (!info.frames) info.frames = Array.from({ length: Math.floor(info.last / info.step) + 1 }, (_, i) => i * info.step); m = await (await fetch('data/title/morph.json')).json(); m.letters.forEach(flowing) },
  async prepare(t, film) {
    const [fa, fb] = around(t); await load(fa); await load(fb)
    if (t >= beat(61) && !page) {
      page = film.canvas(document.getElementById('out').width, document.getElementById('out').height); const w = film.scenes.find(s => s.id === 'write'), at = beat(64) + 1e-3, look = film.look, g = page.getContext('2d'); g.setTransform(page.width / W, 0, 0, page.width / W, 0, 0); film.look = {}
      if (w) { if (w.prepare) await w.prepare(at, film); g.save(); w.draw(g, at, film); g.restore(); pageOf = film.look } else { g.fillStyle = '#FBFAF7'; g.fillRect(0, 0, W, H); g.fillStyle = 'rgba(90,120,170,.22)'; for (let y = 60; y < H; y += 116) g.fillRect(0, y, W, 2); g.fillStyle = '#0C1637'; g.beginPath(); g.arc(cx, cy, 17, 0, 7); g.fill() }
      film.look = look
    }
  },
  draw(g, t, film) {
    const b = t / beat(1), s = t - T0, L = film.look; L.grain = .034; L.vignette = .06; L.bloom = .12; L.fringe = 1
    const px = g.canvas.width, layer = (k, w = px, h = px * 9 / 16) => { const c = film[k] ||= film.canvas(w, h), q = c.getContext('2d'); q.setTransform(1, 0, 0, 1, 0, 0); q.globalAlpha = 1; q.filter = 'none'; q.clearRect(0, 0, w, h); return [c, q] }
    // ---- the letters
    const [txt, q] = layer('titleText'); q.setTransform(px / W, 0, 0, px / W, 0, 0)
    const breathe = 1 + .030 * ease.out(prog(b, 60, 65)) , hit = S(t, 60), jolt = hit > 0 ? Math.exp(-hit * 9) * Math.sin(hit * 38) : 0
    if (b >= 57 && b < 59.5) { const wd = word('Introducing', { font: 'serif-text', size: 92, track: .055 }), k = ease.out(prog(b, 57, 57.2)) * (1 - smooth(prog(b, 59.1, 59.45))); drawWord(q, wd, cx, 296, { a: k, letter: (i, n) => ({ x: (i - (n - 1) / 2) * 3.2 * prog(b, 57, 59.5), blur: 5 * (1 - k) }) }) }
    // ink gathers round what is written, so that it stands on dark ground; round his word only once it stands: before, the ink itself leaves its place free
    const [sh, sq] = layer('titleShade', 480, 270), gatherRound = a => { sq.globalAlpha = a; sq.filter = 'blur(4px)'; sq.drawImage(txt, 0, 0, 480, 270); sq.filter = 'blur(13px)'; sq.drawImage(txt, 0, 0, 480, 270) }
    if (b < 58.3) gatherRound(1)
    if (b >= 57.86 && b < 59.5) { const sc = 1 + .012 * smooth(prog(b, 58, 59.5)); q.save(); q.translate(cx, cy); q.scale(sc, sc); q.translate(-cx, -cy); drawHand(q, m.hand, { x: m.x, y: m.y, scale: m.scale, width: m.width, color: '#fff', a: smooth(prog(b, 57.86, 58.02)) }); q.restore() }
    const set = word('BetterNotes', { font: 'serif', size: m.size })
    if (b >= 59.5) {
      const u = S(t, 59.5), full = u > .325
      const float = i => ({ x: 1.6 * wander(t * .55, i * 3 + 1), y: 2.2 * wander(t * .5, i * 3 + 2), r: .0026 * wander(t * .45, i * 3 + 3) })
      q.save(); q.translate(cx, cy); q.scale(breathe, breathe); q.translate(-cx, -cy)
      if (!full) { const c = morph(film, n => ease.inOut(prog(u - n * .011, 0, .245)), 0, 0, 1.0146); q.globalAlpha = 1; q.drawImage(c, 0, 0, W, H) }
      const crisp = smooth(prog(u, .20, .29))
      if (crisp > 0) drawWord(q, set, cx, m.base, { letter: i => { if (i > 5) return { a: 0 }; const f = float(i), w = full ? 1 : 0; const e = smooth(prog(u, .56, 1.4)); return { a: crisp, x: f.x * e - 13 * jolt, y: f.y * e, r: f.r * e } } })
      // "Notes" comes out of the near and lands on the beat
      const n0 = beat(60) - .13, z = prog(t, n0, beat(60)), after = spring(hit, 4.2, .5)
      if (z > 0) { const near = lerp(3.1, 1, ease.in(z) * .35 + z * .65), mid = m.left + (set.letters[6].x + set.w) / 2
        const land = hit > 0 ? 1 - .035 * Math.exp(-hit * 11) * Math.cos(hit * 30) : near
        drawWord(q, set, cx, m.base, { a: hit > 0 ? 1 : .25 + .75 * z, letter: i => { if (i < 6) return { a: 0 }; const l = set.letters[i], X = m.left + l.x + l.w / 2 - mid, f = float(i), e = smooth(prog(hit, .1, 1)); return { s: land, x: X * (land - 1) + (hit > 0 ? 0 : 420 * (1 - z)) + f.x * e, y: (hit > 0 ? 0 : 60 * (1 - z)) + f.y * e, r: f.r * e, blur: hit > 0 ? 0 : 26 * (1 - z) } } }) }
      q.restore()
    }
    if (b >= 57.98) gatherRound(prog(b, 57.98, 58.3))
    // ---- the water
    const quake = Math.exp(-s * 7) * .0045 + (hit > 0 ? Math.exp(-hit * 9) * .0035 : 0), [fa, fb, mid] = around(t), any = [...held.values()].at(-1), atlas = held.get(fa) || any
    const gone = smooth(prog(b, 63.45, 63.97)), show = page ? smooth(prog(b, 61.6, 62.6)) : 0
    if (show > 0 && pageOf) for (const k of Object.keys(pageOf)) if (typeof pageOf[k] === 'number' && k !== 'fade') L[k] = lerp(L[k], pageOf[k], smooth(prog(b, 62.6, 63.9)))
    let sheet = page || txt; if (page && b < 63.6) { const [pb, pq] = layer('titlePage', 960, 540); pq.drawImage(page, 0, 0, 960, 540); pq.filter = `blur(${lerp(9, 0, smooth(prog(b, 62, 63.5)))}px)`; pq.drawImage(page, 0, 0, 960, 540); sheet = pb }
    const c = gl.run(WATER, { ink: { image: atlas, slot: 'title-ink', key: fa }, ink2: { image: held.get(fb) || any, slot: 'title-ink2', key: fb }, mid, page: { image: sheet, slot: 'title-page' }, text: { image: txt, slot: 'title-text' }, shade: { image: sh, slot: 'title-shade' }, shake: [quake * Math.sin(s * 71), quake * Math.cos(s * 57)], zoom: (1 + quake * 2.2) * (1 + 1.1 * prog(b, 62.7, 64) ** 2.4), dens: 1 - gone, show, front: (b < 57.8 ? 0 : b < 59.5 ? .10 : .075) * (1 - gone), has: 1, hard: .5, expo: lerp(1, .74, smooth(prog(b, 61.4, 62.6))), gather: 2.2 * (1 - smooth(prog(b, 61.9, 62.9))) }, px, px * 9 / 16)
    g.drawImage(c, 0, 0, W, H)
  },
}
