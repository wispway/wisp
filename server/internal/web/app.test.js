// Run with: node --test server/internal/web/app.test.js
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const { setImmediate: tick } = require('node:timers/promises');

const source = fs.readFileSync(`${__dirname}/static/app.js`, 'utf8');
const html = fs.readFileSync(`${__dirname}/static/index.html`, 'utf8');
const admin = { accountId: 'a', username: 'alice', email: '', role: 'admin', token: 'old', refreshToken: 'first' };
const rotated = { ...admin, token: 'new', refreshToken: 'second' };

// Drive the real event listeners with only the DOM operations used by the console.
class Element {
  children = [];
  events = {};
  value = '';
  textContent = '';
  elements = [ { disabled: false, focus() {} } ];
  classList = {
    toggle: (name, on) => { this[name] = on; },
    contains: (name) => !!this[name],
    add: (name) => { this[name] = true; },
    remove: (name) => { this[name] = false; },
  };
  get firstChild() { return this.children[0]; }
  append(...children) { this.children.push(...children); }
  removeChild(child) { this.children.splice(this.children.indexOf(child), 1); }
  setAttribute(name, value) { this[name] = value; }
  querySelector() { return this.elements[0]; }
  addEventListener(type, handler) { this.events[type] = handler; }
  emit(type) { return this.events[type]({ currentTarget: this, preventDefault() {} }); }
  cloneNode() { return new Element(); }
  reset() { this.wasReset = true; }
}

function consoleApp(session = admin, blocked = false) {
  const nodes = new Map();
  const $ = id => {
    assert.ok(nodes.has(id), `unknown HTML id: ${id}`);
    return nodes.get(id);
  };
  function mount(fragment) {
    for (const [, id] of fragment.matchAll(/ id="([^"]+)"/g)) nodes.set(id, new Element());
    $('shell-view').replaceWith = () => mount(html.slice(html.indexOf('<div id="shell-view"'), html.indexOf('<div id="toast-host"')));
  }
  mount(html);
  const groups = new Map();
  for (const [selector, key] of [['#sidebar-nav .nav-item', 'tab'], ['#invite-filter .seg-btn', 'filter'], ['#release-platform-filter .seg-btn', 'platform']]) {
    const buttons = Array.from(html.matchAll(new RegExp(`data-${key}="([^"]*)"`, 'g')), ([, value]) => {
      const btn = new Element();
      btn.dataset = { [key]: value };
      return btn;
    });
    groups.set(selector, buttons);
  }
  const click = value => [...groups.values()].flat().find(btn => Object.values(btn.dataset).includes(value)).emit('click');
  const sessionStorage = {
    value: JSON.stringify(session),
    getItem() { return this.value; },
    setItem(key, value) { this.value = value; },
    removeItem() { this.value = null; },
  };
  const localStorage = { ...sessionStorage, value: null };
  const requests = [];
  const window = {
    matchMedia: () => ({ matches: false }),
    get localStorage() { if (blocked) throw Error('blocked'); return localStorage; },
    get sessionStorage() { if (blocked) throw Error('blocked'); return sessionStorage; },
  };
  vm.runInNewContext(source, {
    window, URL, TextEncoder, AbortSignal, crypto: require('node:crypto').webcrypto,
    document: { body: new Element(), getElementById: $, createElement: () => new Element(), querySelectorAll: selector => groups.get(selector) || [] },
    fetch: (path, options) => new Promise(resolve => {
      const req = { path, ...options, reply(status, data = {}) { resolve(Response.json(data, { status })); } };
      if (path === '/readyz') req.reply(200);
      else requests.push(req);
    }),
  });
  return { $, requests, click, stored: () => JSON.parse(sessionStorage.value) };
}

