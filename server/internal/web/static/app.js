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
    audit: "审计日志",
  };

  const ACTION_LABELS = {
    "auth.login": "账号登录",
    "auth.register": "账号注册",
    "auth.password.change": "修改密码",
    "admin.invite.create": "生成邀请码",
    "admin.invite.revoke": "撤销邀请码",
    "admin.user.update": "更新用户",
    "admin.device.revoke": "强制下线设备",
    "admin.release.upsert": "发布客户端版本",
    "admin.policy_data.create": "发布策略数据包",
  };

  const state = {
    session: loadSession(),
    tab: "overview",
    invites: [],
    inviteFilter: "all",
    users: [],
    selectedUserId: null,
    selectedUserDevices: [],
    releases: [],
    releasePlatform: "",
    policyBundle: null,
    auditLogs: [],
    refreshPromise: null,
  };

  const $ = (id) => document.getElementById(id);

  function loadSession() {
    try {
      const raw = sessionStorage.getItem(STORAGE_KEY);
      if (!raw) return null;
      const parsed = JSON.parse(raw);
      return parsed && parsed.token ? parsed : null;
    } catch {
      return null;
    }
  }

  function saveSession(sess) {
    state.session = sess;
    if (sess) {
      sessionStorage.setItem(STORAGE_KEY, JSON.stringify(sess));
    } else {
      sessionStorage.removeItem(STORAGE_KEY);
    }
  }

  function getDeviceId() {
    let id = localStorage.getItem(DEVICE_KEY);
    if (!id) {
      const bytes = new Uint8Array(8);
      crypto.getRandomValues(bytes);
      id = "web_" + Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
      localStorage.setItem(DEVICE_KEY, id);
    }
    return id;
  }

  // ---- Theme ----
  function initTheme() {
    const saved = localStorage.getItem(THEME_KEY);
    const dark = saved === "dark" || (saved === null && window.matchMedia("(prefers-color-scheme: dark)").matches);
    document.body.classList.toggle("dark", dark);
  }

  function toggleTheme() {
    const next = !document.body.classList.contains("dark");
    document.body.classList.toggle("dark", next);
    localStorage.setItem(THEME_KEY, next ? "dark" : "light");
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
  async function apiFetch(path, options = {}, allowRefresh = true) {
    const headers = Object.assign({ Accept: "application/json" }, options.headers || {});
    if (options.body && !headers["Content-Type"]) {
      headers["Content-Type"] = "application/json";
    }
    if (state.session && state.session.token) {
      headers["Authorization"] = "Bearer " + state.session.token;
    }
    const resp = await fetch(path, Object.assign({}, options, { headers }));
    if (resp.status === 401 && allowRefresh && state.session && state.session.refreshToken) {
      const ok = await refreshAccessToken();
      if (ok) return apiFetch(path, options, false);
    }
    const text = await resp.text();
    let data = null;
    if (text) {
      try {
        data = JSON.parse(text);
      } catch {
        data = null;
      }
    }
    if (!resp.ok) {
      const msg = (data && (data.message || data.error)) || ("请求失败（HTTP " + resp.status + "）");
      const err = new Error(msg);
      err.status = resp.status;
      if (resp.status === 401 || resp.status === 403) {
        if (resp.status === 401 && state.session) {
          saveSession(null);
          renderAuthState();
        }
      }
      throw err;
    }
    return data;
  }

  async function refreshAccessToken() {
    if (state.refreshPromise) return state.refreshPromise;
    const rt = state.session && state.session.refreshToken;
    if (!rt) return false;
    state.refreshPromise = (async () => {
      try {
        const resp = await fetch("/v1/auth/refresh", {
          method: "POST",
          headers: { "Content-Type": "application/json", Accept: "application/json" },
          body: JSON.stringify({ refreshToken: rt }),
        });
        if (!resp.ok) return false;
        const data = await resp.json();
        if (!data || !data.token || data.role !== "admin") return false;
        saveSession({
          accountId: data.accountId,
          username: data.username,
          email: data.email || "",
          role: data.role,
          token: data.token,
          refreshToken: data.refreshToken || rt,
        });
        return true;
      } catch {
        return false;
      } finally {
        state.refreshPromise = null;
      }
    })();
    return state.refreshPromise;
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
    try {
      await navigator.clipboard.writeText(text);
      showToast(successMsg || "已复制到剪贴板", "success");
    } catch {
      showToast("复制失败，请手动选中复制", "error");
    }
  }

  function inviteStatus(inv) {
    if (inv.revoked) return { key: "revoked", label: "已撤销", cls: "danger" };
    if (inv.expiresAt && new Date(inv.expiresAt).getTime() <= Date.now()) {
      return { key: "revoked", label: "已过期", cls: "warn" };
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

  async function checkHealth() {
    const badge = $("health-indicator");
    const txt = $("health-text");
    try {
      const resp = await fetch("/readyz");
      if (resp.ok) {
        badge.className = "health-badge ok";
        txt.textContent = "服务正常";
      } else {
        badge.className = "health-badge err";
        txt.textContent = "数据库异常";
      }
    } catch {
      badge.className = "health-badge err";
      txt.textContent = "连接中断";
    }
  }

  async function loadCurrentTab() {
    if (!state.session) return;
    try {
      if (state.tab === "overview") await loadOverview();
      else if (state.tab === "invites") await loadInvites();
      else if (state.tab === "users") await loadUsers();
      else if (state.tab === "releases") await loadReleases();
      else if (state.tab === "audit") await loadAuditLogs();
    } catch (err) {
      showToast(err.message || "加载数据失败", "error");
    }
  }

  // ---- Overview ----
  async function loadOverview() {
    const [stats, logsResp, relResp] = await Promise.all([
      apiFetch("/admin/stats"),
      apiFetch("/admin/audit-logs?limit=8"),
      apiFetch("/admin/releases?limit=6"),
    ]);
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

  // ---- Invites ----
  async function loadInvites() {
    const resp = await apiFetch("/admin/invites?limit=200");
    state.invites = (resp && resp.invites) || [];
    renderInvites();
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
            showToast(err.message, "error");
          }
        });
        tdAct.append(revBtn);
      }

      tr.append(tdCode, tdUses, tdExp, tdNote, tdStatus, tdAct);
      tbody.append(tr);
    });
  }

  // ---- Users & Devices ----
  async function loadUsers() {
    const q = ($("user-search-input").value || "").trim();
    const qs = q ? "?q=" + encodeURIComponent(q) + "&limit=200" : "?limit=200";
    const resp = await apiFetch("/admin/users" + qs);
    state.users = (resp && resp.users) || [];
    $("users-count").textContent = "共 " + state.users.length + " 位用户";
    renderUsers();
    if (state.selectedUserId) {
      const stillExists = state.users.find((u) => u.accountId === state.selectedUserId);
      if (stillExists) await selectUser(stillExists);
      else clearUserDetail();
    }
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
    $("user-detail-empty").classList.remove("hidden");
    $("user-detail-content").classList.add("hidden");
  }

  async function selectUser(user) {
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

    try {
      const resp = await apiFetch("/admin/users/" + encodeURIComponent(user.accountId) + "/devices");
      const devices = (resp && resp.devices) || [];
      renderUserDevices(user.accountId, devices);
    } catch (err) {
      showToast(err.message, "error");
    }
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
          if (current) await selectUser(current);
        } catch (err) {
          showToast(err.message, "error");
        }
      });

      row.append(main, btn);
      wrap.append(row);
    });
  }

  // ---- Releases & Policy Data ----
  async function loadReleases() {
    const qs = state.releasePlatform ? "?platform=" + encodeURIComponent(state.releasePlatform) + "&limit=50" : "?limit=50";
    const [relResp, polResp] = await Promise.all([
      apiFetch("/admin/releases" + qs),
      apiFetch("/v1/policy-data/latest").catch((err) => (err.status === 404 ? null : Promise.reject(err))),
    ]);
    state.releases = (relResp && relResp.releases) || [];
    state.policyBundle = polResp;
    renderReleases();
    renderPolicyBundle();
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

  // ---- Audit Logs ----
  async function loadAuditLogs() {
    const act = ($("audit-action-input").value || "").trim();
    const qs = act ? "?action=" + encodeURIComponent(act) + "&limit=100" : "?limit=100";
    const resp = await apiFetch("/admin/audit-logs" + qs);
    state.auditLogs = (resp && resp.logs) || [];
    $("audit-count").textContent = "显示最近 " + state.auditLogs.length + " 条";
    renderAuditLogs();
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
  function bindEvents() {
    $("login-form").addEventListener("submit", async (e) => {
      e.preventDefault();
      const idVal = $("login-identifier").value.trim();
      const pwVal = $("login-password").value;
      const btn = $("login-submit");
      btn.disabled = true;
      btn.textContent = "登录中…";
      try {
        const body = {
          password: pwVal,
          deviceId: getDeviceId(),
          deviceName: "Wisp Admin Web",
          platform: "web",
          appVersion: "2.3.0",
        };
        if (idVal.includes("@")) body.email = idVal;
        else body.username = idVal;
        const data = await apiFetch("/v1/auth/login", { method: "POST", body: JSON.stringify(body) }, false);
        if (!data || data.role !== "admin") {
          throw new Error("该账号没有管理员权限");
        }
        saveSession({
          accountId: data.accountId,
          username: data.username,
          email: data.email || "",
          role: data.role,
          token: data.token,
          refreshToken: data.refreshToken || "",
        });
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

    $("btn-logout").addEventListener("click", async () => {
      try {
        await apiFetch("/v1/auth/logout", { method: "POST", body: "{}" }, false);
      } catch {
        // Best-effort remote revoke.
      }
      saveSession(null);
      clearUserDetail();
      renderAuthState();
      showToast("已退出登录", "info");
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
      const count = parseInt($("inv-count").value, 10) || 1;
      const maxUses = parseInt($("inv-max-uses").value, 10) || 1;
      const expRaw = $("inv-expires").value.trim();
      const note = $("inv-note").value.trim();
      const payload = { count, maxUses, note };
      if (expRaw) payload.expiresInHours = parseInt(expRaw, 10);
      const btn = $("inv-submit");
      btn.disabled = true;
      try {
        const resp = await apiFetch("/admin/invites", { method: "POST", body: JSON.stringify(payload) });
        const created = (resp && resp.invites) || [];
        const codes = created.map((i) => i.code).join("\n");
        $("inv-created-codes").textContent = codes;
        $("inv-created-box").classList.toggle("hidden", !codes);
        showToast("已生成 " + created.length + " 个邀请码", "success");
        await loadInvites();
      } catch (err) {
        showToast(err.message, "error");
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
      loadUsers().catch((err) => showToast(err.message, "error"));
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
        showToast(err.message, "error");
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
        showToast(err.message, "error");
      }
    });

    $("ud-reset-pw-form").addEventListener("submit", async (e) => {
      e.preventDefault();
      const user = state.users.find((u) => u.accountId === state.selectedUserId);
      if (!user) return;
      const newPassword = $("ud-new-password").value;
      try {
        await apiFetch("/admin/users/" + encodeURIComponent(user.accountId), {
          method: "PATCH",
          body: JSON.stringify({ newPassword }),
        });
        $("ud-new-password").value = "";
        showToast("已重置密码，该用户其余设备已下线", "success");
      } catch (err) {
        showToast(err.message, "error");
      }
    });

    // Releases & Policy
    document.querySelectorAll("#release-platform-filter .seg-btn").forEach((btn) => {
      btn.addEventListener("click", () => {
        state.releasePlatform = btn.dataset.platform;
        document.querySelectorAll("#release-platform-filter .seg-btn").forEach((b) => b.classList.toggle("active", b === btn));
        loadReleases().catch((err) => showToast(err.message, "error"));
      });
    });

    $("release-form").addEventListener("submit", async (e) => {
      e.preventDefault();
      const payload = {
        platform: $("rel-platform").value,
        versionName: $("rel-name").value.trim(),
        versionCode: parseInt($("rel-code").value, 10) || 0,
        releaseNotes: $("rel-notes").value.trim(),
        published: $("rel-published").checked,
        assets: [
          {
            name: $("rel-asset-name").value.trim(),
            abi: $("rel-asset-abi").value.trim(),
            downloadUrl: $("rel-asset-url").value.trim(),
            sha256: $("rel-asset-sha").value.trim().toLowerCase(),
            sizeBytes: parseInt($("rel-asset-size").value, 10) || 0,
          },
        ],
      };
      try {
        await apiFetch("/admin/releases", { method: "POST", body: JSON.stringify(payload) });
        showToast("已保存版本 " + payload.versionName, "success");
        $("release-form").reset();
        $("rel-published").checked = true;
        await loadReleases();
      } catch (err) {
        showToast(err.message, "error");
      }
    });

    $("policy-form").addEventListener("submit", async (e) => {
      e.preventDefault();
      const payload = {
        version: $("pol-ver").value.trim(),
        downloadUrl: $("pol-url").value.trim(),
        sha256: $("pol-sha").value.trim().toLowerCase(),
        notes: $("pol-notes").value.trim(),
        published: true,
      };
      try {
        await apiFetch("/admin/policy-data", { method: "POST", body: JSON.stringify(payload) });
        showToast("已发布策略数据包 v" + payload.version, "success");
        $("policy-form").reset();
        await loadReleases();
      } catch (err) {
        showToast(err.message, "error");
      }
    });

    // Audit filter
    $("audit-filter-form").addEventListener("submit", (e) => {
      e.preventDefault();
      loadAuditLogs().catch((err) => showToast(err.message, "error"));
    });
  }

  initTheme();
  bindEvents();
  renderAuthState();
})();
