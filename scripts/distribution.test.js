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
  assert.equal(release.match(/ref: .*needs\.resolve-tag\.outputs\.commit/g)?.length, 4);
  assert.match(release, /-PwispRequireReleaseSigning .*?-PwispAbiSplits .*?:app:assembleRelease/);
  const abiList = read('app/build.gradle.kts').match(/include\(("arm64-v8a".+)\)/)[1];
  for (const abi of JSON.parse(`[${abiList}]`)) assert.ok(release.includes(abi));
  assert.match(release, /app-\$abi-release\.apk/);
  assert.match(release, /sha256sum .* > SHA256SUMS\.txt/);
  assert.match(read('site/index.html'), /WISP_JWT_SECRET[\s\S]*\.env .*docker compose up/);
});

test('release packages the OAuth runtime and resolves paths before invoking Inno Setup', () => {
  assert.match(read('desktop/build.gradle.kts'), /modules\(.*"jdk\.httpserver"/);
  assert.match(read('.github/workflows/release.yml'), /innosetup[\s\S]*build-windows-setup\.ps1.*release-artifacts/);
  const build = read('scripts/build-windows-setup.ps1');
  for (const dir of ['SourceDir', 'OutputDir']) {
    const resolved = build.indexOf(`$${dir} = (Resolve-Path -LiteralPath $${dir}).ProviderPath`);
    assert.ok(resolved > 0 && resolved < build.indexOf('& $iscc '));
  }
  assert.match(read('desktop/installer/ChineseSimplified.isl'), /^\uFEFF[\s\S]*LanguageName=简体中文/);
  assert.match(read('desktop/installer/wisp-setup.iss'), /Name: "english"[\s\S]*Name: "chinesesimplified"/);
});

async function loadSite({ assets = [], search = '', observers = true, android = true } = {}) {
  const events = {};
  function element(dataset = {}) {
    const classes = new Set();
    return {
      dataset, style: {},
      focus() { events.focused = this; },
      classList: {
        toggle(key, on) { if (on) classes.add(key); else classes.delete(key); },
        add(key) { classes.add(key); }, remove(key) { classes.delete(key); },
        contains(key) { return classes.has(key); },
      },
      addEventListener(event, callback) { this[event] = callback; },
      setAttribute(key, value) { this[key] = value; },
      getAttribute(key) { return this[key]; },
      getBoundingClientRect() { return { left: 0, top: this.top ?? 0, width: 24, height: 24 }; },
    };
  }
  const ids = Object.fromEntries([...read('site/index.html').matchAll(/\bid="([^"]+)"/g)].map(m => [m[1], element()]));
  ids.dockerCmd.textContent = 'docker compose up';
  const zh = element({ lang: 'zh' });
  const rules = element();
  rules['data-i18n'] = 'mock.rules';
  ids.desktopPageTitle['data-i18n'] = 'mock.overview';
  ids.copyDockerBtn['data-i18n'] = 'dl.copy';
  const tabs = ['windows', 'android', 'server'].map(os => element({ os }));
  const ruler = ['hero', 'engine', 'protocols', 'capabilities', 'download'].map(target => element({ target }));
  const selectors = {
    '.lang-opt': [zh], '.d-nav-item': [rules], '.dl-tab': tabs, '.ruler-item': ruler,
    '[data-i18n]': [ids.desktopPageTitle, rules, ids.copyDockerBtn],
  };
  const root = element();
  root.scrollHeight = 5000;
  const timers = {};
  const window = {
    location: { search },
    matchMedia: () => ({ matches: false }),
    addEventListener(event, fn) { this[event] = fn; },
    innerWidth: 1440, innerHeight: 900, scrollY: 0,
  };
  vm.runInNewContext(read('site/app.js'), {
    document: {
      documentElement: root,
      getElementById: id => ids[id],
      querySelectorAll: selector => selectors[selector] || [],
      addEventListener(name, fn) { events[name] = fn; },
    },
    navigator: { language: 'en', userAgent: android ? 'Android' : 'Windows',
      clipboard: { async writeText(text) { assert.equal(text, ids.dockerCmd.textContent); } } },
    window,
    get localStorage() { throw new Error('storage denied'); },
    URL, URLSearchParams,
    requestAnimationFrame: fn => fn(),
    setInterval() {}, setTimeout(fn, ms) { timers[ms] = fn; },
    IntersectionObserver: observers ? class { observe() {} } : undefined,
    fetch: async () => ({ ok: true, json: () => ({ tag_name: 'v2.5.0', assets }) }),
  });
  await new Promise(resolve => setImmediate(resolve));
  return { root, ids, zh, rules, tabs, timers, ruler, window, events };
}

test('inline language rail restores keyboard focus and exposes selection with either motion setting', async () => {
  for (const search of ['', '?motion=off']) {
    const { ids, root, events, zh, timers } = await loadSite({ search });
    assert.equal(root.dataset.motion, search ? 'off' : 'on');
    const toggle = ids.langMenuBtn;
    const click = { stopPropagation() {} };
    toggle.click(click);
    assert.equal(toggle['aria-expanded'], 'true');
    zh.focus();
    events.keydown({ key: 'Escape' });
    assert.equal(events.focused, toggle);
    assert.equal(toggle['aria-expanded'], 'false');
    assert.equal(zh['aria-pressed'], 'false');
    toggle.click(click);
    zh.focus();
    zh.click(click);
    assert.equal(events.focused, toggle);
    assert.equal(toggle['aria-expanded'], 'false');
    if (!search) timers[160]();
    assert.equal(zh['aria-pressed'], 'true');
    assert.equal(root.lang, 'zh-CN');
  }
});

test('blocked storage does not break language, copy feedback or multi-ABI downloads', async () => {
  const assets = ['Wisp-x86_64.apk', 'Wisp-arm64-v8a.apk.sha256', 'Wisp-arm64-v8a.apk', 'SHA256SUMS.txt']
    .map(name => ({ name, browser_download_url: `https://example.org/${name}` }));
  const { ids, root, zh, timers } = await loadSite({ assets });
  assert.equal(ids.androidApkLink.href, 'https://example.org/Wisp-arm64-v8a.apk');
  ids.themeToggle.click();
  assert.equal(root.dataset.theme, 'dark');
  await ids.copyDockerBtn.click();
  assert.equal(ids.copyDockerBtn.textContent, 'Copied');
  zh.click({ stopPropagation() {} });
  timers[160]();
  assert.equal(root.lang, 'zh-CN');
  timers[1800]();
  assert.equal(ids.copyDockerBtn.textContent, '复制');
});

test('malformed release entries do not displace valid assets or the fallback release page', async () => {
  const { ids } = await loadSite({ assets: [
    null, { name: 123 }, { name: 'old.exe', browser_download_url: '/missing' },
    { name: 'helper-arm64.apk', browser_download_url: 'https://example.org/other.apk' },
    { name: 'Wisp-windows-debug-symbols.zip', browser_download_url: 'https://example.org/debug.zip' },
    { name: 'helper.exe', browser_download_url: 'https://example.org/helper.exe' },
    { name: 'Wisp-2.6.0-windows-x64-setup.exe', browser_download_url: 'https://example.org/win-setup.exe' },
    { name: 'Wisp-2.6.0-windows-x64.msi', browser_download_url: 'https://example.org/win.msi' },
    { name: 'Wisp-2.6.0-windows-x64-portable.zip', browser_download_url: 'https://example.org/win.zip' },
    { name: 'Wisp-arm64.apk', browser_download_url: 'http://example.org/wisp.apk' },
  ] });
  assert.equal(ids.winSetupLink.href, 'https://example.org/win-setup.exe');
  assert.equal(ids.winZipLink.href, 'https://example.org/win.zip');
  assert.equal(ids.androidApkLink.href, undefined);
});

test('demo state survives power and language changes; hero restores the advertised platform', async () => {
  for (const android of [true, false]) {
    const { ids, zh, rules, tabs, timers } = await loadSite({ android });
    rules.click();
    ids.syncBloomPhone.click();
    assert.equal(ids.desktopPageTitle.textContent, 'Rules');
    zh.click({ stopPropagation() {} });
    timers[160]();
    assert.equal(ids.desktopPageTitle.textContent, '分流');
    assert.equal(ids.deskStatusLabel.textContent, '已就绪');
    tabs[2].click();
    assert.ok(ids.panelServer.classList.contains('active'));
    ids.heroPrimaryCta.click();
    assert.ok((android ? ids.panelAndroid : ids.panelWindows).classList.contains('active'));
    assert.ok(!ids.panelServer.classList.contains('active'));
  }
});

test('explicit motion=off or missing observers leave content visible and the ruler works in both directions', async () => {
  for (const flags of [{ search: '?motion=off' }, { observers: false }]) {
    const { ids, root, ruler, window } = await loadSite(flags);
    assert.equal(root.dataset.motion, 'off');
    for (const y of [0, 1200, 3900, 4100, 900, 0]) {
      window.scrollY = y;
      ruler.forEach((item, i) => { ids[item.dataset.target].top = [0, 1100, 2200, 3400, 4500][i] - y; });
      window.scroll();
      const active = ruler.filter(item => item.classList.contains('active'));
      assert.equal(active.length, 1);
      assert.equal(active[0].dataset.target, y === 4100 ? 'download' : y === 3900 ? 'capabilities' : y ? 'engine' : 'hero');
    }
  }
});

test('official website maintains zero middle-dot separators and typographic protocol ticker', () => {
  const html = read('site/index.html');
  const css = read('site/styles.css');
  assert.doesNotMatch(html, /·/);
  assert.match(css, /\.proto-tag\s*\{[\s\S]*border-radius:\s*0/);
});

test('only updater-initiated silent upgrades relaunch after the parent exits', () => {
  const setup = read('desktop/installer/wisp-setup.iss');
  assert.match(setup, /skipifnotsilent runasoriginaluser; Check: IsWispUpdate/);
  assert.match(setup, /WizardSilent and \(UpdatePID > 0\)/);
  assert.match(setup, /WaitForSingleObject\(Parent, 60000\)/);
  assert.doesNotMatch(setup, /CloseApplications=force/);
});


test('release builds cannot write to the repository and verify the Windows engine before execution', () => {
  const workflow = read('.github/workflows/release.yml');
  const [build, publish] = workflow.split('  publish-release:');
  assert.match(build, /permissions:\s+contents: read/);
  assert.doesNotMatch(build, /contents: write/);
  assert.match(publish, /permissions:\s+contents: write/);
  assert.equal(workflow.match(/persist-credentials: false/g).length, 5);
  assert.match(read('.github/workflows/ci.yml'), /image: postgres:16[\s\S]*WISP_TEST_DATABASE_URL:[\s\S]*go test -race/);
  assert.match(read('.github/workflows/ci.yml'), /windows-latest[\s\S]*?working-directory: desktop\/service/);
  assert.match(read('desktop/service/sing-box-windows-amd64.sha256').trim(), /^[a-f0-9]{64}$/);
  assert.match(read('scripts/fetch-singbox-windows.ps1'), /Get-FileHash[\s\S]*?throw[\s\S]*?& \$Path version/);
});
