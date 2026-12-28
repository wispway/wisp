(() => {
  const I18N = {
    zh: {
      "lang.system": "跟随系统",
      "os.file": "文件",
      "os.edit": "编辑",
      "os.view": "视图",
      "os.window": "窗口",
      "nav.hero": "概览",
      "nav.engine": "核心",
      "nav.protocols": "协议",
      "nav.capabilities": "能力",
      "nav.download": "下载",
      "hero.titleLine1": "轻盈克制的多端",
      "hero.titleLine2": "网络引擎",
      "hero.sub": "以原生手感贯穿桌面与移动，让每一次连接都清晰从容。",
      "hero.ctaWindows": "下载 Windows 版",
      "hero.ctaAndroid": "下载 Android 版",
      "stage.running": "运行中",
      "stage.ready": "已就绪",
      "mock.nodes": "28 节点",
      "mock.overview": "概览",
      "mock.proxies": "代理",
      "mock.rules": "分流",
      "mock.activity": "活动",
      "mock.sysProxy": "系统代理",
      "mock.connectivity": "连通性测试",
      "mock.session": "会话用量",
      "mock.proxyShare": "近期代理 68%",
      "mock.quota": "当前配置",
      "mock.quotaSub": "剩余 24 天",
      "mock.rule": "智能",
      "mock.global": "全局",
      "mock.direct": "直连",
      "mock.down": "下载",
      "mock.up": "上传",
      "mock.today": "今日用量",
      "engine.lead": "规则编译与流量调度统一于同一内核，桌面与移动行为始终如一。",
      "engine.p1.t": "确定性编译",
      "engine.p1.d": "同一份规则在双端编译出完全一致的路由路径，彻底告别跨平台行为偏差。",
      "engine.p2.t": "本地端到端加密",
      "engine.p2.d": "敏感配置仅在设备本地加密处理，密钥始终由你掌控，从不离开终端。",
      "engine.p3.t": "全链路可观测",
      "engine.p3.d": "从实时 DNS 解析到应用级流量分布，每一条连接状态皆清晰可见。",
      "proto.title": "主流现代协议，原生全覆盖",
      "proto.desc": "无需插件拼接，直接导入常见订阅与节点链接，开箱即稳。",
      "deck.title": "用它能做什么",
      "deck.i1.t": "按进程与域名一键精准分流",
      "deck.i1.d": "在活动视图中直观识别真实应用，点击即可为单个进程或域名指定直连或代理出口。",
      "deck.i2.t": "零知识端到端加密配置库",
      "deck.i2.d": "订阅与节点信息在本地完成加密后再同步，口令不落盘，确保隐私只属于你。",
      "deck.i3.t": "DNS 实时观测与应用流量排行",
      "deck.i3.d": "内置实时解析记录与按应用汇总的流量分布，异常连接与高占用进程一眼定位。",
      "deck.i4.t": "为桌面效率准备的顺手工具",
      "deck.i4.d": "一键复制终端代理命令、查看订阅剩余额度、一键提权开启 TUN 虚拟网卡。",
      "deck.i5.t": "多语言原生自适应",
      "deck.i5.d": "自动匹配系统语言，亦可在设置内随时切换简体中文与 English，无需重启。",
      "deck.c1.head": "实时进程分流",
      "deck.c2.head": "零知识加密配置库",
      "deck.c3.head": "应用流量排行",
      "deck.c4.head": "终端代理命令",
      "deck.c5.head": "语言偏好",
      "deck.actProcDirect": "进程直连",
      "deck.actProcProxy": "进程代理",
      "deck.actHostProxy": "域名代理",
      "dl.heading": "开始使用 Wisp",
      "dl.meta": "选择适合你设备的版本，即刻开启清晰、稳定的网络体验。",
      "dl.historyReleases": "查看历史版本 ›",
      "dl.serverTab": "自建部署",
      "dl.winSetupTitle": "标准安装版",
      "dl.winSetupSub": "Windows 10 / 11 64 位多语言安装程序，推荐日常使用",
      "dl.winZipTitle": "绿色便携版",
      "dl.winZipSub": "Windows 64 位压缩包，解压即可运行",
      "dl.androidTitle": "Android 安装包",
      "dl.androidSub": "适用于 Android 8.0 及以上 arm64 设备",
      "dl.copy": "复制",
      "dl.copied": "已复制",
      "footer.releases": "历史版本",
      "footer.issues": "反馈问题",
    },
    en: {
      "lang.system": "Follow System",
      "os.file": "File",
      "os.edit": "Edit",
      "os.view": "View",
      "os.window": "Window",
      "nav.hero": "Overview",
      "nav.engine": "Core",
      "nav.protocols": "Protocols",
      "nav.capabilities": "Features",
      "nav.download": "Download",
      "hero.titleLine1": "A light, restrained",
      "hero.titleLine2": "Network Engine",
      "hero.sub": "Native craft across desktop and mobile, bringing calm clarity to every connection.",
      "hero.ctaWindows": "Download for Windows",
      "hero.ctaAndroid": "Download for Android",
      "stage.running": "Running",
      "stage.ready": "Ready",
      "mock.nodes": "28 nodes",
      "mock.overview": "Overview",
      "mock.proxies": "Proxies",
      "mock.rules": "Rules",
      "mock.activity": "Activity",
      "mock.sysProxy": "System Proxy",
      "mock.connectivity": "Connectivity",
      "mock.session": "Session",
      "mock.proxyShare": "68% Proxied",
      "mock.quota": "Profile",
      "mock.quotaSub": "24d left",
      "mock.rule": "Rule",
      "mock.global": "Global",
      "mock.direct": "Direct",
      "mock.down": "Down",
      "mock.up": "Up",
      "mock.today": "Today",
      "engine.lead": "Rule compilation and traffic dispatch share one deterministic core across desktop and mobile.",
      "engine.p1.t": "Deterministic Compilation",
      "engine.p1.d": "One rule model compiles identical routing behavior across both platforms with zero drift.",
      "engine.p2.t": "Local End-to-End Encryption",
      "engine.p2.d": "Sensitive profiles are encrypted strictly on-device. Your keys never leave your hardware.",
      "engine.p3.t": "Full-Path Visibility",
      "engine.p3.d": "From live DNS lookups to per-app bandwidth rankings, every connection stays transparent.",
      "proto.title": "Modern protocols built in",
      "proto.desc": "Import subscriptions or share links directly without extra plugins.",
      "deck.title": "What Wisp does for you",
      "deck.i1.t": "One-click per-process and domain routing",
      "deck.i1.d": "Identify real apps in Activity and assign any process or host to Direct or Proxy immediately.",
      "deck.i2.t": "Zero-knowledge encrypted vault",
      "deck.i2.d": "Subscriptions and credentials are encrypted locally before syncing. Passphrases never touch disk.",
      "deck.i3.t": "Live DNS logs and app traffic ranking",
      "deck.i3.d": "Inspect DNS lookups alongside per-app bandwidth totals to pinpoint traffic fast.",
      "deck.i4.t": "Desktop tools that stay out of your way",
      "deck.i4.d": "Copy terminal proxy commands in one click, track subscription quotas, and elevate TUN smoothly.",
      "deck.i5.t": "Adaptive multi-language",
      "deck.i5.d": "Matches your system language automatically or switches instantly between Chinese and English.",
      "deck.c1.head": "Live Process Routing",
      "deck.c2.head": "Zero-Knowledge Vault",
      "deck.c3.head": "Top App Traffic",
      "deck.c4.head": "Terminal Proxy Commands",
      "deck.c5.head": "Language",
      "deck.actProcDirect": "Process Direct",
      "deck.actProcProxy": "Process Proxy",
      "deck.actHostProxy": "Domain Proxy",
      "dl.heading": "Get started with Wisp",
      "dl.meta": "Choose the build for your device and start right away.",
      "dl.historyReleases": "Release history ›",
      "dl.serverTab": "Self-Hosted",
      "dl.winSetupTitle": "Windows Installer",
      "dl.winSetupSub": "Multi-language 64-bit setup for Windows 10 / 11",
      "dl.winZipTitle": "Portable Archive",
      "dl.winZipSub": "Windows 64-bit ZIP package, extract and run",
      "dl.androidTitle": "Android Package",
      "dl.androidSub": "For Android 8.0 and newer arm64 devices",
      "dl.copy": "Copy",
      "dl.copied": "Copied",
      "footer.releases": "Releases",
      "footer.issues": "Issues",
    },
  };

  const root = document.documentElement;
  const pageContent = document.getElementById("pageContent");
  const isAndroidVisitor = /android/i.test(navigator.userAgent);

  function prefGet(k) { try { return localStorage.getItem(k); } catch { return null; } }
  function prefSet(k, v) { try { localStorage.setItem(k, v); } catch { /* ignore */ } }

  const urlMotion = new URLSearchParams(window.location.search).get("motion");
  root.dataset.motion = urlMotion === "off" || typeof IntersectionObserver !== "function" ? "off" : "on";

  // 1. Scalloped 10-lobe bloom path for desktop & Android seals
  function buildBloom(cx, cy, rBase, amp, lobes) {
    const pts = [];
    for (let i = 0; i <= 120; i++) {
      const a = (i / 120) * Math.PI * 2;
      const r = rBase + Math.cos(a * lobes) * amp;
      pts.push(`${i === 0 ? "M" : "L"}${(cx + Math.cos(a) * r).toFixed(2)} ${(cy + Math.sin(a) * r).toFixed(2)}`);
    }
    return pts.join(" ") + " Z";
  }
  const bloomD = buildBloom(50, 50, 41, 4.3, 10);
  document.querySelectorAll(".bloom-shape").forEach((p) => p.setAttribute("d", bloomD));

  // 2. Smooth Circular Ripple Theme Transition (View Transitions API with graceful fallback)
  const systemDark = window.matchMedia("(prefers-color-scheme: dark)").matches;
  const themePref = prefGet("wisp_site_theme");
  root.dataset.theme = ["dark", "light"].includes(themePref) ? themePref : (systemDark ? "dark" : "light");

  const themeBtn = document.getElementById("themeToggle");
  themeBtn?.addEventListener("click", () => {
    const next = root.dataset.theme === "dark" ? "light" : "dark";
    const apply = () => {
      root.dataset.theme = next;
      prefSet("wisp_site_theme", next);
    };
    if (!document.startViewTransition || root.dataset.motion === "off") {
      apply();
      return;
    }
    const rect = themeBtn.getBoundingClientRect();
    const x = rect.left + rect.width / 2;
    const y = rect.top + rect.height / 2;
    const endRadius = Math.hypot(Math.max(x, window.innerWidth - x), Math.max(y, window.innerHeight - y));
    const transition = document.startViewTransition(apply);
    transition.ready.then(() => {
      document.documentElement.animate(
        { clipPath: [`circle(0px at ${x}px ${y}px)`, `circle(${endRadius}px at ${x}px ${y}px)`] },
        { duration: 520, easing: "cubic-bezier(0.22, 1, 0.36, 1)", pseudoElement: "::view-transition-new(root)" }
      );
    }).catch(() => {});
  });

  // 3. Inline language rail and page transition
  function resolveLang(p) {
    if (p === "zh" || p === "en") return p;
    return (navigator.language || "zh").toLowerCase().startsWith("zh") ? "zh" : "en";
  }
  let langPref = prefGet("wisp_site_lang");
  if (!["zh", "en"].includes(langPref)) langPref = "system";
  let runningDemo = true;

  function applyLangImmediate() {
    const eff = resolveLang(langPref);
    const dict = I18N[eff] || I18N.zh;
    root.lang = eff === "en" ? "en" : "zh-CN";
    document.title = eff === "en" ? "Wisp — A light, restrained network engine" : "Wisp — 轻盈克制的多端网络引擎";
    document.querySelectorAll("[data-i18n]").forEach((el) => {
      const key = el.getAttribute("data-i18n");
      if (key && dict[key]) el.textContent = dict[key];
    });
    const cta = document.getElementById("heroCtaLabel");
    if (cta) cta.textContent = dict[isAndroidVisitor ? "hero.ctaAndroid" : "hero.ctaWindows"];
    const statusText = dict[runningDemo ? "stage.running" : "stage.ready"];
    const dl = document.getElementById("deskStatusLabel");
    const pl = document.getElementById("phoneStatusLabel");
    if (dl) dl.textContent = statusText;
    if (pl) pl.textContent = statusText;
    document.querySelectorAll(".lang-opt").forEach((b) => {
      const selected = b.dataset.lang === langPref;
      b.classList.toggle("active", selected);
      b.setAttribute("aria-pressed", String(selected));
    });
    positionDlThumb();
  }

  const langWrap = document.getElementById("langMenuWrap");
  const langBtn = document.getElementById("langMenuBtn");
  function setLangMenu(open) {
    langWrap?.classList.toggle("open", open);
    langBtn?.setAttribute("aria-expanded", String(open));
  }
  langBtn?.addEventListener("click", (e) => { e.stopPropagation(); setLangMenu(!langWrap?.classList.contains("open")); });
  document.addEventListener("click", () => setLangMenu(false));
  langWrap?.addEventListener("focusout", (e) => {
    if (e.relatedTarget && !langWrap.contains(e.relatedTarget)) setLangMenu(false);
  });
  document.addEventListener("keydown", (e) => {
    if (e.key === "Escape" && langWrap?.classList.contains("open")) {
      setLangMenu(false);
      langBtn.focus();
    }
  });

  document.querySelectorAll(".lang-opt").forEach((opt) => {
    opt.addEventListener("click", (e) => {
      e.stopPropagation();
      const next = opt.dataset.lang || "system";
      setLangMenu(false);
      langBtn.focus();
      if (next === langPref) return;
      langPref = next;
      prefSet("wisp_site_lang", langPref);
      if (pageContent && root.dataset.motion === "on") {
        pageContent.classList.add("is-switching-lang");
        setTimeout(() => { applyLangImmediate(); pageContent.classList.remove("is-switching-lang"); }, 160);
      } else {
        applyLangImmediate();
      }
    });
  });

  // 4. Interactive Dual-Device Sync
  function setRunningState(on) {
    runningDemo = on;
    ["syncBloomDesktop", "syncBloomPhone"].forEach((id) => {
      const btn = document.getElementById(id);
      btn?.classList.toggle("is-running", on);
      btn?.setAttribute("aria-pressed", String(on));
    });
    document.getElementById("deskRates")?.classList.toggle("is-idle", !on);
    document.getElementById("phoneRates")?.classList.toggle("is-idle", !on);
    const dDot = document.getElementById("deskStatusDot");
    const pDot = document.getElementById("phoneStatusDot");
    if (dDot) dDot.style.background = on ? "#10b981" : "#94a3b8";
    if (pDot) pDot.style.background = on ? "#34d399" : "#64748b";
    applyLangImmediate();
  }
  document.getElementById("syncBloomDesktop")?.addEventListener("click", () => setRunningState(!runningDemo));
  document.getElementById("syncBloomPhone")?.addEventListener("click", () => setRunningState(!runningDemo));

  function setModeIdx(idx) {
    const pct = `translateX(${idx * 100}%)`;
    const dt = document.getElementById("deskModeThumb");
    const pt = document.getElementById("phoneModeThumb");
    if (dt) dt.style.transform = pct;
    if (pt) pt.style.transform = pct;
    document.querySelectorAll(".d-mode-btn, .a-mode-btn").forEach((b) => {
      b.classList.toggle("active", Number(b.dataset.mode) === idx);
    });
  }
  document.querySelectorAll(".d-mode-btn, .a-mode-btn").forEach((b) => {
    b.addEventListener("click", () => setModeIdx(Number(b.dataset.mode) || 0));
  });

  ["deskSysProxy", "deskTun"].forEach((id) => {
    document.getElementById(id)?.addEventListener("click", (e) => {
      const btn = e.currentTarget;
      const next = !btn.classList.contains("is-on");
      btn.classList.toggle("is-on", next);
      btn.setAttribute("aria-pressed", String(next));
    });
  });

  document.querySelectorAll(".d-nav-item").forEach((btn) => {
    btn.addEventListener("click", () => {
      document.querySelectorAll(".d-nav-item").forEach((b) => b.classList.toggle("active", b === btn));
      const title = document.getElementById("desktopPageTitle");
      if (title) {
        title.setAttribute("data-i18n", btn.getAttribute("data-i18n"));
        title.textContent = btn.textContent;
      }
    });
  });

  setInterval(() => {
    if (!runningDemo || root.dataset.motion === "off") return;
    const down = (1.8 + Math.random() * 1.9).toFixed(1);
    const up = String(Math.round(130 + Math.random() * 120));
    ["deskDown", "phoneDown"].forEach((id) => { const el = document.getElementById(id); if (el) el.textContent = down; });
    ["deskUp", "phoneUp"].forEach((id) => { const el = document.getElementById(id); if (el) el.textContent = up; });
  }, 1700);

  // 5. Interactive 3D Glass Card Deck
  const deckItems = Array.from(document.querySelectorAll(".deck-item"));
  const stackCards = Array.from(document.querySelectorAll(".stack-card"));
  function activateDeck(idx) {
    const n = stackCards.length;
    deckItems.forEach((it, i) => it.classList.toggle("active", i === idx));
    stackCards.forEach((card, i) => {
      card.classList.remove("active", "prev", "next");
      if (i === idx) card.classList.add("active");
      else if (i === (idx + 1) % n) card.classList.add("next");
      else if (i === (idx - 1 + n) % n) card.classList.add("prev");
    });
  }
  deckItems.forEach((it, idx) => it.addEventListener("click", () => activateDeck(idx)));
  activateDeck(0);

  // 6. Download Spring-Sliding Tabs & Copy
  const dlTabs = Array.from(document.querySelectorAll(".dl-tab"));
  const dlThumb = document.getElementById("dlTabThumb");

  function positionDlThumb() {
    const active = dlTabs.find((t) => t.classList.contains("active")) || dlTabs[0];
    if (!active || !dlThumb) return;
    dlThumb.style.width = `${active.offsetWidth}px`;
    dlThumb.style.transform = `translateX(${active.offsetLeft - 4}px)`;
  }

  function selectDlOs(os) {
    dlTabs.forEach((t) => t.classList.toggle("active", t.dataset.os === os));
    document.getElementById("panelWindows")?.classList.toggle("active", os === "windows");
    document.getElementById("panelAndroid")?.classList.toggle("active", os === "android");
    document.getElementById("panelServer")?.classList.toggle("active", os === "server");
    positionDlThumb();
  }
  dlTabs.forEach((t) => t.addEventListener("click", () => selectDlOs(t.dataset.os || "windows")));
  const visitorOs = isAndroidVisitor ? "android" : "windows";
  selectDlOs(visitorOs);
  document.getElementById("heroPrimaryCta")?.addEventListener("click", () => selectDlOs(visitorOs));
  window.addEventListener("resize", positionDlThumb, { passive: true });

  const copyBtn = document.getElementById("copyDockerBtn");
  copyBtn?.addEventListener("click", async () => {
    const cmd = document.getElementById("dockerCmd")?.textContent || "";
    try {
      await navigator.clipboard.writeText(cmd);
      copyBtn.textContent = I18N[resolveLang(langPref)]["dl.copied"];
      setTimeout(() => { copyBtn.textContent = I18N[resolveLang(langPref)]["dl.copy"]; }, 1800);
    } catch { /* ignore */ }
  });

  applyLangImmediate();
  requestAnimationFrame(positionDlThumb);

  // 7. Scroll-Reveal & Active Ruler
  if (root.dataset.motion === "on") {
    const revealObserver = new IntersectionObserver((entries) => {
      entries.forEach((e) => {
        if (e.isIntersecting) {
          e.target.classList.add("is-visible");
          revealObserver.unobserve(e.target);
        }
      });
    }, { rootMargin: "0px 0px -48px 0px" });
    document.querySelectorAll(".reveal").forEach((el) => revealObserver.observe(el));
  }

  // Intersection entries only describe changes. Pick the current section from all
  // positions so scrolling up, tall sections and the shorter final band work too.
  const rulerItems = Array.from(document.querySelectorAll(".ruler-item"));
  const sections = rulerItems.map((item) => document.getElementById(item.dataset.target));
  const wordmark = document.getElementById("giantWordmark");
  let ticking = false;
  function updateScroll() {
    ticking = false;
    let active = 0;
    sections.forEach((section, i) => {
      if (section && section.getBoundingClientRect().top <= window.innerHeight * 0.35) active = i;
    });
    if (window.scrollY + window.innerHeight >= root.scrollHeight - 1) active = sections.length - 1;
    rulerItems.forEach((item, i) => item.classList.toggle("active", i === active));
    if (wordmark && root.dataset.motion === "on") {
      wordmark.style.transform = `translateY(${(Math.min(window.scrollY, 500) * 0.10).toFixed(1)}px)`;
    }
  }
  function scheduleScroll() {
    if (ticking) return;
    ticking = true;
    requestAnimationFrame(updateScroll);
  }
  window.addEventListener("scroll", scheduleScroll, { passive: true });
  window.addEventListener("resize", scheduleScroll, { passive: true });
  scheduleScroll();

  // 8. Silent GitHub Release Asset Sync
  fetch("https://api.github.com/repos/wispway/wisp/releases/latest", { headers: { Accept: "application/vnd.github+json" } })
    .then((r) => (r.ok ? r.json() : null))
    .then((rel) => {
      if (!rel) return;
      const assets = Array.isArray(rel.assets) ? rel.assets : [];
      const findUrl = (pred) => {
        for (const asset of assets) {
          if (typeof asset?.name !== "string" || !pred(asset.name.toLowerCase())) continue;
          try {
            const url = new URL(asset.browser_download_url);
            if (url.protocol === "https:" && !url.username && !url.password) return url.href;
          } catch { /* Keep looking; preserve the release page fallback. */ }
        }
      };
      const setup = findUrl((n) => n.startsWith("wisp-") && n.endsWith("-windows-x64-setup.exe"));
      const zip = findUrl((n) => n.startsWith("wisp-") && n.endsWith("-windows-x64-portable.zip"));
      const apk = findUrl((n) => n.startsWith("wisp-") && /(?:^|[-_.])(?:arm64(?:-v8a)?|aarch64)\.apk$/.test(n) && !n.includes("debug"));
      if (setup) document.getElementById("winSetupLink")?.setAttribute("href", setup);
      if (zip) document.getElementById("winZipLink")?.setAttribute("href", zip);
      if (apk) document.getElementById("androidApkLink")?.setAttribute("href", apk);
    })
    .catch(() => {});
})();
