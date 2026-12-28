package com.wisp.core.policy

import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Shared trust and persistence rules for Android and Windows policy updates. */
object PolicyUpdates {
    private val digest = Regex("[0-9a-fA-F]{64}")
    private val generation = Regex("bundle-[0-9a-f-]{36}")
    private val version = Regex("""[0-9]+(?:[-._][0-9]+)*(?:-[a-zA-Z][a-zA-Z0-9]*)?""")

    fun allowedUrl(url: String): Boolean = runCatching {
        val uri = URI(url)
        !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.rawFragment == null &&
            (uri.scheme == "https" || (uri.scheme == "http" && uri.host in setOf("127.0.0.1", "localhost")))
    }.getOrDefault(false)

    fun sources(cloud: Pair<String, String>?, defaults: List<String>): List<Pair<String, String?>> = buildList {
        if (cloud != null && cloud.first.startsWith("https://") && allowedUrl(cloud.first) && digest.matches(cloud.second)) {
            add(cloud)
        }
        // Never retry the same URL without the advertised digest.
        defaults.filter { it != cloud?.first && allowedUrl(it) }.forEach { add(it to null) }
    }

    fun validVersion(value: String) = value.length <= 64 && version.matches(value)

    fun newer(candidate: String, current: String): Boolean {
        if (!validVersion(candidate)) return false
        fun parts(value: String) = value.split('-', '.', '_').takeWhile { it.firstOrNull()?.isDigit() == true }
        val a = parts(candidate)
        val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrNull(i).orEmpty().trimStart('0')
            val y = b.getOrNull(i).orEmpty().trimStart('0')
            if (x.length != y.length) return x.length > y.length
            if (x != y) return x > y
        }
        return false
    }

    // Empty generation is the legacy Android flat layout.
    fun directory(root: File, id: String): File? = when {
        id.isEmpty() -> root
        generation.matches(id) -> File(root, id)
        else -> null
    }

    /** Stage immutable files first. Replacing meta.json is the only commit point. */
    fun save(root: File, files: Map<String, ByteArray>, metadata: (String) -> String): Boolean = runCatching {
        root.mkdirs()
        val staged = File(root, "bundle-${java.util.UUID.randomUUID()}")
        check(staged.mkdir())
        try {
            files.forEach { (name, bytes) -> File(staged, name).writeBytes(bytes) }
            val pointer = File(staged, "meta.json")
            pointer.writeText(metadata(staged.name))
            Files.move(pointer.toPath(), File(root, "meta.json").toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (t: Throwable) {
            staged.deleteRecursively()
            throw t
        }
        prune(root, staged)
    }.isSuccess

    fun prune(root: File, keep: File? = null) {
        runCatching {
            root.listFiles()?.filter { it != keep && generation.matches(it.name) && !Files.isSymbolicLink(it.toPath()) }
                ?.forEach { dir ->
                    dir.listFiles()?.forEach { it.delete() }
                    dir.delete()
                }
        }
    }
}
