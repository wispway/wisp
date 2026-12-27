(() => {
  const I18N = {
    zh: {
      "nav.hero": "概览",
      "nav.engine": "引擎",
      "nav.preview": "跨端与主题",
      "nav.capabilities": "能力",
      "nav.download": "下载",
      "lang.system": "自动",
      "hero.badge": "sing-box 1.14.10",
      "hero.title": "轻盈、克制的多端网络引擎",
      "hero.sub": "一套共享核心驱动 Windows 与 Android 原生体验。从智能进程分流到零知识端到端加密云同步，每一处细节安静而精准。",
      "hero.ctaWindows": "下载 Windows 版",
      "hero.ctaAndroid": "下载 Android 版",
      "hero.ctaExplore": "在线体验交互",
      "hero.trust": "GPL-3.0 开源免费 · 无广告 · 零遥测 · 支持离线加密备份与自建云同步",
      "hero.scrollHint": "向下滚动探索",
      "stage.running": "运行中",
      "stage.ready": "已就绪",
      "engine.eyebrow": "共享核心 · :core + sing-box 1.14.10",
      "engine.title": "每一条请求，都有清晰归处",
      "engine.desc": "解析、分流编译、规则集与链式代理全部沉淀在纯 JVM 共享核心。Windows 与 Android 使用同一套确定性路由规则，进程、域名与策略组一目了然。",
      "engine.hubTitle": "智能分流引擎",
      "engine.outProxy": "代理节点",
      "engine.outChain": "链式代理",
      "engine.outDirect": "直连 / 拦截",
      "preview.eyebrow": "跨端设计 · 实时换色",
      "preview.title": "选一种色调，双端随之呼吸",
      "preview.desc": "同一套视觉秩序在桌面端与移动端各自生长。点击下方切换平台与强调色，整个页面与界面预览将同步变换。",
      "preview.desktop": "Windows 桌面端",
      "preview.android": "Android 移动端",
      "accent.blue": "钴蓝",
      "accent.cyan": "清青",
      "accent.slate": "石墨",
      "accent.amber": "暖琥珀",
      "mock.overview": "概览",
      "mock.proxies": "代理",
      "mock.rules": "分流",
      "mock.activity": "活动",
      "mock.connectivity": "连通性测试",
      "mock.quota": "当前配置用量",
      "mock.quotaSub": "剩余 24 天 · VLESS",
      "mock.groups": "策略组快览",
      "mock.groupSelect": "节点选择",
      "mock.groupAuto": "自动测速",
      "mock.rule": "智能",
      "mock.global": "全局",
      "mock.direct": "直连",
      "mock.today": "今日用量",
      "cap.eyebrow": "为细节而生",
      "cap.title": "克制外观下，能力毫不妥协",
      "cap.c1.t": "智能分流与一键进程路由",
      "cap.c1.d": "桌面端可在活动页直接对任意进程或域名一键设为直连或代理，配合规则集、自定义策略组与链式代理精准掌控流量。",
      "cap.c2.t": "零知识端到端加密配置库",
      "cap.c2.d": "订阅链接与节点凭据在客户端本地经 AES-256-GCM 与 PBKDF2 加密后才同步至云端，口令不落盘，服务端全程零感知。",
      "cap.c3.t": "后台静默同步与离线备份",
      "cap.c3.d": "登录账号后修改规则自动防抖同步多端；不部署服务器也可导出加密 .wisp 快照，一键跨设备完整迁移。",
      "cap.c4.t": "单容器自建云与管理后台",
      "cap.c4.d": "Go + PostgreSQL 16 + 内嵌 Web 控制台，Docker Compose 一键部署。支持动态邀请码、设备管理与版本分发。",
      "cap.c5.t": "面向效率的桌面端细节",
      "cap.c5.d": "支持一键复制 PowerShell / CMD / Bash 终端代理命令、DNS 实时观测、应用流量排行、订阅剩余流量进度与开机静默自启。",
      "cap.c6.t": "多语言原生自适应",
      "cap.c6.d": "桌面端、Android 与官网均自动适配系统语言，并可在设置内随时切换简体中文与 English，无需重启立即生效。",
      "dl.eyebrow": "获取 Wisp",
      "dl.meta": "每次发布自动生成 SHA-256 校验文件，并支持应用内安全校验升级。",
      "dl.allReleases": "全部历史版本 ›",
      "dl.serverTab": "自建云端",
      "dl.winMsiTitle": "标准安装版（推荐）",
      "dl.winMsiSub": "Windows 10 / 11 x64 · MSI · 含开始菜单与桌面快捷方式",
      "dl.winZipTitle": "绿色便携版",
      "dl.winZipSub": "Windows x64 · ZIP · 解压即用，免安装",
      "dl.androidTitle": "Android 安装包",
      "dl.androidSub": "Android 8.0+ · arm64-v8a · 内置 libbox 1.14.10",
      "dl.copy": "复制",
      "dl.copied": "已复制",
      "dl.serverNote": "启动后内置单容器云同步 API 与 Web 管理后台，亦可将本官网静态目录直接挂载至自有域名。",
      "footer.license": "基于 GPL-3.0 协议开源 · 静态单页支持 GitHub Pages 与自建服务器无缝部署",
      "footer.releases": "发布页",
      "footer.issues": "问题反馈",
    },
    en: {
      "nav.hero": "Overview",
      "nav.engine": "Engine",
      "nav.preview": "Apps & Themes",
      "nav.capabilities": "Features",
      "nav.download": "Download",
      "lang.system": "Auto",
      "hero.badge": "sing-box 1.14.10",
      "hero.title": "A light, restrained multi-platform network engine",
      "hero.sub": "One shared core powering native Windows and Android clients. From per-process routing to zero-knowledge E2EE cloud sync, built for quiet precision.",
      "hero.ctaWindows": "Download for Windows",
      "hero.ctaAndroid": "Download for Android",
      "hero.ctaExplore": "Try Interactive Preview",
      "hero.trust": "GPL-3.0 Open Source · No Ads · Zero Telemetry · Offline Encrypted Backups & Self-Hosted Cloud",
      "hero.scrollHint": "Scroll to explore",
      "stage.running": "Running",
      "stage.ready": "Ready",
      "engine.eyebrow": "Shared Core · :core + sing-box 1.14.10",
      "engine.title": "Every request knows where it belongs",
      "engine.desc": "Parsing, rule compilation, rule sets, and proxy chains live in one deterministic JVM core shared across Windows and Android.",
      "engine.hubTitle": "Smart Rule Engine",
      "engine.outProxy": "Proxy Node",
      "engine.outChain": "Proxy Chain",
      "engine.outDirect": "Direct / Reject",
      "preview.eyebrow": "Cross-Platform · Live Theming",
      "preview.title": "Pick one accent. Both apps breathe together.",
      "preview.desc": "One visual language adapted naturally for desktop and mobile. Switch platform or accent below to re-theme both the preview and this page live.",
      "preview.desktop": "Windows Desktop",
      "preview.android": "Android App",
      "accent.blue": "Cobalt",
      "accent.cyan": "Cyan",
      "accent.slate": "Slate",
      "accent.amber": "Amber",
      "mock.overview": "Overview",
      "mock.proxies": "Proxies",
      "mock.rules": "Rules",
      "mock.activity": "Activity",
      "mock.connectivity": "Connectivity",
      "mock.quota": "Subscription Quota",
      "mock.quotaSub": "24d left · VLESS",
      "mock.groups": "Proxy Groups",
      "mock.groupSelect": "Proxy Select",
      "mock.groupAuto": "Auto Best",
      "mock.rule": "Rule",
      "mock.global": "Global",
      "mock.direct": "Direct",
      "mock.today": "Today",
      "cap.eyebrow": "Built for details",
      "cap.title": "Calm surface, uncompromising power",
      "cap.c1.t": "Smart Routing & One-Click Process Rules",
      "cap.c1.d": "Route any process or domain to Direct or Proxy directly from Activity, backed by rule sets, custom groups, and chained proxies.",
      "cap.c2.t": "Zero-Knowledge E2EE Subscription Vault",
      "cap.c2.d": "Subscriptions and node credentials are encrypted locally with AES-256-GCM and PBKDF2 before upload. Passphrases never touch disk or servers.",
      "cap.c3.t": "Silent Background Sync & Offline Backups",
      "cap.c3.d": "Signed-in devices sync policy edits quietly after a short debounce; or export an encrypted .wisp snapshot offline anytime.",
      "cap.c4.t": "Single-Container Cloud & Admin Console",
      "cap.c4.d": "Go + PostgreSQL 16 + embedded Web Admin via Docker Compose. Dynamic invite policy, device sessions, and release feeds included.",
      "cap.c5.t": "Desktop-First Efficiency Tools",
      "cap.c5.d": "Copy PowerShell / CMD / Bash proxy commands in one click, inspect live DNS & top app traffic, track subscription quota, and launch silently at login.",
      "cap.c6.t": "Adaptive Multi-Language",
      "cap.c6.d": "Windows, Android, and this website auto-adapt to your OS language and let you switch between 中文 and English instantly in Settings.",
      "dl.eyebrow": "Get Wisp",
      "dl.meta": "Every release ships with SHA-256 checksums and verified in-app updates.",
      "dl.allReleases": "All Releases ›",
      "dl.serverTab": "Self-Hosted",
      "dl.winMsiTitle": "Windows Installer (Recommended)",
      "dl.winMsiSub": "Windows 10 / 11 x64 · MSI · Start Menu & Desktop shortcut",
      "dl.winZipTitle": "Portable Archive",
      "dl.winZipSub": "Windows x64 · ZIP · Extract and run, no install needed",
      "dl.androidTitle": "Android APK",
      "dl.androidSub": "Android 8.0+ · arm64-v8a · Bundled libbox 1.14.10",
      "dl.copy": "Copy",
      "dl.copied": "Copied",
      "dl.serverNote": "Runs the cloud sync API and embedded Web Admin in one container, and can also serve this static site on your own domain.",
      "footer.license": "Open-source under GPL-3.0 · Static site ready for GitHub Pages or self-hosted servers",
      "footer.releases": "Releases",
      "footer.issues": "Issues",
    },
  };

  const root = document.documentElement;
  const isAndroidVisitor = /android/i.test(navigator.userAgent);

  // 1. Build scalloped 10-lobe Wisp bloom SVG path
  function buildBloomPath(cx, cy, rBase, amp, lobes) {
    const pts = [];
    const steps = 160;
    for (let i = 0; i <= steps; i++) {
      const a = (i / steps) * Math.PI * 2;
      const r = rBase + Math.cos(a * lobes) * amp;
      const x = (cx + Math.cos(a) * r).toFixed(2);
      const y = (cy + Math.sin(a) * r).toFixed(2);
      pts.push((i === 0 ? "M" : "L") + x + " " + y);
    }
    return pts.join(" ") + " Z";
  }
  const bloomPath = document.getElementById("bloomPath");
  if (bloomPath) bloomPath.setAttribute("d", buildBloomPath(60, 60, 48, 5.2, 10));

  // 2. Theme (Light / Dark)
  // Browsers can deny even reading localStorage. Keep the page usable without persistence.
  function preference(key) {
    try { return localStorage.getItem(key); } catch { return null; }
  }
  function savePreference(key, value) {
    try { localStorage.setItem(key, value); } catch { /* In-memory selection still applies. */ }
  }
  const storedTheme = preference("wisp_site_theme");
  const systemDark = window.matchMedia("(prefers-color-scheme: dark)").matches;
  root.dataset.theme = storedTheme || (systemDark ? "dark" : "light");
  document.getElementById("themeToggle")?.addEventListener("click", () => {
    const next = root.dataset.theme === "dark" ? "light" : "dark";
    root.dataset.theme = next;
    savePreference("wisp_site_theme", next);
  });

  // 3. Language (system / zh / en)
  function resolveLang(pref) {
    if (pref === "zh" || pref === "en") return pref;
    return (navigator.language || "zh").toLowerCase().startsWith("zh") ? "zh" : "en";
  }
  let langPref = preference("wisp_site_lang") || "system";
  let runningDemo = true;

  function applyLang() {
    const effective = resolveLang(langPref);
    const dict = I18N[effective] || I18N.zh;
    root.lang = effective === "en" ? "en" : "zh-CN";
    document.title = effective === "en" ? "Wisp — A light, restrained multi-platform network engine" : "Wisp — 轻盈、克制的多端网络引擎";
    document.querySelectorAll("[data-i18n]").forEach((el) => {
      const key = el.getAttribute("data-i18n");
      if (key && dict[key]) el.textContent = dict[key];
    });
    const cta = document.getElementById("heroCtaLabel");
    if (cta) cta.textContent = dict[isAndroidVisitor ? "hero.ctaAndroid" : "hero.ctaWindows"];
    const statusText = document.getElementById("bloomStatusText");
    if (statusText) statusText.textContent = dict[runningDemo ? "stage.running" : "stage.ready"];
    document.querySelectorAll(".lang-switch button").forEach((btn) => {
      btn.classList.toggle("active", btn.dataset.lang === langPref);
    });
  }
  document.querySelectorAll(".lang-switch button").forEach((btn) => {
    btn.addEventListener("click", () => {
      langPref = btn.dataset.lang || "system";
      savePreference("wisp_site_lang", langPref);
      applyLang();
    });
  });
  applyLang();

  // 4. Interactive Hero Bloom Toggle + Simulated Telemetry
  const bloomToggle = document.getElementById("bloomToggle");
  const bloomDot = document.getElementById("bloomStatusDot");
  const stageSpeeds = document.getElementById("stageSpeeds");
  const demoDown = document.getElementById("demoDown");
  const demoUp = document.getElementById("demoUp");
  const bloomTimer = document.getElementById("bloomTimer");
  let demoSec = 768;

  bloomToggle?.addEventListener("click", () => {
    runningDemo = !runningDemo;
    bloomToggle.classList.toggle("is-running", runningDemo);
    bloomToggle.setAttribute("aria-pressed", String(runningDemo));
    stageSpeeds?.classList.toggle("is-idle", !runningDemo);
    if (bloomDot) bloomDot.style.background = runningDemo ? "var(--success)" : "var(--quiet)";
    applyLang();
  });

  setInterval(() => {
    if (!runningDemo) return;
    demoSec += 1;
    const h = String(Math.floor(demoSec / 3600)).padStart(2, "0");
    const m = String(Math.floor((demoSec % 3600) / 60)).padStart(2, "0");
    const s = String(demoSec % 60).padStart(2, "0");
    if (bloomTimer) bloomTimer.textContent = `${h}:${m}:${s}`;
    if (demoDown) demoDown.textContent = (1.6 + Math.random() * 2.1).toFixed(1);
    if (demoUp) demoUp.textContent = String(Math.round(120 + Math.random() * 140));
  }, 1500);

  // 5. Studio Platform & Live 4-Accent Switcher
  document.querySelectorAll(".seg-btn").forEach((btn) => {
    btn.addEventListener("click", () => {
      const dev = btn.dataset.device;
      document.querySelectorAll(".seg-btn").forEach((b) => b.classList.toggle("active", b === btn));
      document.getElementById("mockupDesktop")?.classList.toggle("active", dev === "desktop");
      document.getElementById("mockupAndroid")?.classList.toggle("active", dev === "android");
    });
  });

  document.querySelectorAll("[data-accent-pick]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const accent = btn.getAttribute("data-accent-pick") || "blue";
      root.dataset.accent = accent;
      document.querySelectorAll("[data-accent-pick]").forEach((b) => b.classList.toggle("active", b === btn));
    });
  });

  // 6. Download OS Tabs & Copy Docker Snippet
  function selectDlOs(os) {
    document.querySelectorAll(".dl-tab").forEach((t) => t.classList.toggle("active", t.dataset.os === os));
    document.getElementById("panelWindows")?.classList.toggle("active", os === "windows");
    document.getElementById("panelAndroid")?.classList.toggle("active", os === "android");
    document.getElementById("panelServer")?.classList.toggle("active", os === "server");
  }
  document.querySelectorAll(".dl-tab").forEach((tab) => {
    tab.addEventListener("click", () => selectDlOs(tab.dataset.os || "windows"));
  });
  if (isAndroidVisitor) selectDlOs("android");

  const copyBtn = document.getElementById("copyDockerBtn");
  copyBtn?.addEventListener("click", async () => {
    const cmd = document.getElementById("dockerCmd")?.textContent || "";
    try {
      await navigator.clipboard.writeText(cmd);
      const dict = I18N[resolveLang(langPref)] || I18N.zh;
      copyBtn.textContent = dict["dl.copied"];
      setTimeout(() => { copyBtn.textContent = I18N[resolveLang(langPref)]["dl.copy"]; }, 1800);
    } catch {
      // Clipboard blocked on file:// origin in some browsers; fail silently.
    }
  });

  // 7. Choreographed Scroll-Reveal Observer & Bottom Scroll Ruler
  const revealObserver = new IntersectionObserver(
    (entries) => {
      entries.forEach((entry) => {
        if (entry.isIntersecting) {
          entry.target.classList.add("is-visible");
          revealObserver.unobserve(entry.target);
        }
      });
    },
    { threshold: 0.14, rootMargin: "0px 0px -56px 0px" }
  );
  document.querySelectorAll(".reveal").forEach((el) => revealObserver.observe(el));

  const sections = Array.from(document.querySelectorAll("main section[id]"));
  const rulerItems = Array.from(document.querySelectorAll(".ruler-item"));
  const sectionObserver = new IntersectionObserver(
    (entries) => {
      entries.forEach((entry) => {
        if (entry.isIntersecting) {
          const id = entry.target.id;
          rulerItems.forEach((item) => item.classList.toggle("active", item.dataset.target === id));
        }
      });
    },
    { threshold: 0.35 }
  );
  sections.forEach((sec) => sectionObserver.observe(sec));

  // Subtle hero parallax depth while scrolling down
  const heroStage = document.getElementById("heroStage");
  if (heroStage && !window.matchMedia("(prefers-reduced-motion: reduce)").matches) {
    let ticking = false;
    window.addEventListener("scroll", () => {
      if (ticking) return;
      ticking = true;
      requestAnimationFrame(() => {
        const y = Math.min(window.scrollY, 520);
        heroStage.style.transform = `translateY(${(y * 0.08).toFixed(1)}px)`;
        ticking = false;
      });
    }, { passive: true });
  }

  // 8. Live GitHub Release Sync (gracefully falls back to v2.5.0 offline)
  fetch("https://api.github.com/repos/wispway/wisp/releases/latest", { headers: { Accept: "application/vnd.github+json" } })
    .then((r) => (r.ok ? r.json() : null))
    .then((rel) => {
      if (!rel || !rel.tag_name) return;
      const tag = rel.tag_name.startsWith("v") ? rel.tag_name : `v${rel.tag_name}`;
      const heroTag = document.getElementById("heroVersionTag");
      const dlHeading = document.getElementById("dlVersionHeading");
      if (heroTag) heroTag.textContent = tag;
      if (dlHeading) dlHeading.textContent = tag;
      const assets = Array.isArray(rel.assets) ? rel.assets : [];
      const findUrl = (pred) => assets.find((a) => pred((a.name || "").toLowerCase()))?.browser_download_url;
      const msi = findUrl((n) => n.endsWith(".msi"));
      const zip = findUrl((n) => n.includes("windows") && n.endsWith(".zip"));
      const apk = findUrl((n) => /(?:^|[-_.])(?:arm64(?:-v8a)?|aarch64)\.apk$/.test(n) && !n.includes("debug"));
      const sha = findUrl((n) => /^sha256sums(?:\.txt)?$/.test(n));
      if (msi) document.getElementById("winMsiLink")?.setAttribute("href", msi);
      if (zip) document.getElementById("winZipLink")?.setAttribute("href", zip);
      if (apk) document.getElementById("androidApkLink")?.setAttribute("href", apk);
      if (sha) document.getElementById("shaSumsLink")?.setAttribute("href", sha);
    })
    .catch(() => {});
})();
