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
    val whatsNewHighlights: List<Pair<String, String>>,
) {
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
    whatsNewHighlights = listOf(
        "离线头像缓存与秒开展示" to "真实账号头像持久化缓存，离线冷启动即时呈现",
        "第三方账号密码管理" to "查看已绑定登录方式，支持为第三方账号直接设置登录密码",
        "云端一键同步版本源" to "服务端支持同步最新发行版信息，双端检查更新更及时",
        "跨端云同步体验打磨" to "全面对齐 Windows 与 Android 账号信息与同步状态",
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
    whatsNewHighlights = listOf(
        "Offline Avatar Cache" to "Profile photos persist locally for instant offline launch display",
        "OAuth Password Management" to "Inspect linked providers and set a standalone login password",
        "Faster Cloud Release Feeds" to "Server syncs GitHub releases automatically for fresher update checks",
        "Cross-Platform Account Polish" to "Aligned account status and profile syncing across Android & Windows",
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
