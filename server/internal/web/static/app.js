(() => {
  "use strict";

  const STORAGE_KEY = "wisp_admin_session_v1";
  const THEME_KEY = "wisp_admin_theme";
  const DEVICE_KEY = "wisp_admin_device_id";

  const TAB_TITLES = {
    overview: "系统概览",
    invites: "邀请码管理",
    users: "用户与设备",
    releases: "版本与策略",
    announcements: "服务公告",
    audit: "审计日志",
  };

  const ACTION_META = {
    "auth.login": { label: "账号登录", cls: "accent" },
    "auth.oauth_login": { label: "第三方登录", cls: "accent" },
    "auth.register": { label: "账号注册", cls: "ok" },
    "auth.login_failed": { label: "登录失败", cls: "warn" },
    "auth.logout": { label: "退出登录", cls: "" },
    "auth.refresh_reuse_detected": { label: "凭证异常复用", cls: "danger" },
    "auth.change_password": { label: "修改密码", cls: "warn" },
    "sync.rollback": { label: "回滚同步数据", cls: "warn" },
    "device.revoke": { label: "设备下线", cls: "warn" },
    "admin.invite.create": { label: "生成邀请码", cls: "accent" },
    "admin.invite.revoke": { label: "撤销邀请码", cls: "danger" },
    "admin.user.update": { label: "更新用户", cls: "accent" },
    "admin.device.revoke": { label: "强制下线设备", cls: "danger" },
    "admin.release.upsert": { label: "发布客户端版本", cls: "ok" },
    "admin.release.sync_github": { label: "同步 GitHub 版本", cls: "ok" },
    "admin.policy_data.create": { label: "发布策略数据包", cls: "ok" },
    "admin.announcement.upsert": { label: "保存服务公告", cls: "accent" },
    "admin.announcement.delete": { label: "删除服务公告", cls: "danger" },
    "admin.settings.update": { label: "更新注册策略", cls: "accent" },
  };

  const PLATFORM_LABELS = {
    windows: "Windows",
    android: "Android",
    macos: "macOS",
    ios: "iOS",
    linux: "Linux",
    web: "Web 管理台",
  };

  const PROVIDER_LABELS = {
    github: "GitHub",
    google: "Google",
  };

  const LEVEL_LABELS = {
    info: { label: "普通通知", short: "通知", cls: "accent" },
    warn: { label: "重要提醒", short: "提醒", cls: "warn" },
    critical: { label: "紧急公告", short: "紧急", cls: "danger" },
  };

  const $ = (id) => document.getElementById(id);
  const emptyShell = $("shell-view").cloneNode(true);
  const pendingLoads = new Map();
  const stale = new Error("请求已过期");

  function initialState(session) {
    return {
      session,
      tab: "overview",
      openDrawer: null,
      drawerGeneration: 0,
      announcementDraft: null,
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
      if (value !== null) writeStorage(store, key, null);
    }
  }

  function adminCredentials(data) {
    if (!data || data.role !== "admin" || ![data.accountId, data.username, data.token, data.refreshToken]
      .every((s) => typeof s === "string" && s.trim())) return null;
    const { accountId, username, role, token, refreshToken } = data;
    return {
      accountId,
      username,
      email: data.email || "",
      avatarUrl: safeAvatarUrl(data.avatarUrl),
      role,
      token,
      refreshToken,
    };
  }

  function safeAvatarUrl(raw) {
    if (typeof raw !== "string") return "";
    const trimmed = raw.trim();
    if (!trimmed || trimmed.length > 512) return "";
    try {
      const u = new URL(trimmed);
      if (u.protocol !== "https:" || u.username || u.password || u.port) return "";
      const host = u.hostname.toLowerCase();
      if (host === "avatars.githubusercontent.com" || host === "googleusercontent.com" || host.endsWith(".googleusercontent.com")) {
        return u.toString();
      }
      return "";
    } catch {
      return "";
    }
  }

  function renderAvatar(el, username, avatarUrl) {
    if (!el) return;
    clearEl(el);
    const fallback = ((username || "W").trim().charAt(0) || "W").toUpperCase();
    const safeUrl = safeAvatarUrl(avatarUrl);
    if (!safeUrl) {
      el.textContent = fallback;
      return;
    }
    el.textContent = "";
    const img = document.createElement("img");
    img.alt = username || "avatar";
    img.referrerPolicy = "no-referrer";
    img.addEventListener("error", () => {
      if (el.firstChild !== img) return;
      clearEl(el);
      el.textContent = fallback;
    });
    el.append(img);
    img.src = safeUrl;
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

  // ---- Slide-Over Drawers ----
  const DRAWER_IDS = ["drawer-user", "drawer-invite", "drawer-release", "drawer-policy", "drawer-announcement", "drawer-audit"];

  function openDrawer(id) {
    state.drawerGeneration++;
    state.openDrawer = id;
    // Pointer-events and aria-hidden alone don't remove controls from tab order.
    document.querySelectorAll("#shell-view > .sidebar, #shell-view > .workspace").forEach((el) => {
      el.inert = Boolean(id);
    });
    DRAWER_IDS.forEach((did) => {
      const el = $(did);
      const on = did === id;
      el.inert = !on;
      el.classList.toggle("open", on);
      el.setAttribute("aria-hidden", String(!on));
    });
    const backdrop = $("drawer-backdrop");
    backdrop.classList.toggle("hidden", !id);
    backdrop.classList.toggle("open", Boolean(id));
    if (id) $(id).querySelector("[data-close-drawer]").focus();
  }

  function closeDrawers() {
    openDrawer(null);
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
    const resp = await fetch(path, { ...options, headers, redirect: "error", signal: AbortSignal.timeout(30000) });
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
      Object.assign(session, next);
      if (session === state.session) {
        saveSession(session);
        renderAdminProfile();
      }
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

  // ---- Utilities & Human-Readable Formatters ----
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

  function formatPlatform(p) {
    if (!p) return "";
    const key = String(p).toLowerCase();
    return PLATFORM_LABELS[key] || String(p);
  }

  function formatProvider(p) {
    if (!p) return "";
    const key = String(p).toLowerCase();
    return PROVIDER_LABELS[key] || String(p);
  }

  function formatIpCompact(ip) {
    if (!ip) return "—";
    const s = String(ip).trim();
    if (s.includes(":") && s.length > 22) {
      const parts = s.split(":");
      return parts.slice(0, 2).join(":") + ":…:" + parts.slice(-1)[0];
    }
    return s;
  }

  function parseDetail(raw) {
    if (!raw || typeof raw !== "object" || Array.isArray(raw)) return {};
    return raw;
  }

  function formatAuditActor(log) {
    if (log.actorUsername) return log.actorUsername;
    if (log.actorRole === "admin") return "管理员";
    if (log.actorUserId) return "用户 " + String(log.actorUserId).slice(-6);
    return "系统";
  }

  function formatAuditTarget(log) {
    const detail = parseDetail(log.detail);
    // A later rename must not change the title recorded at event time.
    if (log.targetType === "announcement" && detail.title) return "公告「" + detail.title + "」";
    if (log.targetLabel) {
      if (log.targetType === "user") return "用户 " + log.targetLabel;
      if (log.targetType === "announcement") return "公告「" + log.targetLabel + "」";
      return log.targetLabel;
    }
    switch (log.targetType) {
      case "device": {
        const plat = formatPlatform(detail.platform);
        if (plat) return plat === "Web 管理台" ? "Web 管理台" : plat + " 客户端";
        const tid = String(log.targetId || "");
        if (tid.startsWith("win_")) return "Windows 客户端";
        if (tid.startsWith("and_")) return "Android 客户端";
        if (tid.startsWith("web_")) return "Web 管理台";
        return "授权设备";
      }
      case "settings":
        return log.targetId === "registration" ? "注册策略" : "系统设置";
      case "invite":
        return log.targetId ? "邀请码 " + log.targetId : "邀请码";
      case "announcement":
        return "服务公告";
      case "user":
        return log.targetId ? "账号 " + String(log.targetId).slice(-6) : "用户账号";
      case "release": {
        const [plat, ver] = String(log.targetId || "").split(":");
        return ver ? formatPlatform(plat) + " v" + ver : "客户端版本";
      }
      case "sync_state":
        return "云端同步配置";
      case "policy_bundle":
        return log.targetId ? "策略包 v" + log.targetId : "策略数据包";
      default:
        return "—";
    }
  }

  function formatAuditSummary(log) {
    const d = parseDetail(log.detail);
    switch (log.action) {
      case "auth.oauth_login": {
        const prov = formatProvider(d.provider);
        const plat = formatPlatform(d.platform);
        if (prov && plat) return "通过 " + prov + " 登录，" + plat;
        if (prov) return "通过 " + prov + " 登录";
        return "完成第三方登录";
      }
      case "auth.login": {
        const plat = formatPlatform(d.platform);
        return plat ? "登录至 " + plat : "账号密码登录";
      }
      case "auth.register": {
        const plat = formatPlatform(d.platform);
        const inv = d.inviteUsed ? "，使用邀请码" : "";
        return (plat ? "在 " + plat + " 注册" : "完成新账号注册") + inv;
      }
      case "auth.login_failed": {
        if (d.reason === "bad_password") return "密码不正确";
        if (d.reason === "disabled") return "账号已被停用";
        return "账号不存在或凭证无效";
      }
      case "sync.rollback":
        return "回滚至修订版 " + d.targetRevision + "，新修订版 " + d.newRevision;
      case "auth.logout":
        return "主动退出当前设备会话";
      case "auth.change_password":
        return "更新了账号密码并下线其他设备";
      case "auth.refresh_reuse_detected":
        return "检测到过期凭证复用，已吊销会话族";
      case "admin.settings.update":
        return d.requireInvite ? "开启强制邀请码注册" : "关闭强制邀请码，开放注册";
      case "admin.invite.create": {
        const count = Number(d.count) || 1;
        const maxUses = Number(d.maxUses) || 1;
        const note = d.note ? "，备注：" + d.note : "";
        return "生成 " + count + " 个邀请码，单码可用 " + maxUses + " 次" + note;
      }
      case "admin.invite.revoke":
        return "已撤销该邀请码";
      case "admin.announcement.upsert": {
        const lv = (LEVEL_LABELS[d.level] && LEVEL_LABELS[d.level].label) || "普通通知";
        const st = d.active === false ? "已停用" : "立即生效";
        const title = d.title ? "「" + d.title + "」" : "";
        return title ? title + " " + lv + "，" + st : lv + "，" + st;
      }
      case "admin.announcement.delete":
        return "删除了该条服务公告";
      case "admin.user.update": {
        const parts = [];
        if (d.passwordReset) parts.push("重置密码");
        if (d.disabledChanged) parts.push(d.disabled === true ? "停用账号" : d.disabled === false ? "启用账号" : "更新账号状态");
        if (d.roleChanged) parts.push(d.role === "admin" ? "设为管理员" : d.role === "user" ? "降为普通用户" : "调整角色权限");
        return parts.length > 0 ? parts.join("、") : "更新了账号信息";
      }
      case "admin.device.revoke":
        return "管理员强制下线了该设备";
      case "device.revoke":
        return "用户移除了授权设备";
      case "admin.release.upsert":
        return (d.published === false ? "保存草稿" : "正式发布") + (d.versionCode ? "（构建号 " + d.versionCode + "）" : "");
      case "admin.release.sync_github": {
        const tag = d.tag || "";
        const count = Number(d.platforms) || 0;
        return "从 GitHub 同步 " + (tag || "最新版本") + (count > 0 ? "（" + count + " 个平台）" : "");
      }
      case "admin.policy_data.create":
        return "发布了新的路由策略数据包";
      default:
        return "已完成操作";
    }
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
  function renderAdminProfile() {
    const name = state.session.username || "Admin";
    $("admin-name").textContent = name;
    $("admin-email").textContent = state.session.email || "";
    renderAvatar($("admin-avatar"), name, state.session.avatarUrl);
  }

  function renderAuthState() {
    const signedIn = Boolean(state.session && state.session.role === "admin");
    $("login-view").classList.toggle("hidden", signedIn);
    $("shell-view").classList.toggle("hidden", !signedIn);
    if (signedIn) {
      renderAdminProfile();
      switchTab(state.tab);
      checkHealth();
    }
  }

  function switchTab(tab) {
    closeDrawers();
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
      apiFetch("/admin/settings").catch(() => null),
    ]), renderOverview);
  }

  function renderOverview([stats, logsResp, relResp, settingsResp]) {
    $("stat-total-users").textContent = String(stats.totalUsers ?? 0);
    $("stat-active-users").textContent = "正常 " + (stats.activeUsers ?? 0);
    $("stat-devices").textContent = String(stats.activeDevices ?? 0);
    $("stat-invites").textContent = String(stats.activeInviteCodes ?? 0);
    $("stat-synced").textContent = String(stats.syncedAccounts ?? 0);

    const regTag = $("ov-reg-mode");
    const oauthEl = $("ov-oauth");
    if (settingsResp && typeof settingsResp.requireInvite === "boolean") {
      regTag.className = "tag " + (settingsResp.requireInvite ? "accent" : "ok");
      regTag.textContent = settingsResp.requireInvite ? "仅邀请注册" : "开放注册";
      const list = Array.isArray(settingsResp.oauthProviders) ? settingsResp.oauthProviders : [];
      oauthEl.textContent = list.length > 0 ? list.map(formatProvider).join(" / ") : "未配置";
    } else {
      regTag.className = "tag";
      regTag.textContent = "—";
      oauthEl.textContent = "—";
    }

    const auditWrap = $("overview-audit-list");
    clearEl(auditWrap);
    const logs = (logsResp && logsResp.logs) || [];
    if (logs.length === 0) {
      const empty = document.createElement("div");
      empty.className = "empty-state";
      empty.textContent = "暂无近期动态";
      auditWrap.append(empty);
    } else {
      logs.forEach((log) => {
        const meta = ACTION_META[log.action] || { label: log.action, cls: "" };
        const row = document.createElement("div");
        row.className = "feed-row clickable";
        row.addEventListener("click", () => openAuditDetail(log));

        const main = document.createElement("div");
        main.className = "feed-main";

        const titleLine = document.createElement("div");
        titleLine.className = "feed-title-line";
        const actor = document.createElement("span");
        actor.className = "feed-title";
        actor.textContent = formatAuditActor(log);
        const tag = document.createElement("span");
        tag.className = "tag " + meta.cls;
        tag.textContent = meta.label;
        titleLine.append(actor, tag);

        const sub = document.createElement("div");
        sub.className = "feed-sub";
        sub.textContent = formatAuditSummary(log);

        main.append(titleLine, sub);

        const time = document.createElement("span");
        time.className = "feed-meta tnum";
        time.textContent = fmtTime(log.createdAt);

        row.append(main, time);
        auditWrap.append(row);
      });
    }

    const relWrap = $("overview-releases-list");
    clearEl(relWrap);
    const rels = (relResp && relResp.releases) || [];
    if (rels.length === 0) {
      const empty = document.createElement("div");
      empty.className = "empty-state";
      empty.textContent = "暂未录入客户端版本";
      relWrap.append(empty);
    } else {
      rels.forEach((rel) => {
        const row = document.createElement("div");
        row.className = "feed-row";
        const main = document.createElement("div");
        main.className = "feed-main";
        const title = document.createElement("div");
        title.className = "feed-title";
        title.textContent = formatPlatform(rel.platform) + " v" + rel.versionName;
        const sub = document.createElement("div");
        sub.className = "feed-sub tnum";
        sub.textContent = (rel.assets ? rel.assets.length : 0) + " 个安装包，" + fmtTime(rel.createdAt);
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
      oauthEl.textContent = list.length > 0 ? list.map(formatProvider).join(" / ") : "未配置";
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
    const countEl = $("invites-count");
    if (countEl) countEl.textContent = "共 " + filtered.length + " 条";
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
      tdCode.className = "mono strong";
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
      const actWrap = document.createElement("div");
      actWrap.className = "cell-actions";

      const copyBtn = document.createElement("button");
      copyBtn.type = "button";
      copyBtn.className = "link-btn";
      copyBtn.textContent = "复制";
      copyBtn.addEventListener("click", () => copyText(inv.code, "已复制邀请码 " + inv.code));
      actWrap.append(copyBtn);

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
        actWrap.append(revBtn);
      }

      tdAct.append(actWrap);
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
      $("users-count").textContent = "共 " + state.users.length + " 位用户";
      const selected = state.users.find((u) => u.accountId === state.selectedUserId);
      if (selected) return selectUser(selected, false);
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
      tr.addEventListener("click", () => selectUser(u, true));

      const tdUser = document.createElement("td");
      const cell = document.createElement("div");
      cell.className = "user-cell";
      const av = document.createElement("div");
      av.className = "avatar sm";
      renderAvatar(av, u.username, u.avatarUrl);
      const meta = document.createElement("div");
      meta.className = "user-cell-meta";
      const nameDiv = document.createElement("div");
      nameDiv.className = "user-cell-name";
      nameDiv.textContent = u.username;
      const emailDiv = document.createElement("div");
      emailDiv.className = "user-cell-email";
      emailDiv.textContent = u.email;
      meta.append(nameDiv, emailDiv);
      cell.append(av, meta);
      tdUser.append(cell);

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
      tdTime.className = "small muted tnum align-right";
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
    if (state.openDrawer === "drawer-user") closeDrawers();
  }

  function selectUser(user, openPanel = true) {
    if (state.selectedUserId !== user.accountId) $("ud-new-password").value = "";
    clearEl($("ud-devices-list"));
    $("ud-device-count").textContent = "—";
    state.selectedUserId = user.accountId;
    renderUsers();
    $("user-detail-empty").classList.add("hidden");
    $("user-detail-content").classList.remove("hidden");
    renderAvatar($("ud-avatar"), user.username, user.avatarUrl);
    $("ud-username").textContent = user.username;
    $("ud-email").textContent = user.email;
    $("ud-id").textContent = user.accountId;
    $("ud-created").textContent = fmtTime(user.createdAt);

    const roleTag = $("ud-role-tag");
    roleTag.className = "tag " + (user.role === "admin" ? "accent" : "");
    roleTag.textContent = user.role === "admin" ? "管理员" : "用户";

    const stTag = $("ud-status");
    stTag.className = "tag " + (user.disabled ? "danger" : "ok");
    stTag.textContent = user.disabled ? "已停用" : "正常";

    const btnDisable = $("btn-ud-toggle-disable");
    btnDisable.textContent = user.disabled ? "启用账号" : "停用账号";
    btnDisable.className = "btn " + (user.disabled ? "btn-soft" : "btn-danger");

    const btnRole = $("btn-ud-toggle-role");
    btnRole.textContent = user.role === "admin" ? "降为普通用户" : "设为管理员";

    const isSelf = state.session && state.session.accountId === user.accountId;
    btnDisable.disabled = isSelf;
    btnRole.disabled = isSelf;

    if (openPanel) openDrawer("drawer-user");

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
      empty.textContent = "暂无已授权设备";
      wrap.append(empty);
      return;
    }
    devices.forEach((dev) => {
      const row = document.createElement("div");
      row.className = "feed-row";
      const main = document.createElement("div");
      main.className = "feed-main";

      const titleLine = document.createElement("div");
      titleLine.className = "feed-title-line";
      const title = document.createElement("span");
      title.className = "feed-title";
      title.textContent = dev.name || formatPlatform(dev.platform);
      const platTag = document.createElement("span");
      platTag.className = "tag";
      platTag.textContent = formatPlatform(dev.platform) + (dev.appVersion ? " v" + dev.appVersion : "");
      titleLine.append(title, platTag);

      const sub = document.createElement("div");
      sub.className = "feed-sub tnum";
      sub.textContent = [dev.lastIp ? formatIpCompact(dev.lastIp) : "", dev.lastSeenAtMs ? fmtTime(dev.lastSeenAtMs) : ""].filter(Boolean).join("  ");
      if (dev.lastIp) sub.title = dev.lastIp;
      main.append(titleLine, sub);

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
          if (current && state.selectedUserId === userId) await selectUser(current, false);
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
      row.className = "feed-row";
      const main = document.createElement("div");
      main.className = "feed-main";

      const titleLine = document.createElement("div");
      titleLine.className = "feed-title-line";
      const title = document.createElement("span");
      title.className = "feed-title";
      title.textContent = formatPlatform(rel.platform) + " v" + rel.versionName;
      const codeTag = document.createElement("span");
      codeTag.className = "tag mono";
      codeTag.textContent = "构建 " + rel.versionCode;
      titleLine.append(title, codeTag);

      const sub = document.createElement("div");
      sub.className = "feed-sub";
      const assetText = (rel.assets || [])
        .map((a) => a.name + (a.abi ? " " + a.abi : "") + (a.sizeBytes ? " " + fmtBytes(a.sizeBytes) : ""))
        .join(" / ");
      sub.textContent = [assetText, rel.releaseNotes].filter(Boolean).join(" — ") || fmtTime(rel.createdAt);
      main.append(titleLine, sub);

      const right = document.createElement("div");
      right.className = "feed-actions";
      const time = document.createElement("span");
      time.className = "feed-meta tnum";
      time.textContent = fmtTime(rel.createdAt);
      const tag = document.createElement("span");
      tag.className = "tag " + (rel.published ? "ok" : "warn");
      tag.textContent = rel.published ? "已发布" : "草稿";
      right.append(time, tag);

      row.append(main, right);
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
      ["说明", b.notes || "—"],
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

  function openAnnouncementDrawer(existing = null) {
    state.announcementDraft = { expectedUpdatedAt: existing?.updatedAt };
    $("ann-id").value = existing ? existing.id : "";
    $("ann-title").value = existing ? existing.title : "";
    $("ann-level").value = existing ? (existing.level || "info") : "info";
    $("ann-body").value = existing ? existing.body : "";
    $("ann-active").checked = existing ? Boolean(existing.active) : true;
    $("ann-drawer-title").textContent = existing ? "编辑公告" : "发布公告";
    $("ann-submit").textContent = existing ? "保存修改" : "发布公告";
    openDrawer("drawer-announcement");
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
    state.announcements.forEach((ann) => {
      const lv = LEVEL_LABELS[ann.level] || LEVEL_LABELS.info;
      const row = document.createElement("div");
      row.className = "feed-row";

      const main = document.createElement("div");
      main.className = "feed-main";

      const titleLine = document.createElement("div");
      titleLine.className = "feed-title-line";
      const title = document.createElement("span");
      title.className = "feed-title";
      title.textContent = ann.title;
      const tag = document.createElement("span");
      tag.className = "tag " + (ann.active ? lv.cls : "");
      tag.textContent = ann.active ? lv.short : "已停用";
      titleLine.append(title, tag);

      const sub = document.createElement("div");
      sub.className = "feed-sub";
      sub.textContent = ann.body;
      main.append(titleLine, sub);

      const actions = document.createElement("div");
      actions.className = "feed-actions";

      const time = document.createElement("span");
      time.className = "feed-meta tnum";
      time.textContent = fmtTime(ann.updatedAt);

      const toggleBtn = document.createElement("button");
      toggleBtn.type = "button";
      toggleBtn.className = "link-btn muted";
      toggleBtn.textContent = ann.active ? "停用" : "启用";
      toggleBtn.addEventListener("click", async () => {
        try {
          await apiFetch("/admin/announcements", {
            method: "POST",
            body: JSON.stringify({
              id: ann.id,
              expectedUpdatedAt: ann.updatedAt,
              title: ann.title,
              body: ann.body,
              level: ann.level || "info",
              active: !ann.active,
            }),
          });
          showToast(ann.active ? "已停用公告" : "已启用公告", "success");
          await loadAnnouncements();
        } catch (err) {
          reportError(err);
        }
      });

      const editBtn = document.createElement("button");
      editBtn.type = "button";
      editBtn.className = "link-btn";
      editBtn.textContent = "编辑";
      editBtn.addEventListener("click", () => openAnnouncementDrawer(ann));

      const delBtn = document.createElement("button");
      delBtn.type = "button";
      delBtn.className = "link-btn danger";
      delBtn.textContent = "删除";
      delBtn.addEventListener("click", async () => {
        try {
          const version = ann.updatedAt ? "?expectedUpdatedAt=" + encodeURIComponent(ann.updatedAt) : "";
          await apiFetch("/admin/announcements/" + encodeURIComponent(ann.id) + version, { method: "DELETE" });
          showToast("已删除公告", "success");
          await loadAnnouncements();
        } catch (err) {
          reportError(err);
        }
      });

      actions.append(time, toggleBtn, editBtn, delBtn);
      row.append(main, actions);
      wrap.append(row);
    });
  }

  // ---- Audit Logs ----
  function loadAuditLogs() {
    const act = ($("audit-action-input").value || "").trim();
    const qs = act ? "?action=" + encodeURIComponent(act) + "&limit=100" : "?limit=100";
    return latest("audit", () => apiFetch("/admin/audit-logs" + qs), (resp) => {
      state.auditLogs = resp.logs || [];
      $("audit-count").textContent = "最近 " + state.auditLogs.length + " 条";
      renderAuditLogs();
    });
  }

  function openAuditDetail(log) {
    const body = $("audit-detail-body");
    if (!body) return;
    clearEl(body);
    const meta = ACTION_META[log.action] || { label: log.action, cls: "" };

    const card = document.createElement("div");
    card.className = "kv-card";
    const rows = [
      ["事件", meta.label],
      ["操作说明", formatAuditSummary(log)],
      ["操作者", formatAuditActor(log)],
      ["对象", formatAuditTarget(log)],
      ["时间", fmtTime(log.createdAt)],
      ["来源 IP", log.ipAddress || "—"],
    ];
    rows.forEach(([k, v]) => {
      const r = document.createElement("div");
      r.className = "kv-row";
      const kl = document.createElement("span");
      kl.className = "muted";
      kl.textContent = k;
      const vl = document.createElement("span");
      vl.className = k === "来源 IP" ? "mono small" : "small strong";
      vl.textContent = v;
      r.append(kl, vl);
      card.append(r);
    });
    body.append(card);

    const techBlock = document.createElement("div");
    techBlock.className = "section-block";
    const techLabel = document.createElement("div");
    techLabel.className = "small muted";
    techLabel.textContent = "原始技术字段";
    const pre = document.createElement("pre");
    pre.className = "mono code-block";
    pre.textContent = JSON.stringify({
      action: log.action,
      actorUserId: log.actorUserId || null,
      targetType: log.targetType || null,
      targetId: log.targetId || null,
      detail: log.detail || {},
    }, null, 2);
    techBlock.append(techLabel, pre);
    body.append(techBlock);

    openDrawer("drawer-audit");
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
      const meta = ACTION_META[log.action] || { label: log.action, cls: "" };
      const tr = document.createElement("tr");
      tr.className = "clickable";
      tr.addEventListener("click", () => openAuditDetail(log));

      const tdTime = document.createElement("td");
      tdTime.className = "small muted tnum";
      tdTime.textContent = fmtTime(log.createdAt);

      const tdAction = document.createElement("td");
      const tag = document.createElement("span");
      tag.className = "tag " + meta.cls;
      tag.textContent = meta.label;
      tdAction.append(tag);

      const tdActor = document.createElement("td");
      tdActor.className = "strong";
      tdActor.textContent = formatAuditActor(log);

      const tdTarget = document.createElement("td");
      tdTarget.className = "small";
      tdTarget.textContent = formatAuditTarget(log);

      const tdIp = document.createElement("td");
      tdIp.className = "mono small muted";
      tdIp.textContent = formatIpCompact(log.ipAddress);
      if (log.ipAddress) tdIp.title = log.ipAddress;

      const tdSummary = document.createElement("td");
      tdSummary.className = "small muted";
      tdSummary.textContent = formatAuditSummary(log);

      tr.append(tdTime, tdAction, tdActor, tdTarget, tdIp, tdSummary);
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
          appVersion: "2.7.0",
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

  function bindPublishForm(id, publish, reload = loadReleases) {
    const form = $(id);
    form.addEventListener("submit", async (e) => {
      e.preventDefault();
      const controls = Array.from(form.elements);
      if (controls.some((control) => control.disabled)) return;
      controls.forEach((control) => { control.disabled = true; });
      const owner = state;
      const generation = owner.drawerGeneration;
      const draft = owner.announcementDraft;
      try {
        await publish();
        if (state !== owner) return;
        if (id !== "announcement-form" || draft === owner.announcementDraft) {
          form.reset();
          if (id === "announcement-form") $("ann-id").value = "";
        }
        if (generation === owner.drawerGeneration) closeDrawers();
        reload();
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

    $("drawer-backdrop").addEventListener("click", closeDrawers);
    document.querySelectorAll("[data-close-drawer]").forEach((btn) => {
      btn.addEventListener("click", closeDrawers);
    });

    document.querySelectorAll("#sidebar-nav .nav-item").forEach((btn) => {
      btn.addEventListener("click", () => switchTab(btn.dataset.tab));
    });
    document.querySelectorAll("[data-jump]").forEach((btn) => {
      btn.addEventListener("click", () => switchTab(btn.dataset.jump));
    });

    // Drawer openers
    $("btn-open-invite-drawer").addEventListener("click", () => openDrawer("drawer-invite"));
    $("btn-open-release-drawer").addEventListener("click", () => openDrawer("drawer-release"));
    $("btn-open-policy-drawer").addEventListener("click", () => openDrawer("drawer-policy"));
    $("btn-open-ann-drawer").addEventListener("click", () => openAnnouncementDrawer(null));

    // One-click sync latest GitHub Release into local distribution feed
    $("btn-sync-github-release").addEventListener("click", async () => {
      const btn = $("btn-sync-github-release");
      const owner = state;
      if (btn.disabled) return;
      btn.disabled = true;
      const orig = btn.textContent;
      btn.textContent = "同步中…";
      try {
        const resp = await apiFetch("/admin/releases/sync-github", {
          method: "POST",
          body: "{}",
        });
        if (state !== owner) return;
        const ver = resp.versionName || resp.tag || "";
        const cnt = Array.isArray(resp.releases) ? resp.releases.length : 0;
        showToast("已同步 " + (ver ? "v" + ver : "最新版本") + (cnt > 0 ? "（" + cnt + " 个平台）" : ""), "success");
        loadReleases();
      } catch (err) {
        if (state === owner) reportError(err);
      } finally {
        if (state === owner) {
          btn.disabled = false;
          btn.textContent = orig;
        }
      }
    });

    // Invite expiry presets
    document.querySelectorAll("#inv-expiry-presets .preset-btn").forEach((btn) => {
      btn.addEventListener("click", () => {
        $("inv-expires").value = btn.dataset.hours || "";
        document.querySelectorAll("#inv-expiry-presets .preset-btn").forEach((b) => b.classList.toggle("active", b === btn));
      });
    });
    $("inv-expires").addEventListener("input", () => {
      const val = $("inv-expires").value.trim();
      document.querySelectorAll("#inv-expiry-presets .preset-btn").forEach((b) => {
        b.classList.toggle("active", (b.dataset.hours || "") === val);
      });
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
        owner.oauthProviders = Array.isArray(resp.oauthProviders) ? resp.oauthProviders : [];
        showToast(owner.requireInvite ? "已开启强制邀请码注册" : "已开放注册", "success");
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
          if (current) await selectUser(current, false);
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
      showToast("已保存版本 v" + payload.versionName, "success");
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

    // Announcements form (create or edit)
    bindPublishForm("announcement-form", async () => {
      const id = ($("ann-id").value || "").trim();
      const title = $("ann-title").value.trim();
      const body = $("ann-body").value.trim();
      const level = $("ann-level").value || "info";
      const active = $("ann-active").checked;
      if (!title || !body) throw new Error("请输入公告标题和正文");
      const payload = { title, body, level, active };
      if (id) {
        payload.id = id;
        payload.expectedUpdatedAt = state.announcementDraft?.expectedUpdatedAt;
      }
      await apiFetch("/admin/announcements", {
        method: "POST",
        body: JSON.stringify(payload),
      });
      showToast(id ? "公告已更新" : (active ? "公告已发布" : "公告已保存"), "success");
    }, loadAnnouncements);

    // Audit filter
    $("audit-filter-form").addEventListener("submit", (e) => {
      e.preventDefault();
      loadAuditLogs();
    });
    $("audit-action-input").addEventListener("change", () => {
      loadAuditLogs();
    });
  }

  if (typeof window !== "undefined" && window.addEventListener) {
    window.addEventListener("keydown", (e) => {
      if (e.key === "Escape" && state.openDrawer) closeDrawers();
    });
  }

  initTheme();
  bindLogin();
  bindShellEvents();
  renderAuthState();
})();
