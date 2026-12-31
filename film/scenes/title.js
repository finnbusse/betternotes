// It hits. Royal blue ink in white water, a real flow (tools/fluid/ink.cpp -> data/fluid), the biggest moment of the film.
// FIRST picture (beat 56): the night has turned white, the drop stands where it was (960, 540), as ink. LAST picture (beat 64): exactly the first picture of `write`: the ink has
// opened from the middle and uncovered the page. The letters are nothing but clear water in the ink: one looks through them on the page beneath, so they need not go away, the ink does.
// 57 Introducing; 57.4-58 the cloud runs backwards into order: the grains that stand in his word at 58 were marked, and leave their places free on the way there; 59.65-60 it turns letter by letter into the set word; 60 Notes. "Introducing" stays above the finished name until 62.
import { W, H, beat, prog, lerp, ease, spring, wander, clamp, smooth } from '../lib/base.js'
import { word, drawWord } from '../lib/type.js'
import { drawHand, hand } from '../lib/hand.js'
import * as gl from '../lib/gl.js'
const cx = W / 2, cy = H / 2, T0 = beat(56), S = (t, b) => t - beat(b)
let info, m, held = new Map(), page, pageOf
const WATER = `uniform sampler2D ink, ink2, page, text, shade, cloud; uniform float mid; uniform vec2 shake; uniform float zoom, dens, show, front, has, hard, gather, expo, flowT;
float code(float v){ return -log(max(1.-v,.0035))/.42; }
vec3 at(sampler2D k, vec2 u){ float a=texture(k,vec2(u.x,.6+u.y*.4)).r, b=texture(k,vec2(u.x,.2+u.y*.4)).r, c=texture(k,vec2(min(u.x,.998)*.5,.0004+u.y*.1992)).r; return vec3(code(a),b*b*2.,code(c)); }
vec3 atl(vec2 u){ u=clamp(u,vec2(.0006),vec2(.9994)); vec3 a=at(ink,u); return mid>.001?mix(a,at(ink2,u),mid):a; }
void main(){ vec2 u=(uv-.5)/zoom+.5+shake; vec3 k=atl(u); float d=k.x*dens*has, l=k.y*expo, f=k.z*dens*has;
  // behind "Introducing" the cloud is thin: there real ink from the thick of the same flow, half a picture lower, stands in front of it
  // its edge is torn as ink is
  vec2 q=uv*vec2(1.78,1.), wv=vec2(fbm(q*4.5+vec2(0.,-flowT*.10)),fbm(q*4.5+vec2(9.,flowT*.07)))-.47; float cw=texture(cloud,uv+wv*vec2(.20,.15)).a*has;
  if(cw>.004){ vec3 k2=atl(u+vec2(.03,-.50)+wv*.02); float n=fbm(q*15.+wv*2.5), w2=smoothstep(.0,.75,cw*1.25-n*.75*(1.-cw*.6))*k2.x*.7*dens; l=mix(l,k2.y*expo*1.16,1.-exp(-w2*.9)); d+=w2; }
  float m=texture(text,uv).a, sh=texture(shade,uv+vec2(-.0045,.010)).a*has; d+=gather*sh*(.42+.58*smoothstep(0.,1.6,d))*dens;
  // what one sees through: red goes first, then green; a little is always violet, as school ink is
  vec3 SIG=vec3(1.26,.93,.40); vec3 T=exp(-SIG*d);
  float r=length((uv-vec2(.42,.62))*vec2(1.78,1.)); vec3 water=mix(vec3(.990,.991,.990),vec3(.918,.934,.958),smoothstep(.30,1.45,r));
  vec3 bg=mix(water,texture(page,uv).rgb,show);
  // what the ink throws back: deep in the folds, royal where the light lies on it, pale only at the very crest
  float e=clamp(l,0.,1.6); vec3 body=mix(vec3(.010,.016,.070),vec3(.040,.088,.335),smoothstep(.06,.80,e)); body=mix(body,vec3(.105,.210,.610),smoothstep(.74,1.42,e)); body+=vec3(.20,.22,.20)*smoothstep(1.30,1.75,l);
  float solid=1.-exp(-d*.62);
  vec3 c=bg*T+body*solid*(1.-hard*sh*(1.-m)); vec3 hole=bg*exp(-SIG*f*front); hole*=mix(vec3(1.),vec3(.46,.64,1.),solid*solid*(1.-smoothstep(0.,.9,m))*(1.-show)); c=mix(c,hole,m); o=vec4(c,1.); }`
