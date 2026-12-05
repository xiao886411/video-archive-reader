package com.example.videoarchivereader

import java.util.Locale

data class VideoDurationItem(
    val fileName: String,
    val durationSeconds: Double
)

data class ArchiveResultItem(
    val id: String,
    val rawName: String,
    val baseName: String,
    val extBadge: String,
    val videos: List<VideoDurationItem> = emptyList(),
    val error: String? = null
)

enum class DiffLayout {
    INLINE,
    LINES
}

enum class ImportMode {
    APPEND,
    REPLACE
}

object ResultFormatter {
    private val ARCHIVE_EXT_REGEX =
        Regex("\\.(tar\\.gz|tar\\.bz2|tar\\.xz|tgz|zip|rar|7z|tar)$", RegexOption.IGNORE_CASE)
    private val ANY_EXT_REGEX = Regex("\\.[^.]+$")

    fun stripArchiveExt(filename: String): String {
        return if (ARCHIVE_EXT_REGEX.containsMatchIn(filename)) {
            ARCHIVE_EXT_REGEX.replace(filename, "")
        } else {
            ANY_EXT_REGEX.replace(filename, "")
        }
    }

    fun stripAnyExt(filename: String): String {
        val base = filename.substringAfterLast('/').substringAfterLast('\\')
        return ANY_EXT_REGEX.replace(base, "")
    }

    fun detectExtBadge(filename: String): String {
        val match = ARCHIVE_EXT_REGEX.find(filename)
        if (match != null) {
            return match.groupValues[1].uppercase(Locale.ROOT)
        }
        val dotIdx = filename.lastIndexOf('.')
        return if (dotIdx > 0 && dotIdx < filename.length - 1) {
            filename.substring(dotIdx + 1).uppercase(Locale.ROOT)
        } else {
            "FILE"
        }
    }

    fun formatSeconds(seconds: Double, decimals: Int): String {
        val pattern = if (decimals == 2) "%.2f秒" else "%.1f秒"
        return String.format(Locale.US, pattern, seconds)
    }

    fun formatItemText(
        item: ArchiveResultItem,
        decimals: Int,
        diffLayout: DiffLayout
    ): String {
        if (item.error != null) return ""
        if (item.videos.isEmpty()) return "${item.baseName}（无视频）"

        val formatted = item.videos.map { formatSeconds(it.durationSeconds, decimals) }
        val uniqueDurations = formatted.distinct()

        if (uniqueDurations.size == 1) {
            return "${item.baseName} ${uniqueDurations[0]}"
        }

        return when (diffLayout) {
            DiffLayout.INLINE -> "${item.baseName} ${uniqueDurations.joinToString(" / ")}"
            DiffLayout.LINES -> item.videos.joinToString("\n") { video ->
                "${item.baseName}（${stripAnyExt(video.fileName)}） ${
                    formatSeconds(video.durationSeconds, decimals)
                }"
            }
        }
    }

    fun buildPanelText(
        items: List<ArchiveResultItem>,
        decimals: Int,
        diffLayout: DiffLayout
    ): String {
        return items.mapNotNull { item ->
            val line = formatItemText(item, decimals, diffLayout)
            line.ifBlank { null }
        }.joinToString("\n")
    }
}
