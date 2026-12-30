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
        "Shadowsocks 2022 全面兼容" to "完整支持 2022-blake3 系列单用户与多用户 EIH 密钥解析、校验与分享链接互通",
        "独立单节点探测内核增强" to "共享核心新增安全隔离的单节点探测编译能力，严格校验前置链路与凭据边界",
        "跨端核心体验同步演进" to "与 Windows 桌面端 v2.10.0 共享最新协议校验与路由编译增强",
        "稳定性与边界安全加固" to "完成新一轮独立代码审计与回归测试验证",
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
        "Full Shadowsocks 2022 Support" to "Supports 2022-blake3 single and multi-user EIH keys, validation, and SIP022 links",
        "Isolated Probe Compiler Hardening" to "Enhanced single-node probe compilation with strict credential and relay checks",
        "Unified Core Parity" to "Aligned core protocol validation and routing behavior with Windows v2.10.0",
        "Independent Audit & Reliability" to "Hardened edge cases backed by automated regression tests",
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