const name = i => `data/${info.dir}/${String(i).padStart(4, '0')}.jpg`
// which pictures of the flow stand round this moment, and how far between them we are (the clock of the film may be bent to the music, so any moment can be asked for).
// Where only every second one was kept, it looks half a picture later: then every frame of the film lies between two, always equally soft.
function around(t) { const L = info.frames, find = f => { let i = 0, j = L.length - 1; while (i < j) { const n = (i + j + 1) >> 1; if (L[n] <= f + 1e-4) i = n; else j = n - 1 } return i }
  let f = clamp(Math.max(0, t - T0) * 60, 0, L.at(-1)), i = find(f); if (L[i + 1] - L[i] === 2) { f = Math.min(f + .5, L.at(-1)); i = find(f) }
  const a = L[i], b = L[Math.min(i + 1, L.length - 1)]; if (b === a) return [a, a, 0]; const k = (f - a) / (b - a); return b - a === 1 && k < .15 ? [a, a, 0] : b - a === 1 && k > .85 ? [b, b, 0] : [a, b, k] }
async function load(i) { if (held.has(i)) return held.get(i); const b = await createImageBitmap(await (await fetch(name(i))).blob(), { imageOrientation: 'flipY' }); held.set(i, b); while (held.size > 4) { const k = held.keys().next().value; held.get(k).close?.(); held.delete(k) } return b }
/** The name as one word, with .035 em more air between r and N: the two must not touch. */
let named; const name11 = size => { if (named) return named; const w = word('BetterNotes', { font: 'serif', size }), k = .035 * size; return named = { ...w, w: w.w + k, letters: w.letters.map(l => l.i > 5 ? { ...l, x: l.x + k } : l) } }
/** His word in its six letters: [from, to] of the writing (0..1) and the middle of each, in the units of the hand. t and e hang together in one stroke, cut where the bar of the t ends. */
let six; const letters6 = () => { if (six) return six; const h = hand(m.hand), P = h.parts, c = P[5]; let j = 0; while (c.s[2 * j] <= 33.2) j++
  const cut = c.from + c.len[j], end = i => P[i].from + P[i].l, span = [[P[0].from, end(0)], [P[1].from, end(1)], [P[2].from, end(3)], [P[4].from, cut], [cut, end(5)], [P[6].from, end(6)]]
  return six = span.map(([a, z]) => { let lo = 1e9, hi = -1e9; for (const q of P) for (let i = 0; i < q.n; i++) { const at = q.from + q.len[i]; if (at >= a - 1e-3 && at <= z + 1e-3) { lo = Math.min(lo, q.s[2 * i]); hi = Math.max(hi, q.s[2 * i]) } } return { from: a / h.total, p: z / h.total, mid: (lo + hi) / 2 } }) }
