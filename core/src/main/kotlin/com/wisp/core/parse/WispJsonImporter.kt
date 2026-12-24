package com.wisp.core.parse

import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.ParseOutcome
import com.wisp.core.model.ProfileSource
import com.wisp.core.model.SourceKind
import com.wisp.core.model.WispConfig
import com.wisp.core.model.WispJson
import com.wisp.core.validate.Validator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

object WispJsonImporter {

    fun parse(text: String, ctx: ImportContext): ParseOutcome {
        val warnings = mutableListOf<Diagnostic>()
        val element = try {
            Json.parseToJsonElement(text)
        } catch (_: Exception) {
            return ParseOutcome.fail(
                listOf(Diagnostic(Codes.E_IMPORT_001, "input", "不是有效的 JSON 文件", Diagnostic.SEV_ERROR)),
                warnings,
            )
        }
        val obj = element as? JsonObject
        if (obj == null) {
            return ParseOutcome.fail(
                listOf(Diagnostic(Codes.E_IMPORT_001, "ir_version", "顶层必须是 JSON 对象", Diagnostic.SEV_ERROR)),
                warnings,
            )
        }
        val version = (obj["ir_version"] as? JsonPrimitive)?.let { it.intOrNull ?: it.content.toIntOrNull() }
        if (version != 1) {
            return ParseOutcome.fail(
                listOf(Diagnostic(Codes.E_IMPORT_002, "ir_version", "不支持的 WispConfig 版本，仅支持 IR v1", Diagnostic.SEV_ERROR)),
                warnings,
            )
        }
        val parsed = try {
            WispJson.json.decodeFromString(WispConfig.serializer(), text)
        } catch (e: Exception) {
            return ParseOutcome.fail(
                listOf(Diagnostic(Codes.E_IMPORT_001, "input", "WispConfig 结构无法解析：${sanitizeError(e.message)}", Diagnostic.SEV_ERROR)),
                warnings,
            )
        }
        // A restored copy gets a fresh local id and never trusts an external source URL.
        val copy = parsed.copy(
            id = ctx.profileId,
            name = ctx.name.ifBlank { parsed.name },
            updatedAt = ctx.updatedAt,
            source = ProfileSource(kind = SourceKind.WISP, url = null),
        )
        val errors = Validator.validate(copy)
        if (errors.isNotEmpty()) {
            return ParseOutcome.fail(errors, warnings)
        }
        return ParseOutcome.success(copy, warnings, com.wisp.core.convert.Normalizer.buildResourceNeeds(copy), explicitMatch = true)
    }

    private fun sanitizeError(message: String?): String {
        if (message.isNullOrBlank()) return "格式错误"
        return message.lineSequence().first().take(160)
    }

    /** Export Wisp JSON with source.url removed by default (FR-03). */
    fun export(config: WispConfig, stripSourceUrl: Boolean = true): String {
        val out = if (stripSourceUrl) config.copy(source = config.source.copy(url = null)) else config
        return WispJson.json.encodeToString(WispConfig.serializer(), out)
    }
}