test('announcement publishing is single-flight and reloads only the announcement list', async () => {
  const { $, requests } = await ready();
  const form = $('announcement-form');
  $('ann-id').value = '';
  $('ann-title').value = ' Maintenance ';
  $('ann-body').value = ' Tonight ';
  $('ann-active').checked = true;
  const submit = form.emit('submit');
  await form.emit('submit');
  assert.equal(requests.length, 1);
  const post = requests.shift();
  assert.equal(post.path, '/admin/announcements');
  assert.deepEqual(JSON.parse(post.body), { title: 'Maintenance', body: 'Tonight', level: 'info', active: true });
  post.reply(201);
  await submit;
  assert.equal(form.wasReset, true);
  assert.equal(form.elements[0].disabled, false);
  assert.deepEqual(requests.map(r => r.path), ['/admin/announcements']);
  requests.shift().reply(200, { announcements: [{ id: 'ann_1', title: 'Maintenance', body: 'Tonight', active: true }] });
  await tick();
  assert.equal($('ann-count').textContent, '1 条');
  assert.equal($('announcements-list').firstChild.firstChild.firstChild.firstChild.textContent, 'Maintenance');
});

async function ready() {
  const app = consoleApp();
  app.requests.splice(0).forEach(req => req.reply(200));
  await tick();
  return app;
}

test('parallel and late 401s share one rotation and retry with the new access token', async () => {
  const { requests, stored } = consoleApp();
  const [stats, logs, releases, settings] = requests.splice(0);
  stats.reply(401);
  logs.reply(401);
  await tick();
  assert.deepEqual(requests.map(r => r.path), ['/v1/auth/refresh']);
  const refresh = requests.shift();
  assert.equal(refresh.redirect, 'error');
  assert.deepEqual(JSON.parse(refresh.body), { refreshToken: 'first' });
  refresh.reply(200, rotated);
  await tick();
  releases.reply(401);
  settings.reply(401);
  await tick();
  assert.deepEqual(stored(), { ...rotated, avatarUrl: '' });
  assert.deepEqual(requests.map(r => r.path).sort(), [stats.path, logs.path, releases.path, settings.path].sort());
  for (const req of requests) {
    assert.equal(req.redirect, 'error');
    assert.equal(req.headers.Authorization, 'Bearer new');
    req.reply(200);
  }
});

test('logout detaches pending rotation, clears drafts and retries remote logout only', async () => {
  const { $, requests, stored } = consoleApp();
  const [stats, logs, releases, settings] = requests.splice(0);
  stats.reply(401);
  await tick();
  const refresh = requests.shift();
  $('ud-new-password').value = 'draft';
  $('inv-created-codes').textContent = 'old code';
  const logout = $('btn-logout').emit('click');
  assert.equal(stored(), null);
  assert.equal($('login-view').hidden, false);
  assert.equal($('ud-new-password').value, '');
  assert.equal($('inv-created-codes').textContent, '');
  requests.shift().reply(401);
  await tick();
  refresh.reply(200, rotated);
  await tick();
  assert.deepEqual(requests.map(r => r.path), ['/v1/auth/logout']);
  assert.equal(requests[0].headers.Authorization, 'Bearer new');
  requests.shift().reply(200);
  await logout;
  assert.equal(stored(), null);
  const login = $('login-form').emit('submit');
  const next = { ...admin, accountId: 'b', username: 'bob' };
  requests.shift().reply(200, next);
  await login;
  logs.reply(401);
  releases.reply(403);
  settings.reply(200, { requireInvite: true });
  await tick();
  assert.equal(requests.length, 4);
  assert.deepEqual(stored(), { ...next, avatarUrl: '' });
});

test('transient refresh errors retain the session; admin denial or missing rotation ends it', async () => {
  for (const status of [503, 429, 401, 403, 200]) {
    const { $, requests, stored } = consoleApp();
    requests[0].reply(401);
    await tick();
    requests[4].reply(status, status === 200 ? { ...rotated, refreshToken: undefined } : {});
    await tick();
    const transient = status === 503 || status === 429;
    assert.deepEqual(stored(), transient ? admin : null);
    assert.equal($('login-view').hidden, transient);
  }
  const { requests, stored } = consoleApp();
  requests[0].reply(403);
  await tick();
  assert.equal(stored(), null);
});

