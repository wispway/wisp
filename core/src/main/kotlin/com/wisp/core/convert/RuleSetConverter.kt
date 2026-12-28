package com.wisp.core.convert

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

/**
 * Converts Clash rule-provider payloads (yaml/text, domain/ipcidr/classical)
 * into sing-box source rule-set JSON (CONTRACT §3.1, §4.3).
 */
object RuleSetConverter {

    private const val MAX_ENTRIES = 200_000

    class ConversionException(message: String) : Exception(message)

    data class Converted(val json: String, val matchesIp: Boolean, val entryCount: Int = 0)

    fun convert(behavior: String, format: String, content: String): String =
        convertRules(behavior, format, content).json

    fun convertRules(behavior: String, format: String, content: String): Converted {
        val payload = parsePayload(format, content)
        if (payload.size > MAX_ENTRIES) throw ConversionException("规则集条目过多")
        if (payload.isEmpty()) throw ConversionException("规则集内容为空")
        val rules: List<JsonObject> = when (behavior) {
            "domain" -> listOf(buildDomainRule(payload))
            "ipcidr" -> {
                val entries = payload.map { stripEntryOptions(it).trim() }.filter { it.isNotEmpty() }
                if (entries.isEmpty()) emptyList() else listOf(buildStringListRule("ip_cidr", entries))
            }
            "classical" -> payload.mapIndexedNotNull { _, entry -> convertClassicalEntry(entry) }
            else -> throw ConversionException("不支持的规则集行为：$behavior")
        }
        if (rules.isEmpty()) throw ConversionException("规则集没有可用条目")
        val root: JsonObject = buildJsonObject {
            put("version", 1)
            put("rules", JsonArray(rules))
        }
        val entryCount = when (behavior) {
            "domain" -> payload.size
            "ipcidr" -> payload.count { stripEntryOptions(it).trim().isNotEmpty() }
            else -> rules.size
        }
        return Converted(root.toString(), rules.any { "ip_cidr" in it }, entryCount)
    }

    private fun parsePayload(format: String, content: String): List<String> {
        return when (format) {
            "text" -> content.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .take(MAX_ENTRIES + 1)
                .toList()
            "yaml" -> {
                val yaml = Yaml(SafeConstructor(LoaderOptions()))
                val loaded: Any? = try {
                    yaml.load<Any?>(content)
                } catch (e: Exception) {
                    throw ConversionException("规则集 YAML 解析失败")
                }
                @Suppress("UNCHECKED_CAST")
                val raw: List<Any?>? = when (loaded) {
                    is Map<*, *> -> loaded["payload"] as? List<Any?>
                    is List<*> -> loaded
                    else -> null
                }
                if (raw == null) throw ConversionException("规则集 YAML 缺少 payload")
                raw.asSequence().filterIsInstance<String>().map { it.trim() }.filter { it.isNotEmpty() }
                    .take(MAX_ENTRIES + 1).toList()
            }
            else -> throw ConversionException("不支持的规则集格式：$format")
        }
    }

    private fun buildDomainRule(entries: List<String>): JsonObject {
        val suffix = mutableListOf<String>()
        val keyword = mutableListOf<String>()
        val regex = mutableListOf<String>()
        val exact = mutableListOf<String>()
        for (raw in entries) {
            val e = raw.trim().lowercase()
            if (e.isEmpty()) continue
            when {
                e.startsWith("keyword:") -> keyword += e.removePrefix("keyword:")
                e.startsWith("regexp:") -> regex += raw.trim().substringAfter(':')
                e.startsWith("full:") -> exact += e.removePrefix("full:")
                e.startsWith("+.") -> suffix += e.removePrefix("+.")
                e.startsWith(".") -> suffix += e.removePrefix(".")
                e.contains('*') -> regex += globToRegex(e)
                else -> suffix += e
            }
        }
        return buildJsonObject {
            putStrings("domain", exact)
            putStrings("domain_suffix", suffix)
            putStrings("domain_keyword", keyword)
            putStrings("domain_regex", regex)
        }
    }

    private fun buildStringListRule(key: String, values: List<String>): JsonObject = buildJsonObject {
        putStrings(key, values)
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.putStrings(key: String, values: List<String>) {
        if (values.isNotEmpty()) {
            putJsonArray(key) { values.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
        }
    }

    private fun convertClassicalEntry(raw: String): JsonObject? {
        val entry = raw.trim()
        if (entry.isEmpty()) return null
        val parts = entry.split(',').map { it.trim() }
        if (parts.size == 1) {
            val v = parts[0].lowercase()
            return when {
                v.contains('/') -> buildStringListRule("ip_cidr", listOf(v))
                v.contains('.') || v.startsWith("+.") -> buildDomainRule(listOf(v))
                else -> null
            }
        }
        val type = parts[0].uppercase().replace('-', '_')
        val value = parts[1]
        if (value.isEmpty()) return null
        return when (type) {
            "DOMAIN" -> buildStringListRule("domain", listOf(value.lowercase()))
            "DOMAIN_SUFFIX" -> buildStringListRule("domain_suffix", listOf(value.lowercase().removePrefix("+.")))
            "DOMAIN_KEYWORD" -> buildStringListRule("domain_keyword", listOf(value.lowercase()))
            "DOMAIN_REGEX" -> buildStringListRule("domain_regex", listOf(value))
            "IP_CIDR", "IP_CIDR6" -> buildStringListRule("ip_cidr", listOf(value))
            "PROCESS_NAME" -> buildStringListRule("process_name", listOf(value))
            else -> null
        }
    }

    private fun stripEntryOptions(entry: String): String = entry.substringBefore(',')

    private fun globToRegex(glob: String): String {
        val sb = StringBuilder("^")
        for (c in glob) {
            when (c) {
                '*' -> sb.append("[^.]*")
                '.' -> sb.append("\\.")
                else -> sb.append(Regex.escape(c.toString()))
            }
        }
        sb.append("$")
        return sb.toString()
    }
}
