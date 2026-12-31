// Beats 100-116. FIRST picture (hard cut out of the pupil of `rush`, the last chorus goes on): a white sheet is slapped down, "Every thought you have," on it. LAST picture: "Every thought you have, / written by
// hand." in the middle, "thought" and the whole second line in his writing, the full stop is a drop of ink. `sign` takes the same sentence from lib/closing.js and goes on without a cut.
// The gap breathes with the word in it: the rest of the line makes room like something hung on springs, and the line stays in the middle. The words: lib/words.js.
// Beats: 100 thought, 101 idea (the lamp goes on at 101.47), 102 formula (102.5 simplified), 103 poem (the line breaks), 104 "tpyo" (104.5 corrected), 105 doodle (105.5 opens its eyes), 106 plan, 106.5 melody,
// 107 secret, a whole beat | 108-111.5 the eight blows: with every one a cut a step nearer, another typeface, one more letter in his own hand, the last is the line through the t |
// 112 nothing moves, his "thought" alone fills the picture | 112.32 the eye goes back and finds the whole sentence |
// 112.72-115.3 he writes "written by hand" | 115.5 the drop is the full stop, then the sentence stands (the clock runs slowly till 115.8) and only the light goes over the paper.
import { W, H, beat, lerp, prog, smooth } from '../lib/base.js'
import * as c from '../lib/closing.js'
import { WORDS, rules, blows } from '../lib/words.js'
const PLAY = [[100, 'thought'], [101, 'idea'], [102, 'formula'], [103, 'poem'], [104, 'typo'], [105, 'doodle'], [106, 'plan'], [106.5, 'melody'], [107, 'secret']]
const APART = [0, 0, 8, 20, 40, 68, 100, 136]                             // the blows drive the rest of the line away from his word
let words
export function setUp() {
  c.load(); words = [...PLAY.map(([b, id]) => ({ ...WORDS[id](), from: b, id })), ...blows()]; words.forEach((w, i) => w.to = words[i + 1]?.from ?? 112)
  // the gap opens early for a wider word and closes late behind a wide one, so that nothing is ever squeezed
  const list = []; words.forEach((w, i) => { const n = w.to - w.from, blow = w.from >= 108, was = i ? words[i - 1].w - (words[i - 1].less || 0) : 0, lead = w.w > was ? (n >= 1 ? .17 : blow ? .10 : .15) : .05; list.push([w.from, w.w + (blow ? APART[i - PLAY.length] : 0), blow ? 4.4 : n >= 1 ? 2.8 : 3.6, blow ? .62 : .72, lead]); if (w.less) list.push([w.from + .5, w.w - w.less, 3.0, .7, .06]) })
  list.push([112.32, words[words.length - 1].w, 1.0, 1, 0]); c.setGap(list)
}
const widthAt = (w, b) => w.w - (w.less ? w.less * smooth(prog(b, w.from + .44, w.from + .6)) : 0)
/** In a gap that is still too narrow the letters stand closer; in one that is wider they keep to themselves in the middle of it. */
const room = (w, b, l) => { if (w.from >= 108) return { x: l.gap + (l.w - w.w) / 2, w: w.w, q: 1 }; const own = widthAt(w, b); let q = l.w / own; if (q > 1) q = 1 + (q - 1) * .16; return { x: l.gap + (l.w - own * q) / 2, w: own * q, q } }
export default {
  async load() { setUp() },
  shutter: 1 / 90,
  blur: t => { const b = c.beats(t); if (b < 100.02 || b > 114.5) return 1; if (b > 111.95) return b < 112.36 ? 1 : b < 113.6 ? 5 : b < 114.1 ? 3 : 2; const cut = (b * 2) % 1; if (b > 107.9 && (cut < .045 || cut > .955)) return 1;   // no exposure across a cut
    const v = Math.abs(c.line1(t + .004).x - c.line1(t - .004).x) / .008; return v < 160 ? 1 : Math.min(7, Math.ceil(v / 80 / 2.6)) },
  draw(g, t, film) {
    const b = c.beats(t); film.look = { ...film.look, grain: .04, vignette: .05, bloom: .10, fringe: .35 }
    c.view(g, t); c.ground(g, film, t)
    const l = c.line1(t), y = c.base1(t), now = words.filter(w => b > w.from - .25 && b < w.to + .1).map(w => ({ w, o: { ...room(w, b, l), y, b, t, from: w.from, to: w.to } })), idea = now.find(n => n.w.id === 'idea')
    if (idea) idea.w.light(g, idea.o, q => { c.line(q, t, { edge: 0 }); idea.w.letters(q, idea.o) })
    g.globalCompositeOperation = 'multiply'; rules(g, t, y, 106); c.line(g, t, { edge: idea ? 1 - idea.w.room(b - idea.w.from) : 1 })
    for (const { w, o } of now) { g.save(); if (w.id === 'secret') g.globalCompositeOperation = 'source-over'; if (o.b >= w.from - (w.from >= 108 ? 0 : .16) && o.b < w.to) w.draw(g, o, film); g.restore() }
    if (b >= 107.9) c.ink(g, film, t, q => { for (const { w, o } of now) if (w.hand && o.b >= w.from && o.b < w.to) w.hand(q, o); c.written(q, t) })
    g.globalCompositeOperation = 'source-over'; c.stop(g, t)
  },
}
