package com.wisp.core.parse

import com.wisp.core.model.Codes
import com.wisp.core.model.ParseOutcome
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.ProfileSource
import com.wisp.core.model.SourceKind

/**
 * Entry point: detect the input format and dispatch to the matching importer.
 */
object ProfileParser {

    enum class Format { WISP_JSON, CLASH_YAML, SHARE_LINKS }

    fun detect(text: String): Format {
        val trimmed = text.trim().removePrefix("\uFEFF").trimStart()
        if (trimmed.startsWith("{")) return Format.WISP_JSON
        val lines = trimmed.lineSequence().map { it.trim() }
        val yamlSignals = setOf("proxies:", "proxy-groups:", "rules:", "proxy-providers:", "rule-providers:")
        if (lines.any { line -> yamlSignals.any { line.startsWith(it) } }) return Format.CLASH_YAML
        return Format.SHARE_LINKS
    }

    fun isLikelyClash(text: String): Boolean = detect(text) == Format.CLASH_YAML

    fun parse(
        text: String,
        profileId: String,
        name: String,
        updatedAt: String,
        sourceUrl: String? = null,
        externalProviders: Map<String, String> = emptyMap(),
    ): ParseOutcome {
        if (text.isBlank()) {
            return ParseOutcome.fail(
                listOf(Diagnostic(Codes.E_IMPORT_001, "input", "输入内容为空", Diagnostic.SEV_ERROR)),
            )
        }
        val input = text.trim().removePrefix("\uFEFF").trimStart()
        return when (detect(input)) {
            Format.WISP_JSON -> WispJsonImporter.parse(
                input, ImportContext(profileId, name, updatedAt, ProfileSource(SourceKind.WISP, null)),
            )
            Format.CLASH_YAML -> ClashImporter.parse(
                input, ImportContext(profileId, name, updatedAt, ProfileSource(SourceKind.CLASH, sourceUrl), externalProviders),
            )
            Format.SHARE_LINKS -> ShareLinkImporter.parse(
                input, ImportContext(profileId, name, updatedAt, ProfileSource(SourceKind.SHARE_LINKS, sourceUrl)),
            )
        }
    }
}
