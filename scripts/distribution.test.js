const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const read = file => fs.readFileSync(path.join(__dirname, '..', file), 'utf8');

test('clean Linux builds fetch libbox before Gradle and releases use signed ABI splits from the requested tag', () => {
  const release = read('.github/workflows/release.yml');
  for (const workflow of [release, read('.github/workflows/ci.yml')]) {
    assert.match(workflow, /bash scripts\/fetch-libbox\.sh[\s\S]*bash \.\/gradlew /);
    assert.doesNotMatch(workflow, /if:.*secrets\./);
  }
  assert.match(release, /refs\/tags\/\{0\}.*github\.event\.inputs\.tag/);
  assert.equal(release.match(/ref: .*needs\.resolve-tag\.outputs\.commit/g)?.length, 3);
  assert.match(release, /-PwispRequireReleaseSigning .*?-PwispAbiSplits .*?:app:assembleRelease/);
  const abiList = read('app/build.gradle.kts').match(/include\(("arm64-v8a".+)\)/)[1];
  for (const abi of JSON.parse(`[${abiList}]`)) assert.ok(release.includes(abi));
  assert.match(release, /app-\$abi-release\.apk/);
  assert.match(release, /sha256sum .* > SHA256SUMS\.txt/);
  assert.match(read('site/index.html'), /WISP_JWT_SECRET[\s\S]*\.env .*docker compose up/);
});

test('blocked storage does not break language, copy feedback or multi-ABI downloads', async () => {
  const element = () => ({
    dataset: {},
    style: {},
    classList: { toggle() {}, remove() {}, add() {}, contains() { return false; } },
    addEventListener(event, callback) { this[event] = callback; },
    setAttribute(key, value) { this[key] = value; },
    getBoundingClientRect() { return { left: 0, top: 0, width: 24, height: 24 }; },
  });
  const ids = {
    androidApkLink: element(),
    copyDockerBtn: element(),
    themeToggle: element(),
    langMenuBtn: element(),
    langMenuWrap: element(),
  };
  const zh = element();
  zh.dataset.lang = 'zh';
  const root = element();
  let reset;
  const assets = ['Wisp-x86_64.apk', 'Wisp-arm64-v8a.apk.sha256', 'Wisp-arm64-v8a.apk', 'SHA256SUMS.txt']
    .map(name => ({ name, browser_download_url: `https://example.org/${name}` }));
  vm.runInNewContext(read('site/app.js'), {
    document: {
      documentElement: root,
      getElementById: id => ids[id],
      querySelectorAll: selector => selector === '.lang-opt' ? [zh] : [],
      addEventListener() {},
    },
    navigator: { language: 'en', userAgent: 'Android', clipboard: { async writeText() {} } },
    window: {
      location: { search: '' },
      matchMedia: () => ({ matches: false }),
      addEventListener() {},
      innerWidth: 1440,
      innerHeight: 900,
    },
    get localStorage() { throw new Error('storage denied'); },
    URLSearchParams,
    requestAnimationFrame: () => 0,
    setInterval() {}, setTimeout(fn) { reset = fn; }, IntersectionObserver: class { observe() {} },
    fetch: async () => ({ ok: true, json: () => ({ tag_name: 'v2.5.0', assets }) }),
  });
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(ids.androidApkLink.href, 'https://example.org/Wisp-arm64-v8a.apk');
  ids.themeToggle.click({ clientX: 1400, clientY: 32 });
  assert.equal(root.dataset.theme, 'dark');
  await ids.copyDockerBtn.click();
  assert.equal(ids.copyDockerBtn.textContent, 'Copied');
  zh.click({ stopPropagation() {} });
  reset();
  assert.equal(root.lang, 'zh-CN');
  assert.equal(ids.copyDockerBtn.textContent, '复制');
});

test('official website maintains zero middle-dot separators and typographic protocol ticker', () => {
  const html = read('site/index.html');
  const css = read('site/styles.css');
  assert.doesNotMatch(html, /·/);
  assert.match(css, /\.proto-tag\s*\{[\s\S]*border-radius:\s*0/);
});