test('blocked storage and malformed saved sessions still allow a console login', async () => {
  for (const blocked of [true, false]) {
    const { $, requests } = consoleApp({ token: 'orphan' }, blocked);
    assert.equal($('login-view').hidden, false);
    const login = $('login-form').emit('submit');
    const req = requests.shift();
    assert.equal(JSON.parse(req.body).adminOnly, true);
    req.reply(200, admin);
    await login;
    assert.equal($('login-view').hidden, true);
  }
});

test('late searches, device loads and revocations cannot change the selected account', async () => {
  const { $, requests } = await ready();
  const users = [admin, { accountId: 'b', username: 'bob' }];
  $('user-search-form').emit('submit');
  $('user-search-input').value = 'b';
  $('user-search-form').emit('submit');
  const [oldSearch, search] = requests.splice(0);
  search.reply(200, { users });
  await tick();
  oldSearch.reply(200, { users: [] });
  await tick();
  const choose = i => $('users-tbody').children[i].emit('click');
  const list = () => $('ud-devices-list');
  choose(0);
  $('ud-new-password').value = 'draft';
  choose(1);
  assert.equal($('ud-new-password').value, '');
  const [old, current] = requests.splice(0);
  current.reply(200, { devices: [{ name: 'bob phone', deviceId: 'phone' }] });
  await tick();
  old.reply(200, { devices: [] });
  await tick();
  assert.equal($('ud-device-count').textContent, '1');
  const revoke = list().firstChild.children[1].emit('click');
  assert.equal(requests[0].path, '/admin/users/b/devices/phone');
  choose(0);
  assert.equal(list().children.length, 0);
  requests.shift().reply(200);
  await revoke;
  assert.equal($('ud-id').textContent, 'a');
  assert.equal(requests.length, 1);
  requests.shift().reply(200, { devices: [] });
});

test('password bounds are UTF-8 bytes and resetting self signs out', async () => {
  const { $, requests, stored } = await ready();
  $('user-search-form').emit('submit');
  requests.shift().reply(200, { users: [admin] });
  await tick();
  $('users-tbody').firstChild.emit('click');
  requests.shift().reply(200, { devices: [] });
  $('ud-new-password').value = '密'.repeat(43);
  await $('ud-reset-pw-form').emit('submit');
  assert.equal(requests.length, 0);
  $('ud-new-password').value = '新密码';
  const submit = $('ud-reset-pw-form').emit('submit');
  assert.equal(requests[0].method, 'PATCH');
  requests.shift().reply(200, admin);
  await submit;
  assert.equal(stored(), null);
});

test('numeric form values use the entire exponent and invalid JSON does not clear a draft', async () => {
  const { $, requests } = await ready();
  $('inv-count').value = '1e1';
  $('inv-max-uses').value = '2e2';
  $('inv-expires').value = '1e3';
  const create = $('invite-create-form').emit('submit');
  const req = requests.shift();
  assert.deepEqual(JSON.parse(req.body), { count: 10, maxUses: 200, expiresInHours: 1000, note: '' });
  req.reply(400);
  await create;
  $('rel-code').value = '2e4';
  $('rel-asset-size').value = '3e6';
  const form = $('release-form');
  const save = form.emit('submit');
  await form.emit('submit');
  assert.equal(requests.length, 1);
  const release = JSON.parse(requests[0].body);
  assert.equal(release.versionCode, 20000);
  assert.equal(release.assets[0].sizeBytes, 3000000);
  requests.shift().reply(200, null);
  await save;
  assert.ok(!form.wasReset);
  assert.equal(form.elements[0].disabled, false);
});


test('latest release platform wins even when the independent policy feed fails', async () => {
  const { $, requests, click } = await ready();
  click('android');
  click('windows');
  const [old, firstPolicy, latest, policy] = requests.splice(0);
  assert.match(latest.path, /platform=windows/);
  policy.reply(503);
  latest.reply(200, { releases: [{ platform: 'windows', versionName: '2.3', versionCode: 23 }] });
  await tick();
  firstPolicy.reply(404);
  old.reply(200, { releases: [] });
  await tick();
  assert.match($('releases-list').firstChild.firstChild.firstChild.firstChild.textContent, /Windows/);
  assert.equal($('toast-host').children.length, 1);
});

