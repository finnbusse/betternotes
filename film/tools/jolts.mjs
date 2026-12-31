// node tools/jolts.mjs : steps through the take of lib/flight.js at 60 a second (no drawing) and lists where camera or drop change their speed most suddenly
globalThis.document ??= { createElement: () => ({ getContext: () => null }) }; globalThis.window ??= globalThis; globalThis.location ??= { search: '' }; globalThis.Path2D ??= class {}
const { shot, WORDS } = await import('../lib/flight.js'), sea = await import('../lib/sea.js')
for (const id in WORDS) sea.words[id] ||= { reach: 6, rect: [0, 0, 1, 1] }
const D = 1 / 60, rows = []; for (let t = 0; t < 10.66; t += D) { const p = shot(t), c = p.cam, o = {}; for (const k in c) if (typeof c[k] === 'number' || c[k]?.length === 3) o[k] = c[k]; o.ball = p.ball.slice(0, 3); o.R = p.ball[3]; o.curl = p.curl; rows.push([t, o]) }
console.log('camera fields', Object.keys(rows[0][1]).join(' '))
const V = (k, i) => { const v = rows[i][1][k]; return typeof v === 'number' ? [v] : [...v] }
for (const k of Object.keys(rows[0][1])) { const a = []; for (let i = 1; i < rows.length - 1; i++) { const p = V(k, i - 1), q = V(k, i), r = V(k, i + 1); if (p.length !== 3 && p.length !== 1) continue; const v1 = Math.hypot(...q.map((x, j) => x - p[j])), v2 = Math.hypot(...r.map((x, j) => x - q[j])), acc = Math.hypot(...r.map((x, j) => x - 2 * q[j] + p[j])); a.push([acc / (Math.max(v1, v2) + (k === 'fwd' ? 2e-3 : k === 'eye' ? .02 : 1e-2 * (Math.hypot(...q) + .1))), rows[i][0], v1, v2]) }
  a.sort((x, y) => y[0] - x[0]); const out = []; for (const x of a) { if (out.every(o => Math.abs(o[1] - x[1]) > .08)) out.push(x); if (out.length > 5) break } console.log(k.padEnd(6), out.map(x => `${x[1].toFixed(2)}s ${x[0].toFixed(2)} (${x[2].toPrecision(2)}>${x[3].toPrecision(2)})`).join('  ')) }
