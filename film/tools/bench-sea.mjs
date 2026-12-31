import { open } from './shot.mjs'
const w = +(process.argv[2] || 1920), o = await open(`w=960&only=opening,endless`)
console.log(await o.page.evaluate(async w => { const sea = await import('./lib/sea.js'), fl = await import('./lib/flight.js'); const out = []; const px = document.createElement('canvas'); px.width = px.height = 4; const g = px.getContext('2d', { willReadFrequently: true })
  const time = (name, t, n = 2) => { let best = 1e9; for (let i = 0; i < n; i++) { const a = performance.now(); const c = sea.draw(fl.shot(t), w, w * 9 / 16); g.drawImage(c, 0, 0, 4, 4); g.getImageData(0, 0, 1, 1); best = Math.min(best, performance.now() - a) } out.push(name + ' ' + best.toFixed(0)) }
  for (const [a,b] of [[8,4],[4,4],[4,2],[8,1],[1,1],[4,1]]) { sea.aniso(a,b); time('notes '+a+' fibre '+b, 6.5, 3) }
  return out.join('\n') }, w)); await o.close()
