function icon(name, size=22) {
  if(!Object.hasOwn(symbols,name)) throw Error('Missing symbol: '+name);
  return `<svg aria-hidden="true" width="${size}" height="${size}" viewBox="0 -960 960 960" fill="currentColor"><path d="${symbols[name]}"/></svg>`;
}

// One bar per second. These are illustrative samples, not device measurements.
const samples = [
  [8,12,10,21,18,14,9,14,17,15,20,32,43,27,23,32,19,18,21,17,9,13,12,16,19,24,32,29,21,23,29,17,13,15,11,9,11,7,8,15,16,13,11,15,22,27,23,21,33,41,47,32,28,30,23,17,19,13,22,18],
  [4,5,9,4,6,9,7,5,4,9,10,12,14,23,16,12,6,8,4,5,4,10,12,12,8,4,7,9,6,9,19,13,12,10,7,6,8,4,5,7,10,9,10,11,17,8,9,12,10,9,14,12,17,10,8,5,8,6,5,4],
];
// Keep both directions on the same scale and never draw pre-connection history.
function sampleAt(series, second) {
  return series[(second + 7) % series.length];
}
function rateAt(direction, second) {
  const kb = sampleAt(samples[direction], second) * 141;
  return kb >= 1024 ? `${(kb / 1024).toFixed(2)} <em>MB/s</em>` : `${kb} <em>KB/s</em>`;
}
function trafficGraph(seconds) {
  const bars = samples.map((series, i) => {
    const count = Math.min(seconds + 1, 60);
    return Array.from({length: count}, (_, j) => {
      const age = count - 1 - j;
      const h = sampleAt(series, seconds - age);
      return `<rect x="${(59-age)*6+.8}" y="${i?51:48-h}" width="4" height="${h}" rx="1.8" fill="var(--line${i})" opacity="${1-age/120}"/>`;
    }).join('');
  }).join('');
  return `<svg viewBox="0 0 360 76" preserveAspectRatio="none" class="graph" aria-label="最近 60 秒的下载和上传速率" role="img">${bars}</svg>`;
}
