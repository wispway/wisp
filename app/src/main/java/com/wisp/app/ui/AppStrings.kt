package com.wisp.app.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import com.wisp.app.data.AppSettings
import java.util.Locale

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
        "导入优先首启体验升级" to "首次启动直达订阅与链接导入，支持剪贴板一键粘贴，云账号随时自愿登录同步",
        "默认极简 + 一键专家模式分层" to "设置新增专家模式开关，默认隐藏高频之外的复杂内核与网络场景项，按需一键解锁",
        "双端心智与底层能力全面对齐" to "与 Windows v3.0 统一智能分流/全局/直连命名、双语体系及核心编译内核参数增强",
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
        "Import-First First Launch" to "Start directly with subscription or share-link import and one-tap clipboard paste; cloud sign-in stays optional",
        "Clean Default UI + Expert Mode" to "Toggle Expert Mode in Settings to reveal kernel tuning, network scenes, proxy chains, and composite rules",
        "Cross-Platform v3.0 Alignment" to "Unified Smart/Global/Direct naming, localization, and core compiler tuning with Windows Desktop v3.0",
    ),
)

fun resolveAppLanguage(setting: String?, defaultLocale: Locale = Locale.getDefault()): String =
    when (setting?.lowercase(Locale.US)) {
        AppSettings.LANG_ZH -> AppSettings.LANG_ZH
        AppSettings.LANG_EN -> AppSettings.LANG_EN
        else -> if (defaultLocale.language.equals("zh", ignoreCase = true)) AppSettings.LANG_ZH else AppSettings.LANG_EN
    }

fun appStringsFor(setting: String?, defaultLocale: Locale = Locale.getDefault()): AppStrings =
    if (resolveAppLanguage(setting, defaultLocale) == AppSettings.LANG_EN) EnAppStrings else ZhAppStrings

val LocalAppStrings = staticCompositionLocalOf { ZhAppStrings }
