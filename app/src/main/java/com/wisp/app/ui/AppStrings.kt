package com.wisp.app.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import com.wisp.app.data.AppSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.policy.Scheme
import java.util.Locale

/**
 * Lightweight process-wide mirror of the active app language for non-Composable formatters,
 * status helpers, notifications, and toast strings. Composables should still read
 * [LocalAppStrings.current] so language changes trigger immediate recomposition.
 */
object AppLang {
    @Volatile
    var isEnglish: Boolean = false

    fun tr(zh: String, en: String): String = if (isEnglish) en else zh

    fun schemeLabel(scheme: String, en: Boolean = isEnglish): String = when (Scheme.normalize(scheme)) {
        Scheme.SMART -> if (en) "Smart" else "智能分流"
        Scheme.ORIGINAL -> if (en) "Profile" else "原配置"
        Scheme.PROXY_ONLY -> if (en) "Rule Only" else "仅指定"
        else -> Scheme.label(scheme)
    }

    fun proxyModeLabel(mode: ProxyMode, en: Boolean = isEnglish): String = when (mode) {
        ProxyMode.RULE -> if (en) "Smart" else "智能分流"
        ProxyMode.GLOBAL -> if (en) "Global" else "全局"
        ProxyMode.DIRECT -> if (en) "Direct" else "直连"
    }

    fun accentLabel(key: String, en: Boolean = isEnglish): String = if (en) {
        when (key) {
            AppSettings.ACCENT_CYAN -> "Cyan"
            AppSettings.ACCENT_SLATE -> "Slate"
            AppSettings.ACCENT_AMBER -> "Amber"
            else -> "Cobalt"
        }
    } else {
        AppSettings.ACCENT_THEMES.firstOrNull { it.first == key }?.second ?: "钴蓝"
    }
}

@Immutable
data class AppStrings(
    val isEnglish: Boolean,
    val navOverview: String,
    val navProxies: String,
    val navRules: String,
    val navActivity: String,
    val settingsTitle: String,
    val networkControl: String,
    val networkRuntime: String,
    val networkScenes: String,
    val appearanceAndLayout: String,
    val languageLabel: String,
    val languageSystem: String,
    val languageZh: String,
    val languageEn: String,
    val aboutTitle: String,
    val brandTagline: String,
    val checkUpdate: String,
    val checking: String,
    val upToDate: String,
    val newVersionPrefix: String,
    val openSourceLicense: String,
    val openSourceRepo: String,
    val welcomeBack: String,
    val createAccount: String,
    val whatsNewTitle: String,
    val skipForNow: String,
    val continueUsing: String,
    val signInAction: String,
    val noAccountPrompt: String,
    val noAccountAction: String,
    val hasAccountPrompt: String,
    val hasAccountAction: String,
    val orContinueWith: String,
    val quickStartTitle: String,
    val quickStartPlaceholder: String,
    val pasteFromClipboard: String,
    val importAndStart: String,
    val signInToSyncPrompt: String,
    val signInToSyncAction: String,
    val backToImport: String,
    val modeRule: String,
    val modeGlobal: String,
    val modeDirect: String,
    val whatsNewHighlights: List<Pair<String, String>>,
) {
    fun tr(zh: String, en: String): String = if (isEnglish) en else zh
    val whatsNewItems: List<String> get() = whatsNewHighlights.map { it.first }
    fun languageValueLabel(setting: String): String = when (setting.lowercase(Locale.US)) {
        AppSettings.LANG_ZH -> languageZh
        AppSettings.LANG_EN -> languageEn
        else -> languageSystem
    }
}