test('expired invites are not labelled revoked and notes render as literal text', async () => {
  const { $, requests, click } = await ready();
  click('invites');
  const [invReq, setReq] = requests.splice(0);
  assert.match(invReq.path, /\/admin\/invites/);
  assert.equal(setReq.path, '/admin/settings');
  invReq.reply(200, { invites: [
    { code: 'A', expiresAt: '2000-01-01T00:00:00Z', note: '<b>note</b>' },
    { code: 'B', revoked: true },
  ] });
  setReq.reply(200, { requireInvite: true });
  await tick();
  assert.equal($('reg-require-invite').checked, true);
  assert.equal($('reg-policy-tag').textContent, '仅邀请注册');
  click('expired');
  const rows = $('invites-tbody').children;
  assert.equal(rows.length, 1);
  assert.equal(rows[0].children[3].textContent, '<b>note</b>');
  click('revoked');
  assert.equal(rows.length, 1);
  assert.equal(rows[0].firstChild.textContent, 'B');
});

test('registration policy toggle patches /admin/settings and reverts on failure', async () => {
  const { $, requests, click } = await ready();
  click('invites');
  const [invReq, setReq] = requests.splice(0);
  invReq.reply(200, { invites: [] });
  setReq.reply(200, { requireInvite: true });
  await tick();

  const toggle = $('reg-require-invite');
  toggle.checked = false;
  const openPatch = toggle.emit('change');
  const req1 = requests.shift();
  assert.equal(req1.method, 'PATCH');
  assert.equal(req1.path, '/admin/settings');
  assert.deepEqual(JSON.parse(req1.body), { requireInvite: false });
  req1.reply(200, { requireInvite: false });
  await openPatch;
  assert.equal(toggle.checked, false);
  assert.equal($('reg-policy-tag').textContent, '开放注册');

  toggle.checked = true;
  const failPatch = toggle.emit('change');
  requests.shift().reply(500, { message: 'db error' });
  await failPatch;
  assert.equal(toggle.checked, false);
  assert.equal($('reg-policy-tag').textContent, '开放注册');
});

test('registration policy stays disabled until the latest valid read and is not refreshed during PATCH', async () => {
  const { $, requests, click } = await ready();
  const toggle = $('reg-require-invite');
  click('invites');
  assert.equal(toggle.disabled, true);
  const [inv, old] = requests.splice(0);
  inv.reply(200);
  $('btn-refresh').emit('click');
  requests.shift().reply(200);
  requests.shift().reply(200, { requireInvite: 'false' });
  await tick();
  assert.equal(toggle.disabled, true);
  assert.equal($('reg-policy-tag').textContent, '读取失败');
  await toggle.emit('change');
  assert.equal(requests.length, 0);

  click('invites');
  requests.shift().reply(200);
  requests.shift().reply(200, { requireInvite: true });
  await tick();
  assert.equal(toggle.disabled, false);
  toggle.checked = false;
  const patch = toggle.emit('change');
  const save = requests.shift();
  $('btn-refresh').emit('click');
  assert.equal(toggle.disabled, true);
  assert.equal(requests.length, 1);
  requests.shift().reply(200);
  save.reply(200, { requireInvite: false });
  await patch;
  old.reply(200, { requireInvite: true });
  await tick();
  assert.equal(toggle.disabled, false);
  assert.equal(toggle.checked, false);
  assert.equal($('reg-policy-tag').textContent, '开放注册');
  toggle.checked = true;
  const malformed = toggle.emit('change');
  requests.shift().reply(200, {});
  await malformed;
  assert.equal(toggle.checked, false);
});

test('detached settings PATCH cannot revert a new admin’s policy', async () => {
  const { $, requests, click } = await ready();
  click('invites');
  requests.shift().reply(200);
  requests.shift().reply(200, { requireInvite: true });
  await tick();
  $('reg-require-invite').checked = false;
  const patch = $('reg-require-invite').emit('change');
  const save = requests.shift();
  const logout = $('btn-logout').emit('click');
  requests.shift().reply(200);
  await logout;
  const login = $('login-form').emit('submit');
  requests.shift().reply(200, { ...admin, accountId: 'b' });
  await login;
  requests.splice(0).forEach(req => req.reply(200));
  click('invites');
  requests.shift().reply(200);
  requests.shift().reply(200, { requireInvite: false });
  await tick();
  save.reply(500);
  await patch;
  assert.equal($('reg-require-invite').checked, false);
  assert.equal($('reg-policy-tag').textContent, '开放注册');
});

