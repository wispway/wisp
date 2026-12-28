(() => {
  "use strict";

  const STORAGE_KEY = "wisp_admin_session_v1";
  const THEME_KEY = "wisp_admin_theme";
  const DEVICE_KEY = "wisp_admin_device_id";

  const TAB_TITLES = {
    overview: "系统概览",
    invites: "邀请码管理",
    users: "用户与设备",
    releases: "版本与策略分发",
    announcements: "服务公告",
    audit: "审计日志",
  };

  const ACTION_LABELS = {
    "auth.login": "账号登录",
    "auth.oauth_login": "第三方登录",
    "auth.register": "账号注册",
    "auth.login_failed": "登录失败",
    "auth.logout": "退出登录",
    "auth.refresh_reuse_detected": "刷新凭证复用",
    "auth.change_password": "修改密码",
    "admin.invite.create": "生成邀请码",
    "admin.invite.revoke": "撤销邀请码",
    "admin.user.update": "更新用户",
    "admin.device.revoke": "强制下线设备",
    "admin.release.upsert": "发布客户端版本",
    "admin.policy_data.create": "发布策略数据包",
    "admin.announcement.upsert": "发布服务公告",
    "admin.announcement.delete": "删除服务公告",
    "admin.settings.update": "更新注册策略",
  };

  const $ = (id) => document.getElementById(id);
  const emptyShell = $("shell-view").cloneNode(true);
  const pendingLoads = new Map();
  const stale = new Error("请求已过期");

  function initialState(session) {
    return {
      session,
      tab: "overview",
      invites: [],
      inviteFilter: "all",
      requireInvite: null,
      oauthProviders: [],
      savingPolicy: false,
      users: [],
      selectedUserId: null,
      releases: [],
      releasePlatform: "",
      policyBundle: null,
      announcements: [],
      auditLogs: [],
    };
  }

  // Storage may be disabled or full. Keep the live session usable in memory.
  function readStorage(store, key) {
    try {
      return window[store].getItem(key);
    } catch {
      return null;
    }
  }

  function writeStorage(store, key, value) {
    try {
      if (value === null) window[store].removeItem(key);
      else window[store].setItem(key, value);
    } catch {
      // Do not leave an old, already rotated credential on a failed write.
      if (value !== null) writeStorage(store, key, null);
    }
  }

  function adminCredentials(data) {
    if (!data || data.role !== "admin" || ![data.accountId, data.username, data.token, data.refreshToken]
      .every((s) => typeof s === "string" && s.trim())) return null;
    const { accountId, username, role, token, refreshToken } = data;
    return { accountId, username, email: data.email || "", role, token, refreshToken };
  }

  function loadSession() {
    try {
      return adminCredentials(JSON.parse(readStorage("sessionStorage", STORAGE_KEY)));
    } catch {
      return null;
    }
  }

  let state = initialState(loadSession());

  function saveSession(credentials) {
    state.session = credentials;
    writeStorage("sessionStorage", STORAGE_KEY, JSON.stringify(credentials));
  }

  function endSession() {
    state = initialState(null);
    pendingLoads.clear();
    writeStorage("sessionStorage", STORAGE_KEY, null);
    // Discard account-specific rows, handlers, generated invites and form drafts.
    $("shell-view").replaceWith(emptyShell.cloneNode(true));
    clearEl($("toast-host"));
    bindShellEvents();
    renderAuthState();
  }

  function getDeviceId() {
    let id = readStorage("localStorage", DEVICE_KEY);
    if (!id) {
      const bytes = new Uint8Array(8);
      crypto.getRandomValues(bytes);
      id = "web_" + Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
      writeStorage("localStorage", DEVICE_KEY, id);
    }
    return id;
  }

  // ---- Theme ----
  function initTheme() {
    const saved = readStorage("localStorage", THEME_KEY);
    const dark = saved === "dark" || (saved === null && window.matchMedia("(prefers-color-scheme: dark)").matches);
    document.body.classList.toggle("dark", dark);
  }

  function toggleTheme() {
    const next = !document.body.classList.contains("dark");
    document.body.classList.toggle("dark", next);
    writeStorage("localStorage", THEME_KEY, next ? "dark" : "light");
  }

  // ---- Global Bottom-Right Toast ----
  function showToast(message, kind = "info") {
    const host = $("toast-host");
    if (!host || !message) return;
    while (host.children.length >= 3) {
      host.removeChild(host.firstChild);
    }
    const toast = document.createElement("div");
    toast.className = "toast " + kind;

    const body = document.createElement("div");
    body.className = "toast-body";
    const dot = document.createElement("span");
    dot.className = "toast-dot";
    const msg = document.createElement("span");
    msg.className = "toast-msg";
    msg.textContent = String(message);
    const closeBtn = document.createElement("button");
    closeBtn.type = "button";
    closeBtn.className = "toast-close";
    closeBtn.textContent = "×";
    closeBtn.addEventListener("click", () => toast.remove());

    body.append(dot, msg, closeBtn);
    const bar = document.createElement("div");
    bar.className = "toast-bar";
    bar.addEventListener("animationend", () => toast.remove());

    toast.append(body, bar);
    host.append(toast);
  }

  // ---- Safe API Client with Automatic Refresh Rotation ----
  async function requestJSON(path, options = {}, token) {
    const headers = { Accept: "application/json" };
    if (options.body) headers["Content-Type"] = "application/json";
    if (token) headers.Authorization = "Bearer " + token;
    const resp = await fetch(path, { ...options, headers, signal: AbortSignal.timeout(30000) });
    const data = await resp.json().catch(() => null);
    if (!resp.ok) {
      const msg = (data && (data.message || data.error)) || ("请求失败（HTTP " + resp.status + "）");
      throw Object.assign(new Error(msg), { status: resp.status });
    }
    if (!data || typeof data !== "object" || Array.isArray(data)) {
      throw new Error("服务器返回的数据格式无效");
    }
    return data;
  }

  // One identity per login, one flight per identity. Never serialize a promise.
  const refreshes = new WeakMap();
  function refreshAccessToken(session) {
    if (refreshes.has(session)) return refreshes.get(session);
    const pending = requestJSON("/v1/auth/refresh", {
      method: "POST",
      body: JSON.stringify({ refreshToken: session.refreshToken }),
    }).then((data) => {
      const next = adminCredentials(data);
      if (!next || next.accountId !== session.accountId || next.refreshToken === session.refreshToken) {
        throw Object.assign(new Error("登录会话已失效，请重新登录"), { status: 401 });
      }
      // A detached session may still finish its remote logout, never sign back in.
      Object.assign(session, next);
      if (session === state.session) saveSession(session);
    }).finally(() => refreshes.delete(session));
    refreshes.set(session, pending);
    return pending;
  }

  async function apiFetch(path, options = {}, session = state.session) {
    const loggingOut = path === "/v1/auth/logout";
    const current = () => session && (session === state.session || loggingOut);
    if (!current()) throw stale;
    const { token, refreshToken } = session;
    try {
      let data;
      try {
        data = await requestJSON(path, options, token);
      } catch (err) {
        if (err.status !== 401 || !current()) throw err;
        // A late 401 may belong to a request sent before another call rotated.
        if (session.refreshToken === refreshToken) await refreshAccessToken(session);
        if (!current()) throw stale;
        data = await requestJSON(path, options, session.token);
      }
      if (!current()) throw stale;
      return data;
    } catch (err) {
      if (!current()) throw stale;
      if (!loggingOut && (err.status === 401 || err.status === 403)) {
        endSession();
        reportError(err);
        throw stale;
      }
      throw err;
    }
  }

  function reportError(err) {
    if (err !== stale) showToast(err.message || "请求失败", "error");
  }

  // Ignore both results and errors superseded by a newer query or selection.
  async function latest(key, request, render, onError = reportError) {
    if (!state.session) return;
    const marker = Symbol(key);
    pendingLoads.set(key, marker);
    try {
      const data = await request();
      if (pendingLoads.get(key) === marker) await render(data);
    } catch (err) {
      if (pendingLoads.get(key) === marker) onError(err);
    } finally {
      if (pendingLoads.get(key) === marker) pendingLoads.delete(key);
    }
  }

  // ---- Utilities ----
  function fmtTime(iso) {
    if (!iso) return "—";
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return String(iso);
    return d.toLocaleString("zh-CN", {
      year: "numeric",
      month: "2-digit",
      day: "2-digit",
      hour: "2-digit",
      minute: "2-digit",
    });
  }

  function fmtBytes(n) {
    const v = Number(n) || 0;
    if (v >= 1073741824) return (v / 1073741824).toFixed(2) + " GB";
    if (v >= 1048576) return (v / 1048576).toFixed(1) + " MB";
    if (v >= 1024) return Math.round(v / 1024) + " KB";
    return v + " B";
  }

  function clearEl(el) {
    while (el.firstChild) el.removeChild(el.firstChild);
  }

  async function copyText(text, successMsg) {
    const session = state.session;
    try {
      await navigator.clipboard.writeText(text);
      if (state.session !== session) return;
      showToast(successMsg || "已复制到剪贴板", "success");
    } catch {
      if (state.session !== session) return;
      showToast("复制失败，请手动选中复制", "error");
    }
  }

  function inviteStatus(inv) {
    if (inv.revoked) return { key: "revoked", label: "已撤销", cls: "danger" };
    if (inv.expiresAt && new Date(inv.expiresAt).getTime() <= Date.now()) {
      return { key: "expired", label: "已过期", cls: "warn" };
    }
    if (inv.usedCount >= inv.maxUses) return { key: "used", label: "已用尽", cls: "" };
    return { key: "active", label: "可用", cls: "ok" };
  }

  // ---- Auth & Navigation ----
  function renderAuthState() {
    const signedIn = Boolean(state.session && state.session.role === "admin");
    $("login-view").classList.toggle("hidden", signedIn);
    $("shell-view").classList.toggle("hidden", !signedIn);
    if (signedIn) {
      const name = state.session.username || "Admin";
      $("admin-name").textContent = name;
      $("admin-email").textContent = state.session.email || "";
      $("admin-avatar").textContent = name.charAt(0).toUpperCase();
      switchTab(state.tab);
      checkHealth();
    }
  }

  function switchTab(tab) {
    state.tab = tab;
    $("page-title").textContent = TAB_TITLES[tab] || "管理后台";
    document.querySelectorAll("#sidebar-nav .nav-item").forEach((btn) => {
      btn.classList.toggle("active", btn.dataset.tab === tab);
    });
    document.querySelectorAll(".tab-panel").forEach((panel) => {
      panel.classList.toggle("hidden", panel.id !== "tab-" + tab);
    });
    loadCurrentTab();
  }

  function checkHealth() {
    return latest("health", () => fetch("/readyz", { signal: AbortSignal.timeout(5000) }).catch(() => null), (resp) => {
      const ok = resp && resp.ok;
      $("health-indicator").className = "health-badge " + (ok ? "ok" : "err");
      $("health-text").textContent = ok ? "服务正常" : resp ? "数据库异常" : "连接中断";
    });
  }

  function loadCurrentTab() {
    if (!state.session) return;
    switch (state.tab) {
      case "overview": return loadOverview();
      case "invites": return loadInvites();
      case "users": return loadUsers();
      case "releases": return loadReleases();
      case "announcements": return loadAnnouncements();
      case "audit": return loadAuditLogs();
    }
  }

  // ---- Overview ----
  function loadOverview() {
    return latest("overview", () => Promise.all([
      apiFetch("/admin/stats"),
      apiFetch("/admin/audit-logs?limit=8"),
      apiFetch("/admin/releases?limit=6"),
    ]), renderOverview);
  }

  function renderOverview([stats, logsResp, relResp]) {
    $("stat-total-users").textContent = String(stats.totalUsers ?? 0);
    $("stat-active-users").textContent = "正常 " + (stats.activeUsers ?? 0);
    $("stat-devices").textContent = String(stats.activeDevices ?? 0);
    $("stat-invites").textContent = String(stats.activeInviteCodes ?? 0);
    $("stat-synced").textContent = String(stats.syncedAccounts ?? 0);

    const auditWrap = $("overview-audit-list");
    clearEl(auditWrap);
    const logs = (logsResp && logsResp.logs) || [];
    if (logs.length === 0) {
      const empty = document.createElement("div");
      empty.className = "empty-state";
      empty.textContent = "暂无审计事件";
      auditWrap.append(empty);
    } else {
      logs.forEach((log) => {
        const row = document.createElement("div");
        row.className = "list-row";
        const main = document.createElement("div");
        main.className = "list-row-main";
        const title = document.createElement("div");
        title.className = "list-row-title";
        title.textContent = ACTION_LABELS[log.action] || log.action;
        const sub = document.createElement("div");
        sub.className = "list-row-sub tnum";
        sub.textContent = [log.targetId, log.ipAddress, fmtTime(log.createdAt)].filter(Boolean).join(" · ");
        main.append(title, sub);
        row.append(main);
        auditWrap.append(row);
      });
    }

    const relWrap = $("overview-releases-list");
    clearEl(relWrap);
    const rels = (relResp && relResp.releases) || [];
    if (rels.length === 0) {
      const empty = document.createElement("div");
      empty.className = "empty-state";
      empty.textContent = "尚未发布客户端版本";
      relWrap.append(empty);
    } else {
      rels.forEach((rel) => {
        const row = document.createElement("div");
        row.className = "list-row";
        const main = document.createElement("div");
        main.className = "list-row-main";
        const title = document.createElement("div");
        title.className = "list-row-title";
        title.textContent = rel.platform.toUpperCase() + " v" + rel.versionName + " (" + rel.versionCode + ")";
        const sub = document.createElement("div");
        sub.className = "list-row-sub";
        sub.textContent = (rel.assets ? rel.assets.length : 0) + " 个安装包 · " + fmtTime(rel.createdAt);
        main.append(title, sub);
        const tag = document.createElement("span");
        tag.className = "tag " + (rel.published ? "ok" : "warn");
        tag.textContent = rel.published ? "已发布" : "草稿";
        row.append(main, tag);
        relWrap.append(row);
      });
    }
  }

  // ---- Invites & Registration Policy ----
  function loadInvites() {
    return Promise.all([
      latest("invites", () => apiFetch("/admin/invites?limit=200"), (resp) => {
        state.invites = resp.invites || [];
        renderInvites();
      }),
      loadRegistrationPolicy(),
    ]);
  }

  function readPolicy(resp) {
    if (typeof resp.requireInvite !== "boolean") throw new Error("服务器返回的注册策略无效");
    return resp.requireInvite;
  }

  function loadRegistrationPolicy() {
    // Do not race a PATCH with a refresh or a tab switch. While reading,
    // only the newest GET may enable the toggle, and only for a known value.
    if (state.savingPolicy) return;
    state.requireInvite = null;
    renderRegistrationPolicy();
    return latest("settings", () => apiFetch("/admin/settings"), (resp) => {
      state.requireInvite = readPolicy(resp);
      state.oauthProviders = Array.isArray(resp.oauthProviders) ? resp.oauthProviders : [];
      renderRegistrationPolicy();
    }, (err) => {
      renderRegistrationPolicy(true);
      reportError(err);
    });
  }

  function renderRegistrationPolicy(failed = false) {
    const toggle = $("reg-require-invite");
    const tag = $("reg-policy-tag");
    const desc = $("reg-policy-desc");
    const oauthEl = $("reg-oauth-status");
    toggle.disabled = state.requireInvite === null || state.savingPolicy;
    if (oauthEl) {
      const list = state.oauthProviders || [];
      oauthEl.textContent = list.length > 0
        ? list.map((p) => (p === "github" ? "GitHub" : p === "google" ? "Google" : p)).join(" / ")
        : "未配置";
    }
    if (state.requireInvite === null) {
      toggle.checked = false;
      tag.className = "tag";
      tag.textContent = failed ? "读取失败" : "读取中";
      desc.textContent = failed ? "请刷新后重试" : "正在读取注册策略…";
      return;
    }
    const req = Boolean(state.requireInvite);
    toggle.checked = req;
    tag.className = "tag " + (req ? "accent" : "ok");
    tag.textContent = req ? "仅邀请注册" : "开放注册";
    desc.textContent = req
      ? "新用户注册必须填写有效邀请码"
      : "已开放注册，客户端邀请码自动变为选填";
  }

  function renderInvites() {
    const tbody = $("invites-tbody");
    clearEl(tbody);
    const filtered = state.invites.filter((inv) => {
      if (state.inviteFilter === "all") return true;
      return inviteStatus(inv).key === state.inviteFilter;
    });
    if (filtered.length === 0) {
      const tr = document.createElement("tr");
      const td = document.createElement("td");
      td.colSpan = 6;
      td.className = "empty-state";
      td.textContent = "暂无符合条件的邀请码";
      tr.append(td);
      tbody.append(tr);
      return;
    }
    filtered.forEach((inv) => {
      const st = inviteStatus(inv);
      const tr = document.createElement("tr");

      const tdCode = document.createElement("td");
      tdCode.className = "mono";
      tdCode.textContent = inv.code;

      const tdUses = document.createElement("td");
      tdUses.className = "tnum";
      tdUses.textContent = inv.usedCount + " / " + inv.maxUses;

      const tdExp = document.createElement("td");
      tdExp.className = "small muted tnum";
      tdExp.textContent = inv.expiresAt ? fmtTime(inv.expiresAt) : "永不过期";

      const tdNote = document.createElement("td");
      tdNote.className = "small muted";
      tdNote.textContent = inv.note || "—";

      const tdStatus = document.createElement("td");
      const tag = document.createElement("span");
      tag.className = "tag " + st.cls;
      tag.textContent = st.label;
      tdStatus.append(tag);

      const tdAct = document.createElement("td");
      tdAct.className = "align-right";
      const copyBtn = document.createElement("button");
      copyBtn.type = "button";
      copyBtn.className = "link-btn";
      copyBtn.textContent = "复制";
      copyBtn.addEventListener("click", () => copyText(inv.code, "已复制邀请码 " + inv.code));
      tdAct.append(copyBtn);

      if (!inv.revoked) {
        const revBtn = document.createElement("button");
        revBtn.type = "button";
        revBtn.className = "link-btn danger";
        revBtn.textContent = "撤销";
        revBtn.addEventListener("click", async () => {
          try {
            await apiFetch("/admin/invites/" + encodeURIComponent(inv.code), { method: "DELETE" });
            showToast("已撤销邀请码 " + inv.code, "success");
            await loadInvites();
          } catch (err) {
            reportError(err);
          }
        });
        tdAct.append(revBtn);
      }

      tr.append(tdCode, tdUses, tdExp, tdNote, tdStatus, tdAct);
      tbody.append(tr);
    });
  }

  // ---- Users & Devices ----
  function loadUsers() {
    const q = ($("user-search-input").value || "").trim();
    const qs = q ? "?q=" + encodeURIComponent(q) + "&limit=200" : "?limit=200";
    return latest("users", () => apiFetch("/admin/users" + qs), (resp) => {
      state.users = resp.users || [];
      $("users-count").textContent = "显示 " + state.users.length + " 位用户（最多 200 位）";
      const selected = state.users.find((u) => u.accountId === state.selectedUserId);
      if (selected) return selectUser(selected);
      clearUserDetail();
      renderUsers();
    });
  }

  function renderUsers() {
    const tbody = $("users-tbody");
    clearEl(tbody);
    if (state.users.length === 0) {
      const tr = document.createElement("tr");
      const td = document.createElement("td");
      td.colSpan = 5;
      td.className = "empty-state";
      td.textContent = "暂无匹配用户";
      tr.append(td);
      tbody.append(tr);
      return;
    }
    state.users.forEach((u) => {
      const tr = document.createElement("tr");
      tr.className = "clickable" + (u.accountId === state.selectedUserId ? " selected" : "");
      tr.addEventListener("click", () => selectUser(u));

      const tdUser = document.createElement("td");
      const nameDiv = document.createElement("div");
      nameDiv.className = "list-row-title";
      nameDiv.textContent = u.username;
      const emailDiv = document.createElement("div");
      emailDiv.className = "small muted";
      emailDiv.textContent = u.email;
      tdUser.append(nameDiv, emailDiv);

      const tdRole = document.createElement("td");
      const roleTag = document.createElement("span");
      roleTag.className = "tag " + (u.role === "admin" ? "accent" : "");
      roleTag.textContent = u.role === "admin" ? "管理员" : "用户";
      tdRole.append(roleTag);

      const tdStatus = document.createElement("td");
      const stTag = document.createElement("span");
      stTag.className = "tag " + (u.disabled ? "danger" : "ok");
      stTag.textContent = u.disabled ? "已停用" : "正常";
      tdStatus.append(stTag);

      const tdInv = document.createElement("td");
      tdInv.className = "mono small muted";
      tdInv.textContent = u.invitedByCode || "—";

      const tdTime = document.createElement("td");
      tdTime.className = "small muted tnum";
      tdTime.textContent = fmtTime(u.createdAt);

      tr.append(tdUser, tdRole, tdStatus, tdInv, tdTime);
      tbody.append(tr);
    });
  }

  function clearUserDetail() {
    state.selectedUserId = null;
    pendingLoads.delete("devices");
    $("ud-new-password").value = "";
    clearEl($("ud-devices-list"));
    $("user-detail-empty").classList.remove("hidden");
    $("user-detail-content").classList.add("hidden");
  }

  function selectUser(user) {
    if (state.selectedUserId !== user.accountId) $("ud-new-password").value = "";
    clearEl($("ud-devices-list"));
    $("ud-device-count").textContent = "—";
    state.selectedUserId = user.accountId;
    renderUsers();
    $("user-detail-empty").classList.add("hidden");
    $("user-detail-content").classList.remove("hidden");
    $("ud-username").textContent = user.username;
    $("ud-email").textContent = user.email;
    $("ud-id").textContent = user.accountId;
    $("ud-created").textContent = fmtTime(user.createdAt);

    const roleTag = $("ud-role-tag");
    roleTag.className = "tag " + (user.role === "admin" ? "accent" : "");
    roleTag.textContent = user.role === "admin" ? "管理员" : "用户";

    $("ud-status").textContent = user.disabled ? "已停用" : "正常";
    const btnDisable = $("btn-ud-toggle-disable");
    btnDisable.textContent = user.disabled ? "启用账号" : "停用账号";
    btnDisable.className = "btn " + (user.disabled ? "btn-soft" : "btn-danger");

    const btnRole = $("btn-ud-toggle-role");
    btnRole.textContent = user.role === "admin" ? "降为普通用户" : "设为管理员";

    const isSelf = state.session && state.session.accountId === user.accountId;
    btnDisable.disabled = isSelf;
    btnRole.disabled = isSelf;

    return latest("devices",
      () => apiFetch("/admin/users/" + encodeURIComponent(user.accountId) + "/devices"),
      (resp) => renderUserDevices(user.accountId, resp.devices || []),
    );
  }

  function renderUserDevices(userId, devices) {
    $("ud-device-count").textContent = String(devices.length);
    const wrap = $("ud-devices-list");
    clearEl(wrap);
    if (devices.length === 0) {
      const empty = document.createElement("div");
      empty.className = "empty-state";
      empty.textContent = "暂无在线设备";
      wrap.append(empty);
      return;
    }
    devices.forEach((dev) => {
      const row = document.createElement("div");
      row.className = "list-row";
      const main = document.createElement("div");
      main.className = "list-row-main";
      const title = document.createElement("div");
      title.className = "list-row-title";
      title.textContent = (dev.name || dev.platform) + (dev.appVersion ? " · v" + dev.appVersion : "");
      const sub = document.createElement("div");
      sub.className = "list-row-sub tnum";
      sub.textContent = [dev.platform, dev.lastIp, dev.lastSeenAtMs ? fmtTime(dev.lastSeenAtMs) : ""].filter(Boolean).join(" · ");
      main.append(title, sub);

      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "link-btn danger";
      btn.textContent = "下线";
      btn.addEventListener("click", async () => {
        try {
          await apiFetch("/admin/users/" + encodeURIComponent(userId) + "/devices/" + encodeURIComponent(dev.deviceId), {
            method: "DELETE",
          });
          showToast("已强制下线设备", "success");
          const current = state.users.find((u) => u.accountId === userId);
          if (current && state.selectedUserId === userId) await selectUser(current);
        } catch (err) {
          reportError(err);
        }
      });

      row.append(main, btn);
      wrap.append(row);
    });
  }

  // ---- Releases & Policy Data ----
  function loadReleases() {
    const qs = state.releasePlatform ? "?platform=" + encodeURIComponent(state.releasePlatform) + "&limit=50" : "?limit=50";
    // The public policy feed may be unavailable independently of the release list.
    return Promise.all([
      latest("releases", () => apiFetch("/admin/releases" + qs), (resp) => {
        state.releases = resp.releases || [];
        renderReleases();
      }),
      latest("policy", () => requestJSON("/v1/policy-data/latest").catch((err) => {
        if (err.status === 404) return null;
        throw err;
      }), (bundle) => {
        state.policyBundle = bundle;
        renderPolicyBundle();
      }),
    ]);
  }

  function renderReleases() {
    const wrap = $("releases-list");
    clearEl(wrap);
    if (state.releases.length === 0) {
      const empty = document.createElement("div");
      empty.className = "empty-state";
      empty.textContent = "暂无发布记录";
      wrap.append(empty);
      return;
    }
    state.releases.forEach((rel) => {
      const row = document.createElement("div");
      row.className = "list-row";
      const main = document.createElement("div");
      main.className = "list-row-main";
      const title = document.createElement("div");
      title.className = "list-row-title";
      title.textContent = rel.platform.toUpperCase() + " · v" + rel.versionName + " (Code " + rel.versionCode + ")";
      const sub = document.createElement("div");
      sub.className = "list-row-sub";
      const assetText = (rel.assets || [])
        .map((a) => a.name + (a.abi ? " [" + a.abi + "]" : "") + (a.sizeBytes ? " " + fmtBytes(a.sizeBytes) : ""))
        .join(" / ");
      sub.textContent = [assetText, rel.releaseNotes, fmtTime(rel.createdAt)].filter(Boolean).join(" · ");
      main.append(title, sub);

      const tag = document.createElement("span");
      tag.className = "tag " + (rel.published ? "ok" : "warn");
      tag.textContent = rel.published ? "已发布" : "草稿";

      row.append(main, tag);
      wrap.append(row);
    });
  }

  function renderPolicyBundle() {
    const badge = $("policy-latest-ver");
    const body = $("policy-latest-body");
    clearEl(body);
    const b = state.policyBundle;
    if (!b) {
      badge.className = "tag";
      badge.textContent = "未发布";
      const empty = document.createElement("div");
      empty.className = "empty-state";
      empty.textContent = "暂无已发布的策略数据包";
      body.append(empty);
      return;
    }
    badge.className = "tag ok";
    badge.textContent = "v" + b.version;
    const rows = [
      ["下载地址", b.downloadUrl],
      ["SHA-256", b.sha256],
      ["发布说明", b.notes || "—"],
      ["发布时间", fmtTime(b.createdAt)],
    ];
    rows.forEach(([k, v]) => {
      const r = document.createElement("div");
      r.className = "kv-row";
      const kl = document.createElement("span");
      kl.className = "muted";
      kl.textContent = k;
      const vl = document.createElement("span");
      vl.className = k === "SHA-256" ? "mono small" : "small";
      vl.textContent = v;
      r.append(kl, vl);
      body.append(r);
    });
  }

  // ---- Announcements ----
  function loadAnnouncements() {
    return latest("announcements", () => apiFetch("/admin/announcements"), (resp) => {
      state.announcements = resp.announcements || [];
      $("ann-count").textContent = state.announcements.length + " 条";
      renderAnnouncements();
    });
  }

  function renderAnnouncements() {
    const wrap = $("announcements-list");
    clearEl(wrap);
    if (state.announcements.length === 0) {
      const empty = document.createElement("div");
      empty.className = "empty-state";
      empty.textContent = "暂无服务公告";
      wrap.append(empty);
      return;
    }
    const levelLabel = { info: "通知", warn: "提醒", critical: "紧急" };
    const levelCls = { info: "accent", warn: "warn", critical: "danger" };
    state.announcements.forEach((ann) => {
      const row = document.createElement("div");
      row.className = "list-row";
      const main = document.createElement("div");
      main.className = "list-row-main";
      const title = document.createElement("div");
      title.className = "list-row-title";
      title.textContent = ann.title;
      const sub = document.createElement("div");
      sub.className = "list-row-sub";
      sub.textContent = ann.body + " · " + fmtTime(ann.updatedAt);
      main.append(title, sub);

      const tag = document.createElement("span");
      tag.className = "tag " + (ann.active ? (levelCls[ann.level] || "accent") : "");
      tag.textContent = ann.active ? (levelLabel[ann.level] || "通知") : "已停用";

      const delBtn = document.createElement("button");
      delBtn.type = "button";
      delBtn.className = "link-btn danger";
      delBtn.textContent = "删除";
      delBtn.addEventListener("click", async () => {
        try {
          await apiFetch("/admin/announcements/" + encodeURIComponent(ann.id), { method: "DELETE" });
          showToast("已删除公告", "success");
          await loadAnnouncements();
        } catch (err) {
          reportError(err);
        }
      });

      row.append(main, tag, delBtn);
      wrap.append(row);
    });
  }

  // ---- Audit Logs ----
  function loadAuditLogs() {
    const act = ($("audit-action-input").value || "").trim();
    const qs = act ? "?action=" + encodeURIComponent(act) + "&limit=100" : "?limit=100";
    return latest("audit", () => apiFetch("/admin/audit-logs" + qs), (resp) => {
      state.auditLogs = resp.logs || [];
      $("audit-count").textContent = "显示最近 " + state.auditLogs.length + " 条";
      renderAuditLogs();
    });
  }

  function renderAuditLogs() {
    const tbody = $("audit-tbody");
    clearEl(tbody);
    if (state.auditLogs.length === 0) {
      const tr = document.createElement("tr");
      const td = document.createElement("td");
      td.colSpan = 6;
      td.className = "empty-state";
      td.textContent = "暂无审计记录";
      tr.append(td);
      tbody.append(tr);
      return;
    }
    state.auditLogs.forEach((log) => {
      const tr = document.createElement("tr");
      const tdTime = document.createElement("td");
      tdTime.className = "small muted tnum";
      tdTime.textContent = fmtTime(log.createdAt);

      const tdAction = document.createElement("td");
      const tag = document.createElement("span");
      tag.className = "tag accent";
      tag.textContent = ACTION_LABELS[log.action] || log.action;
      tdAction.append(tag);

      const tdActor = document.createElement("td");
      tdActor.className = "mono small";
      tdActor.textContent = log.actorUserId || "system";

      const tdTarget = document.createElement("td");
      tdTarget.className = "small";
      tdTarget.textContent = [log.targetType, log.targetId].filter(Boolean).join(": ") || "—";

      const tdIp = document.createElement("td");
      tdIp.className = "mono small muted";
      tdIp.textContent = log.ipAddress || "—";

      const tdDetail = document.createElement("td");
      tdDetail.className = "mono small muted";
      const detailStr = log.detail && Object.keys(log.detail).length > 0 ? JSON.stringify(log.detail) : "—";
      tdDetail.textContent = detailStr.length > 80 ? detailStr.slice(0, 80) + "…" : detailStr;

      tr.append(tdTime, tdAction, tdActor, tdTarget, tdIp, tdDetail);
      tbody.append(tr);
    });
  }

  // ---- Wire Events ----
  function bindLogin() {
    $("login-form").addEventListener("submit", async (e) => {
      e.preventDefault();
      const idVal = $("login-identifier").value.trim();
      const pwVal = $("login-password").value;
      const btn = $("login-submit");
      if (btn.disabled || state.session) return;
      btn.disabled = true;
      btn.textContent = "登录中…";
      try {
        const body = {
          password: pwVal,
          adminOnly: true,
          deviceId: getDeviceId(),
          deviceName: "Wisp Admin Web",
          platform: "web",
          appVersion: "2.3.0",
        };
        if (idVal.includes("@")) body.email = idVal;
        else body.username = idVal;
        const data = await requestJSON("/v1/auth/login", { method: "POST", body: JSON.stringify(body) });
        const credentials = adminCredentials(data);
        if (!credentials) throw new Error("管理员登录响应无效");
        saveSession(credentials);
        $("login-password").value = "";
        showToast("已登录管理后台", "success");
        renderAuthState();
      } catch (err) {
        showToast(err.message || "登录失败", "error");
      } finally {
        btn.disabled = false;
        btn.textContent = "登录控制台";
      }
    });
  }

  function bindPublishForm(id, publish) {
    const form = $(id);
    form.addEventListener("submit", async (e) => {
      e.preventDefault();
      const controls = Array.from(form.elements);
      if (controls.some((control) => control.disabled)) return;
      controls.forEach((control) => { control.disabled = true; });
      try {
        await publish();
        form.reset();
        loadReleases();
      } catch (err) {
        reportError(err);
      } finally {
        controls.forEach((control) => { control.disabled = false; });
      }
    });
  }

  function bindShellEvents() {
    $("btn-logout").addEventListener("click", async () => {
      const session = state.session;
      endSession();
      // Logout revokes the whole device. Do not race a new login on that device.
      const btn = $("login-submit");
      btn.disabled = true;
      try {
        await apiFetch("/v1/auth/logout", { method: "POST", body: "{}" }, session);
        showToast("已退出登录", "info");
      } catch {
        showToast("已退出本地登录，无法确认远程会话已注销", "error");
      } finally {
        btn.disabled = false;
      }
    });

    $("btn-theme").addEventListener("click", toggleTheme);
    $("btn-refresh").addEventListener("click", () => {
      checkHealth();
      loadCurrentTab();
    });

    document.querySelectorAll("#sidebar-nav .nav-item").forEach((btn) => {
      btn.addEventListener("click", () => switchTab(btn.dataset.tab));
    });
    document.querySelectorAll("[data-jump]").forEach((btn) => {
      btn.addEventListener("click", () => switchTab(btn.dataset.jump));
    });

    // Registration policy toggle
    $("reg-require-invite").addEventListener("change", async (e) => {
      const toggle = e.currentTarget;
      const next = Boolean(toggle.checked);
      const owner = state;
      if (toggle.disabled || owner.requireInvite === null || owner.savingPolicy) return;
      owner.savingPolicy = true;
      toggle.disabled = true;
      try {
        const resp = await apiFetch("/admin/settings", {
          method: "PATCH",
          body: JSON.stringify({ requireInvite: next }),
        });
        if (state !== owner) return;
        owner.requireInvite = readPolicy(resp);
        showToast(owner.requireInvite ? "已开启强制邀请码注册" : "已开放注册（邀请码选填）", "success");
      } catch (err) {
        if (state === owner) reportError(err);
      } finally {
        owner.savingPolicy = false;
        if (state === owner) renderRegistrationPolicy();
      }
    });

    // Invites filter & form
    document.querySelectorAll("#invite-filter .seg-btn").forEach((btn) => {
      btn.addEventListener("click", () => {
        state.inviteFilter = btn.dataset.filter;
        document.querySelectorAll("#invite-filter .seg-btn").forEach((b) => b.classList.toggle("active", b === btn));
        renderInvites();
      });
    });

    $("btn-copy-active-invites").addEventListener("click", () => {
      const activeCodes = state.invites.filter((i) => inviteStatus(i).key === "active").map((i) => i.code);
      if (activeCodes.length === 0) {
        showToast("当前没有可用邀请码", "info");
        return;
      }
      copyText(activeCodes.join("\n"), "已复制 " + activeCodes.length + " 个可用邀请码");
    });

    $("invite-create-form").addEventListener("submit", async (e) => {
      e.preventDefault();
      const count = Number($("inv-count").value);
      const maxUses = Number($("inv-max-uses").value);
      const expRaw = $("inv-expires").value.trim();
      const note = $("inv-note").value.trim();
      const payload = { count, maxUses, note };
      if (expRaw) payload.expiresInHours = Number(expRaw);
      const btn = $("inv-submit");
      if (btn.disabled) return;
      btn.disabled = true;
      try {
        const resp = await apiFetch("/admin/invites", { method: "POST", body: JSON.stringify(payload) });
        const created = resp.invites;
        if (!Array.isArray(created) || created.length !== count) throw new Error("返回的邀请码数量不符，请刷新列表确认");
        const codes = created.map((i) => i.code).join("\n");
        $("inv-created-codes").textContent = codes;
        $("inv-created-box").classList.toggle("hidden", !codes);
        showToast("已生成 " + created.length + " 个邀请码", "success");
        await loadInvites();
      } catch (err) {
        reportError(err);
      } finally {
        btn.disabled = false;
      }
    });

    $("btn-copy-new-invites").addEventListener("click", () => {
      const codes = $("inv-created-codes").textContent.trim();
      if (codes) copyText(codes, "已复制新生成的邀请码");
    });

    // Users search & patch
    $("user-search-form").addEventListener("submit", (e) => {
      e.preventDefault();
      loadUsers();
    });

    $("btn-ud-toggle-disable").addEventListener("click", async () => {
      const user = state.users.find((u) => u.accountId === state.selectedUserId);
      if (!user) return;
      try {
        await apiFetch("/admin/users/" + encodeURIComponent(user.accountId), {
          method: "PATCH",
          body: JSON.stringify({ disabled: !user.disabled }),
        });
        showToast(user.disabled ? "已启用账号" : "已停用账号", "success");
        await loadUsers();
      } catch (err) {
        reportError(err);
      }
    });

    $("btn-ud-toggle-role").addEventListener("click", async () => {
      const user = state.users.find((u) => u.accountId === state.selectedUserId);
      if (!user) return;
      const nextRole = user.role === "admin" ? "user" : "admin";
      try {
        await apiFetch("/admin/users/" + encodeURIComponent(user.accountId), {
          method: "PATCH",
          body: JSON.stringify({ role: nextRole }),
        });
        showToast(nextRole === "admin" ? "已设为管理员" : "已降为普通用户", "success");
        await loadUsers();
      } catch (err) {
        reportError(err);
      }
    });

    $("ud-reset-pw-form").addEventListener("submit", async (e) => {
      e.preventDefault();
      const user = state.users.find((u) => u.accountId === state.selectedUserId);
      if (!user) return;
      const input = $("ud-new-password");
      const newPassword = input.value;
      const bytes = new TextEncoder().encode(newPassword).length;
      if (bytes < 8 || bytes > 128) {
        showToast("新密码长度需为 8 至 128 字节", "error");
        return;
      }
      const btn = e.currentTarget.querySelector("button");
      if (btn.disabled) return;
      btn.disabled = true;
      try {
        await apiFetch("/admin/users/" + encodeURIComponent(user.accountId), {
          method: "PATCH",
          body: JSON.stringify({ newPassword }),
        });
        if (user.accountId === state.session.accountId) {
          endSession();
          showToast("密码已重置，请重新登录", "success");
          return;
        }
        if (state.selectedUserId === user.accountId) {
          if (input.value === newPassword) input.value = "";
          const current = state.users.find((u) => u.accountId === user.accountId);
          if (current) await selectUser(current);
        }
        showToast("已重置密码，该用户所有设备已下线", "success");
      } catch (err) {
        reportError(err);
      } finally {
        btn.disabled = false;
      }
    });

    // Releases & Policy
    document.querySelectorAll("#release-platform-filter .seg-btn").forEach((btn) => {
      btn.addEventListener("click", () => {
        if (state.releasePlatform !== btn.dataset.platform) clearEl($("releases-list"));
        state.releasePlatform = btn.dataset.platform;
        document.querySelectorAll("#release-platform-filter .seg-btn").forEach((b) => b.classList.toggle("active", b === btn));
        loadReleases();
      });
    });

    bindPublishForm("release-form", async () => {
      const payload = {
        platform: $("rel-platform").value,
        versionName: $("rel-name").value.trim(),
        versionCode: Number($("rel-code").value),
        releaseNotes: $("rel-notes").value.trim(),
        published: $("rel-published").checked,
        assets: [
          {
            name: $("rel-asset-name").value.trim(),
            abi: $("rel-asset-abi").value.trim(),
            downloadUrl: $("rel-asset-url").value.trim(),
            sha256: $("rel-asset-sha").value.trim().toLowerCase(),
            sizeBytes: Number($("rel-asset-size").value),
          },
        ],
      };
      await apiFetch("/admin/releases", { method: "POST", body: JSON.stringify(payload) });
      showToast("已保存版本 " + payload.versionName, "success");
    });

    bindPublishForm("policy-form", async () => {
      const payload = {
        version: $("pol-ver").value.trim(),
        downloadUrl: $("pol-url").value.trim(),
        sha256: $("pol-sha").value.trim().toLowerCase(),
        notes: $("pol-notes").value.trim(),
        published: true,
      };
      await apiFetch("/admin/policy-data", { method: "POST", body: JSON.stringify(payload) });
      showToast("已发布策略数据包 v" + payload.version, "success");
    });

    // Announcements form
    $("announcement-form").addEventListener("submit", async (e) => {
      e.preventDefault();
      const title = $("ann-title").value.trim();
      const body = $("ann-body").value.trim();
      const level = $("ann-level").value || "info";
      const active = $("ann-active").checked;
      if (!title || !body) return;
      try {
        await apiFetch("/admin/announcements", {
          method: "POST",
          body: JSON.stringify({ title, body, level, active }),
        });
        $("announcement-form").reset();
        showToast("公告已发布", "success");
        await loadAnnouncements();
      } catch (err) {
        reportError(err);
      }
    });

    // Audit filter
    $("audit-filter-form").addEventListener("submit", (e) => {
      e.preventDefault();
      loadAuditLogs();
    });
  }

  initTheme();
  bindLogin();
  bindShellEvents();
  renderAuthState();
})();