const HIT = 59.985, FLIP = i => HIT - (5 - i) * .067          // beats: the letters turn from hand to type one after the other, the last one with "Notes" on 60 (a hair before, so that the picture on the beat has it)
export default {
  async load(film) { info = await (await fetch('data/fluid/clip.json')).json(); if (!info.frames) info.frames = Array.from({ length: Math.floor(info.last / info.step) + 1 }, (_, i) => i * info.step); m = await (await fetch('data/title/morph.json')).json() },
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
    const [cl, cq] = layer('titleCloud', 240, 135), down = ease.inOut(prog(b, 59.5, HIT))
    if (b >= 57 && b < 62) { const wd = word('Introducing', { font: 'serif-text', size: 92, track: .055 }), k = ease.out(prog(b, 57, 57.2)) * (1 - smooth(prog(b, 61.65, 62))), y = lerp(262, 322, down); drawWord(q, wd, cx, y, { a: k, letter: (i, n) => ({ x: (i - (n - 1) / 2) * 3.2 * prog(b, 57, 59.5), blur: 5 * (1 - k) }) })
      cq.globalAlpha = k; cq.filter = 'blur(12px)'; cq.fillStyle = '#fff'; cq.beginPath(); cq.ellipse(120, (y - 30) / 8, 58, 17, 0, 0, 7); cq.fill() }
    // ink gathers round what is written, so that it stands on dark ground; round his word only once it stands: before, the ink itself leaves its place free
    const [sh, sq] = layer('titleShade', 480, 270), gatherRound = a => { sq.globalAlpha = a; sq.filter = 'blur(4px)'; sq.drawImage(txt, 0, 0, 480, 270); sq.filter = 'blur(13px)'; sq.drawImage(txt, 0, 0, 480, 270) }
    if (b < 58.3) gatherRound(1)
    const set = name11(m.size), left = cx - set.w / 2
    if (b >= 57.86 && b < HIT) { const sc = 1 + .012 * smooth(prog(b, 58, 59.3)), at = { x: m.x, y: m.y, scale: m.scale, width: m.width, color: '#fff' }; q.save(); q.translate(cx, cy); q.scale(sc, sc); q.translate(-cx, -cy)
      if (b < 59.1) drawHand(q, m.hand, { ...at, a: smooth(prog(b, 57.86, 58.02)) })
      else { const six = letters6(), to = i => left + set.letters[i].x + set.letters[i].w / 2, X0 = i => m.x + six[i].mid * m.scale, e = ease.inOut(prog(b, 59.1, FLIP(0))), small = (to(5) - to(0)) / (X0(5) - X0(0)); six.forEach((l, i) => { if (b >= FLIP(i)) return; const X = X0(i), k = lerp(1, small, e); // the whole word makes room for "Notes", then it turns
        q.save(); q.translate(lerp(X, to(i), e), m.base); q.scale(k, k); q.translate(-X, -m.base); drawHand(q, m.hand, { ...at, from: l.from, p: l.p }); q.restore() }) }
      q.restore() }
    if (b >= FLIP(0)) {
      const float = i => ({ x: 1.6 * wander(t * .55, i * 3 + 1), y: 2.2 * wander(t * .5, i * 3 + 2), r: .0026 * wander(t * .45, i * 3 + 3) })
      q.save(); q.translate(cx, cy); q.scale(breathe, breathe); q.translate(-cx, -cy)
      drawWord(q, set, cx, m.base, { letter: i => { if (i > 5 || b < FLIP(i)) return { a: 0 }; const f = float(i), e = smooth(prog(hit, .1, 1)); return { x: f.x * e - 13 * jolt, y: f.y * e, r: f.r * e, s: 1 + .05 * Math.exp(-(t - beat(FLIP(i))) * 26) } } })
      // "Notes" comes out of the near and lands on the beat
      const n1 = beat(HIT), z = prog(t, n1 - .13, n1), there = z >= 1
      if (z > 0 && !there) gatherRound(1)          // while it flies it is only light: ink gathers round it when it has landed
      if (z > 0) { const near = lerp(3.1, 1, ease.in(z) * .35 + z * .65), mid = left + (set.letters[6].x + set.w) / 2
        const land = there ? 1 - .035 * Math.exp(-(t - n1) * 11) * Math.cos((t - n1) * 30) : near
        drawWord(q, set, cx, m.base, { a: there ? 1 : .25 + .75 * z, letter: i => { if (i < 6) return { a: 0 }; const l = set.letters[i], X = left + l.x + l.w / 2 - mid, f = float(i), e = smooth(prog(hit, .1, 1)); return { s: land, x: X * (land - 1) + (there ? 0 : 420 * (1 - z)) + f.x * e, y: (there ? 0 : 120 * (land - 1)) + f.y * e, r: f.r * e, blur: there ? 0 : 26 * (1 - z) } } }) }
      q.restore()
    }
    if (b >= 57.98 && !(b < HIT && t > beat(HIT) - .13)) gatherRound(prog(b, 57.98, 58.3))
    // ---- the water
    const quake = Math.exp(-s * 7) * .0045 + (hit > 0 ? Math.exp(-hit * 9) * .0035 : 0), [fa, fb, mid] = around(t), any = [...held.values()].at(-1), atlas = held.get(fa) || any
    const gone = smooth(prog(b, 63.45, 63.97)), show = page ? smooth(prog(b, 61.6, 62.6)) : 0
    if (show > 0 && pageOf) for (const k of Object.keys(pageOf)) if (typeof pageOf[k] === 'number' && k !== 'fade') L[k] = lerp(L[k], pageOf[k], smooth(prog(b, 62.6, 63.9)))
    let sheet = page || txt; if (page && b < 63.6) { const [pb, pq] = layer('titlePage', 960, 540); pq.drawImage(page, 0, 0, 960, 540); pq.filter = `blur(${lerp(9, 0, smooth(prog(b, 62, 63.5)))}px)`; pq.drawImage(page, 0, 0, 960, 540); sheet = pb }
    const c = gl.run(WATER, { ink: { image: atlas, slot: 'title-ink', key: fa }, ink2: { image: held.get(fb) || any, slot: 'title-ink2', key: fb }, mid, page: { image: sheet, slot: 'title-page' }, text: { image: txt, slot: 'title-text' }, shade: { image: sh, slot: 'title-shade' }, cloud: { image: cl, slot: 'title-cloud' }, shake: [quake * Math.sin(s * 71), quake * Math.cos(s * 57)], zoom: (1 + quake * 2.2) * (1 + 1.1 * prog(b, 62.7, 64) ** 2.4), dens: 1 - gone, show, front: (b < 57.8 ? 0 : b < 59.5 ? .10 : .075) * (1 - gone), has: 1, flowT: s, hard: .5, expo: lerp(1, .74, smooth(prog(b, 61.4, 62.6))), gather: 2.2 * (1 - smooth(prog(b, 61.9, 62.9))) }, px, px * 9 / 16)
    g.drawImage(c, 0, 0, W, H)
  },
}