test('audit logs render human-readable actor, target and summary without raw JSON', async () => {
  const { $, requests, click } = await ready();
  click('audit');
  const req = requests.shift();
  assert.match(req.path, /\/admin\/audit-logs/);
  req.reply(200, {
    logs: [
      {
        id: 1,
        actorUserId: 'usr_abc',
        actorUsername: 'is_debug',
        action: 'auth.oauth_login',
        targetType: 'device',
        targetId: 'win_1234',
        ipAddress: '60.179.81.57',
        detail: { platform: 'windows', provider: 'google' },
        createdAt: '2026-12-28T03:26:00Z',
      },
      {
        id: 2,
        actorUserId: 'usr_admin',
        actorUsername: 'admin',
        action: 'admin.settings.update',
        targetType: 'settings',
        targetId: 'registration',
        ipAddress: '2605:52c0:2:6bb9:be24:11ff:fe80:42a8',
        detail: { requireInvite: false },
        createdAt: '2026-12-28T03:25:00Z',
      },
    ],
  });
  await tick();
  const rows = $('audit-tbody').children;
  assert.equal(rows.length, 2);
  assert.equal(rows[0].children[2].textContent, 'is_debug');
  assert.equal(rows[0].children[3].textContent, 'Windows 客户端');
  assert.equal(rows[0].children[5].textContent, '通过 Google 登录，Windows');
  assert.equal(rows[1].children[2].textContent, 'admin');
  assert.equal(rows[1].children[3].textContent, '注册策略');
  assert.equal(rows[1].children[5].textContent, '关闭强制邀请码，开放注册');
  assert.ok(!rows[0].children[5].textContent.includes('{'));
});

test('avatar rendering rejects untrusted origins and late errors cannot replace a refreshed profile', async () => {
  for (const avatarUrl of ['javascript:alert(1)', 'https://googleusercontent.com.example.org/p',
    'https://user@avatars.githubusercontent.com/u', 'https://lh3.googleusercontent.com:8443/p']) {
    const { $ } = consoleApp({ ...admin, avatarUrl });
    assert.equal($('admin-avatar').textContent, 'A');
    assert.equal($('admin-avatar').children.length, 0);
  }
  const { $, requests } = consoleApp({ ...admin, avatarUrl: 'https://avatars.githubusercontent.com/u/1' });
  const avatar = $('admin-avatar');
  const old = avatar.firstChild;
  assert.equal(old.referrerPolicy, 'no-referrer');
  requests[0].reply(401);
  await tick();
  const next = { ...rotated, username: 'bob', avatarUrl: 'https://lh3.googleusercontent.com/p' };
  requests.at(-1).reply(200, next);
  await tick();
  assert.equal($('admin-name').textContent, 'bob');
  old.emit('error');
  assert.equal(avatar.firstChild.src, next.avatarUrl);
  avatar.firstChild.emit('error');
  assert.equal(avatar.textContent, 'B');
});

