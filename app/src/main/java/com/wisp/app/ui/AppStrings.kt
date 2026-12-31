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
        "标准 / 专家模式一键切换与平滑动效" to "设置顶部常驻标准/专家模式分段切换，代理与规则页未开启时提供快捷解锁入口，面板展开丝滑过渡",
        "跨端收藏节点云同步对齐" to "云同步协议与服务端全面支持收藏节点跨设备安全同步与快照回滚保护",
        "全面海外英文界面覆盖" to "双端核心页面、导航、分流与设置全面补齐地道英文文案，中英切换无缝一致",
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
        "One-Tap Standard / Expert Switching" to "Switch between Standard and Expert Mode at the top of Settings with smooth reveal animations and quick prompts",
        "Cross-Device Starred Node Sync" to "Cloud sync and server snapshots now seamlessly preserve starred nodes across Desktop and Android",
        "Complete Overseas English Localization" to "Polished idiomatic English copy across top-level tabs, routing, profiles, activity, and settings",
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