val ZhAppStrings = AppStrings(
    isEnglish = false,
    navOverview = "概览",
    navProxies = "代理",
    navRules = "分流",
    navActivity = "活动",
    settingsTitle = "设置",
    networkControl = "网络与控制",
    networkRuntime = "网络与运行",
    networkScenes = "网络场景",
    appearanceAndLayout = "外观与布局",
    languageLabel = "语言",
    languageSystem = "跟随系统",
    languageZh = "简体中文",
    languageEn = "English",
    aboutTitle = "关于",
    brandTagline = "轻盈、克制的多端网络引擎",
    checkUpdate = "检查更新",
    checking = "检查中",
    upToDate = "已是最新",
    newVersionPrefix = "有新版本 v",
    openSourceLicense = "开源许可",
    openSourceRepo = "开源仓库",
    welcomeBack = "欢迎回来",
    createAccount = "创建账号",
    whatsNewTitle = "更新内容",
    skipForNow = "稍后再说",
    continueUsing = "继续使用",
    signInAction = "登录",
    noAccountPrompt = "还没有账号？",
    noAccountAction = "创建账号",
    hasAccountPrompt = "已有账号？",
    hasAccountAction = "返回登录",
    orContinueWith = "或使用以下方式继续",
    quickStartTitle = "开始使用",
    quickStartPlaceholder = "粘贴订阅链接、节点链接或配置内容",
    pasteFromClipboard = "从剪贴板粘贴",
    importAndStart = "导入并开始",
    signInToSyncPrompt = "已有云同步账号？",
    signInToSyncAction = "登录同步",
    backToImport = "返回导入订阅",
    modeRule = "智能分流",
    modeGlobal = "全局",
    modeDirect = "直连",
    whatsNewHighlights = listOf(
        "Android 全主界面中英双语打通" to "统一语言状态与格式化器，修复概览、代理、分流、活动、订阅、账号、设置、通知栏与快捷磁贴在英文模式下的中文残留",
        "Android 布局精修与概览一键专家开关" to "修复设置卡片边距缩进、规则图标对齐、4 分段窄屏截断与大字体裁切；概览顶栏新增与桌面一致的精密芯片专家开关",
        "双端收藏节点云同步与便携保留" to "Android 端节点星标正式接入云同步与离线加密备份，未安装同订阅的桌面收藏自动保留并在后续导入时恢复，仅同步收藏不重启 VPN",
        "专家编译配置检视与订阅兼容说明" to "专家模式诊断页新增实时 sing-box.json 检视、关键词筛选与一键复制；订阅详情支持展开查看兼容转换说明",
    ),
)

val EnAppStrings = AppStrings(
    isEnglish = true,
    navOverview = "Overview",
    navProxies = "Proxies",
    navRules = "Rules",
    navActivity = "Activity",
    settingsTitle = "Settings",
    networkControl = "Network & Control",
    networkRuntime = "Network & Runtime",
    networkScenes = "Network Scenes",
    appearanceAndLayout = "Appearance & Layout",
    languageLabel = "Language",
    languageSystem = "Follow System",
    languageZh = "简体中文",
    languageEn = "English",
    aboutTitle = "About",
    brandTagline = "A light, restrained multi-platform network engine",
    checkUpdate = "Check Updates",
    checking = "Checking",
    upToDate = "Up to date",
    newVersionPrefix = "New v",
    openSourceLicense = "License",
    openSourceRepo = "GitHub Repository",
    welcomeBack = "Welcome back",
    createAccount = "Create account",
    whatsNewTitle = "What's New",
    skipForNow = "Later",
    continueUsing = "Continue",
    signInAction = "Sign in",
    noAccountPrompt = "New to Wisp?",
    noAccountAction = "Create account",
    hasAccountPrompt = "Already have an account?",
    hasAccountAction = "Sign in",
    orContinueWith = "Or continue with",
    quickStartTitle = "Get started",
    quickStartPlaceholder = "Paste a subscription URL, node link, or config",
    pasteFromClipboard = "Paste from clipboard",
    importAndStart = "Import & Start",
    signInToSyncPrompt = "Have a cloud sync account?",
    signInToSyncAction = "Sign in",
    backToImport = "Back to import",
    modeRule = "Smart",
    modeGlobal = "Global",
    modeDirect = "Direct",
    whatsNewHighlights = listOf(
        "Android Bilingual UI & Live Switching" to "Unified language state and formatters across Overview, Proxies, Rules, Activity, Profiles, Account, Settings, notifications, and Quick Tile",
        "Layout Polish & Overview Expert Toggle" to "Fixed card margins, row alignment, 4-tab segment spacing, and font scaling; added the precision-core Expert toggle to the Overview bar",
        "Android Starred Nodes Cloud Sync" to "Starred nodes now sync across Android, Desktop, and encrypted backups—preserving PC-only stars and skipping unnecessary VPN restarts",
        "Compiled Config Inspector & Import Notes" to "Inspect live compiled sing-box.json in Expert Diagnostics with fast filtering and copy, plus expandable compatibility notes in Profile Details",
    ),
)

fun resolveAppLanguage(setting: String?, defaultLocale: Locale = Locale.getDefault()): String =
    when (setting?.lowercase(Locale.US)) {
        AppSettings.LANG_ZH -> AppSettings.LANG_ZH
        AppSettings.LANG_EN -> AppSettings.LANG_EN
        else -> if (defaultLocale.language.equals("zh", ignoreCase = true)) AppSettings.LANG_ZH else AppSettings.LANG_EN
    }

fun appStringsFor(setting: String?, defaultLocale: Locale = Locale.getDefault()): AppStrings {
    val en = resolveAppLanguage(setting, defaultLocale) == AppSettings.LANG_EN
    AppLang.isEnglish = en
    return if (en) EnAppStrings else ZhAppStrings
}

val LocalAppStrings = staticCompositionLocalOf { ZhAppStrings }