test('a completed publish cannot close a different drawer or reset a later announcement edit', async () => {
  const { $, requests, click } = await ready();
  click('announcements');
  const original = { id: 'ann', updatedAt: '2026-12-28T01:02:03.456789Z', title: 'Title', body: 'Body', active: true };
  requests.shift().reply(200, { announcements: [original] });
  await tick();
  assert.equal($('drawer-announcement').inert, true);
  $('btn-open-ann-drawer').emit('click');
  assert.equal($('drawer-announcement').inert, false);
  $('ann-title').value = 'First';
  $('ann-body').value = 'First draft';
  const form = $('announcement-form');
  const first = form.emit('submit');
  const publish = requests.shift();
  $('drawer-backdrop').emit('click');
  assert.equal($('drawer-announcement').inert, true);
  const actions = $('announcements-list').firstChild.children[1];
  actions.children[2].emit('click');
  publish.reply(201);
  await first;
  assert.ok(!form.wasReset);
  assert.equal($('ann-id').value, 'ann');
  assert.equal($('drawer-announcement').open, true);
  requests.shift().reply(200, { announcements: [{ ...original, updatedAt: '2026-12-29T00:00:00Z' }] });
  await tick();
  const edit = form.emit('submit');
  const req = requests.shift();
  assert.equal(JSON.parse(req.body).expectedUpdatedAt, original.updatedAt);
  $('drawer-backdrop').emit('click');
  $('btn-open-release-drawer').emit('click');
  req.reply(201);
  await edit;
  assert.equal($('drawer-release').open, true);
  assert.equal($('drawer-announcement').inert, true);
});

test('announcement toggles and deletes carry the exact displayed revision', async () => {
  const { $, requests, click } = await ready();
  click('announcements');
  const ann = { id: 'ann', updatedAt: '2026-12-28T01:02:03.456789Z', title: 'Title', body: 'Body', active: true };
  requests.shift().reply(200, { announcements: [ann] });
  await tick();
  const actions = $('announcements-list').firstChild.children[1];
  const toggle = actions.children[1].emit('click');
  const post = requests.shift();
  assert.equal(JSON.parse(post.body).expectedUpdatedAt, ann.updatedAt);
  post.reply(409);
  await toggle;
  const remove = actions.children[3].emit('click');
  const del = requests.shift();
  assert.equal(new URL(del.path, 'https://example.test').searchParams.get('expectedUpdatedAt'), ann.updatedAt);
  del.reply(409);
  await remove;
  assert.equal($('toast-host').children.length, 2);
});

test('audit targets prefer the recorded title and rollback details render as text', async () => {
  const { $, requests, click } = await ready();
  click('audit');
  requests.shift().reply(200, { logs: [
    { action: 'admin.announcement.upsert', targetType: 'announcement', targetLabel: 'renamed', detail: { title: '<b>original</b>' } },
    { action: 'sync.rollback', targetType: 'sync_state', detail: { targetRevision: 3, newRevision: 7 } },
  ] });
  await tick();
  const rows = $('audit-tbody').children;
  assert.equal(rows[0].children[3].textContent, '公告「<b>original</b>」');
  assert.equal(rows[1].children[5].textContent, '回滚至修订版 3，新修订版 7');
});

test('GitHub sync is single-flight and reloads the release feed only on success', async () => {
  const { $, requests } = await ready();
  const btn = $('btn-sync-github-release');
  const first = btn.emit('click');
  await btn.emit('click');
  assert.equal(requests.length, 1);
  const post = requests.shift();
  assert.equal(post.path, '/admin/releases/sync-github');
  assert.equal(post.method, 'POST');
  assert.equal(post.body, '{}');
  post.reply(502, { message: 'failed' });
  await first;
  assert.equal(btn.disabled, false);
  assert.equal(requests.length, 0);
  const retry = btn.emit('click');
  requests.shift().reply(200, { versionName: '2.8.0', releases: [{}] });
  await retry;
  assert.equal(btn.disabled, false);
  assert.deepEqual(requests.map(r => r.path), ['/admin/releases?limit=50', '/v1/policy-data/latest']);
  requests.splice(0).forEach(req => req.reply(200));
  await tick();
});

test('GitHub release audit filter queries the exact sync action and displays its result', async () => {
  const { $, requests } = await ready();
  const action = 'admin.release.sync_github';
  assert.ok(html.includes(`<option value="${action}">`));
  $('audit-action-input').value = action;
  $('audit-action-input').emit('change');
  const req = requests.shift();
  assert.equal(req.path, `/admin/audit-logs?action=${action}&limit=100`);
  req.reply(200, { logs: [{ action, detail: { tag: 'v2.8.0', platforms: 2 } }] });
  await tick();
  assert.equal($('audit-tbody').firstChild.children[5].textContent, '从 GitHub 同步 v2.8.0（2 个平台）');
});
