package com.example.videoarchivereader

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import net.sf.sevenzipjbinding.ExtractAskMode
import net.sf.sevenzipjbinding.ExtractOperationResult
import net.sf.sevenzipjbinding.IArchiveExtractCallback
import net.sf.sevenzipjbinding.IArchiveOpenCallback
import net.sf.sevenzipjbinding.ICryptoGetTextPassword
import net.sf.sevenzipjbinding.IInArchive
import net.sf.sevenzipjbinding.ISequentialOutStream
import net.sf.sevenzipjbinding.PropID
import net.sf.sevenzipjbinding.SevenZip
import net.sf.sevenzipjbinding.SevenZipException
import net.sf.sevenzipjbinding.impl.RandomAccessFileInStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Locale
import java.util.UUID

class PasswordRequiredException(message: String = "需要解压密码") : Exception(message)

object ArchiveProcessor {
    private val ARCHIVE_EXTS = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz")
    private val VIDEO_EXTS = setOf(
        "mp4", "mov", "m4v", "mkv", "webm", "avi", "flv", "wmv",
        "ts", "mts", "m2ts", "3gp", "mpg", "mpeg"
    )

    fun isVideoFilename(name: String): Boolean {
        val base = name.substringAfterLast('/').substringAfterLast('\\').lowercase(Locale.ROOT)
        if (base.isEmpty() || base.startsWith("._") || base == ".ds_store" || base == "thumbs.db") {
            return false
        }
        val ext = base.substringAfterLast('.', "")
        return ext in VIDEO_EXTS
    }

    fun isArchiveFilename(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        if (lower.endsWith(".tar.gz") || lower.endsWith(".tar.bz2") || lower.endsWith(".tar.xz")) {
            return true
        }
        val ext = lower.substringAfterLast('.', "")
        return ext in ARCHIVE_EXTS
    }

    fun resolveDisplayName(context: Context, uri: Uri): String {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val name = cursor.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        val seg = uri.lastPathSegment?.substringAfterLast('/')
        return if (!seg.isNullOrBlank()) seg else "未命名文件"
    }

    fun processUri(
        context: Context,
        uri: Uri,
        password: String? = null,
        onStatus: (String) -> Unit
    ): ArchiveResultItem {
        val rawName = resolveDisplayName(context, uri)
        val extBadge = ResultFormatter.detectExtBadge(rawName)
        val baseName = ResultFormatter.stripArchiveExt(rawName)
        val id = UUID.randomUUID().toString()

        val workDir = File(context.cacheDir, "work_${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val safeInputName = sanitizeFileName(rawName, "input.bin")
            val localFile = File(workDir, safeInputName)
            onStatus("正在读取 $rawName...")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(localFile).buffered().use { output ->
                    input.copyTo(output)
                }
            } ?: throw IllegalStateException("无法打开文件，请确认应用有读取权限")

            if (isVideoFilename(rawName)) {
                onStatus("正在识别视频时长 $rawName...")
                val dur = readVideoDurationSeconds(localFile)
                return ArchiveResultItem(
                    id = id,
                    rawName = rawName,
                    baseName = ResultFormatter.stripAnyExt(rawName),
                    extBadge = extBadge,
                    videos = listOf(VideoDurationItem(rawName, dur))
                )
            }

            if (!isArchiveFilename(rawName) && !looksLikeArchive(localFile)) {
                return ArchiveResultItem(
                    id = id,
                    rawName = rawName,
                    baseName = ResultFormatter.stripAnyExt(rawName),
                    extBadge = extBadge,
                    error = "不是支持的压缩包(.zip/.rar/.7z)或视频"
                )
            }

            onStatus("正在解压 $rawName...")
            val extractedVideos = extractVideosFromArchive(localFile, workDir, password, onStatus)
            val videoResults = extractedVideos.mapIndexed { idx, (entryName, videoFile) ->
                onStatus("正在读取视频时长 $entryName (${idx + 1}/${extractedVideos.size})...")
                val sec = readVideoDurationSeconds(videoFile)
                VideoDurationItem(entryName, sec)
            }

            return ArchiveResultItem(
                id = id,
                rawName = rawName,
                baseName = baseName,
                extBadge = extBadge,
                videos = videoResults
            )
        } catch (e: PasswordRequiredException) {
            throw e
        } catch (e: Exception) {
            return ArchiveResultItem(
                id = id,
                rawName = rawName,
                baseName = baseName,
                extBadge = extBadge,
                error = e.message ?: "解析失败"
            )
        } finally {
            workDir.deleteRecursively()
        }
    }

    private fun extractVideosFromArchive(
        archiveFile: File,
        workDir: File,
        password: String?,
        onStatus: (String) -> Unit
    ): List<Pair<String, File>> {
        val extractDir = File(workDir, "extracted").apply { mkdirs() }
        val extractedList = mutableListOf<Pair<String, File>>()

        RandomAccessFile(archiveFile, "r").use { raf ->
            val inStream = RandomAccessFileInStream(raf)
            val openCallback = OpenCallback(password)
            var inArchive: IInArchive? = null
            try {
                inArchive = SevenZip.openInArchive(null, inStream, openCallback)
                val count = inArchive.numberOfItems
                val videoIndices = mutableListOf<Int>()
                val entryNames = mutableMapOf<Int, String>()

                for (i in 0 until count) {
                    val isFolder = (inArchive.getProperty(i, PropID.IS_FOLDER) as? Boolean) == true
                    if (isFolder) continue
                    val rawPath = (inArchive.getProperty(i, PropID.PATH) as? String).orEmpty()
                    if (rawPath.contains("__MACOSX/")) continue
                    val displayFileName = rawPath.substringAfterLast('/').substringAfterLast('\\')
                    if (!isVideoFilename(displayFileName)) continue

                    val encrypted = (inArchive.getProperty(i, PropID.ENCRYPTED) as? Boolean) == true
                    if (encrypted && password == null) {
                        throw PasswordRequiredException()
                    }
                    videoIndices.add(i)
                    entryNames[i] = displayFileName
                }

                if (videoIndices.isEmpty()) {
                    return emptyList()
                }

                val callback = VideoExtractCallback(
                    extractDir = extractDir,
                    entryNames = entryNames,
                    password = password,
                    onFileReady = { name, file -> extractedList.add(name to file) },
                    onProgress = { onStatus("正在解压视频 (${extractedList.size}/${videoIndices.size})...") }
                )

                inArchive.extract(videoIndices.toIntArray(), false, callback)
                if (callback.passwordError) {
                    throw PasswordRequiredException(
                        if (password == null) "需要解压密码" else "解压密码错误，请重试"
                    )
                }
                if (callback.errorMessage != null) {
                    throw IllegalStateException(callback.errorMessage)
                }
            } catch (e: SevenZipException) {
                val msg = e.message.orEmpty().lowercase(Locale.ROOT)
                if (msg.contains("password") || msg.contains("encrypted") || msg.contains("password_required")) {
                    throw PasswordRequiredException(
                        if (password == null) "需要解压密码" else "解压密码错误，请重试"
                    )
                }
                throw IllegalStateException("压缩包解压失败：${e.message ?: "格式不支持或文件损坏"}")
            } finally {
                try {
                    inArchive?.close()
                } catch (_: Exception) {
                }
            }
        }
        return extractedList
    }

    private fun readVideoDurationSeconds(videoFile: File): Double {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(videoFile.absolutePath)
            val durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            val durMs = durStr?.toLongOrNull()
            if (durMs != null && durMs > 0L) {
                return durMs / 1000.0
            }
        } catch (_: Exception) {
            // Fall through to MediaExtractor
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(videoFile.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && format.containsKey(MediaFormat.KEY_DURATION)) {
                    val durUs = format.getLong(MediaFormat.KEY_DURATION)
                    if (durUs > 0L) {
                        return durUs / 1_000_000.0
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }

        throw IllegalStateException("无法读取视频时长：${videoFile.name}")
    }

    private fun looksLikeArchive(file: File): Boolean {
        if (!file.exists() || file.length() < 6) return false
        val header = ByteArray(8)
        file.inputStream().use { it.read(header) }
        // ZIP: PK\x03\x04
        if (header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()) return true
        // RAR: Rar!
        if (header[0] == 0x52.toByte() && header[1] == 0x61.toByte() &&
            header[2] == 0x72.toByte() && header[3] == 0x21.toByte()
        ) return true
        // 7z: 37 7A BC AF 27 1C
        if (header[0] == 0x37.toByte() && header[1] == 0x7A.toByte() &&
            header[2] == 0xBC.toByte() && header[3] == 0xAF.toByte()
        ) return true
        return false
    }

    private fun sanitizeFileName(name: String, fallback: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .trim()
        return base.ifEmpty { fallback }
    }

    private class OpenCallback(
        private val password: String?
    ) : IArchiveOpenCallback, ICryptoGetTextPassword {
        override fun setTotal(files: Long?, bytes: Long?) {}
        override fun setCompleted(files: Long?, bytes: Long?) {}
        override fun cryptoGetTextPassword(): String {
            return password ?: throw SevenZipException("PASSWORD_REQUIRED")
        }
    }

    private class VideoExtractCallback(
        private val extractDir: File,
        private val entryNames: Map<Int, String>,
        private val password: String?,
        private val onFileReady: (String, File) -> Unit,
        private val onProgress: () -> Unit
    ) : IArchiveExtractCallback, ICryptoGetTextPassword {

        private var currentIndex = -1
        private var currentDisplayName: String? = null
        private var currentOutFile: File? = null
        private var currentStream: BufferedOutputStream? = null

        var passwordError: Boolean = false
            private set
        var errorMessage: String? = null
            private set

        override fun cryptoGetTextPassword(): String {
            return password ?: run {
                passwordError = true
                throw SevenZipException("PASSWORD_REQUIRED")
            }
        }

        override fun setTotal(total: Long) {}

        override fun setCompleted(complete: Long) {}

        override fun getStream(index: Int, extractAskMode: ExtractAskMode): ISequentialOutStream? {
            if (extractAskMode != ExtractAskMode.EXTRACT) return null
            val displayName = entryNames[index] ?: return null
            currentIndex = index
            currentDisplayName = displayName

            val safeName = sanitizeFileName(displayName, "video_$index.mp4")
            val destFile = File(extractDir, "v_${index}_$safeName")
            currentOutFile = destFile
            val fos = BufferedOutputStream(FileOutputStream(destFile))
            currentStream = fos

            return ISequentialOutStream { data ->
                try {
                    fos.write(data)
                    data.size
                } catch (e: Exception) {
                    throw SevenZipException("写入临时视频失败", e)
                }
            }
        }

        override fun prepareOperation(extractAskMode: ExtractAskMode) {}

        override fun setOperationResult(extractOperationResult: ExtractOperationResult) {
            try {
                currentStream?.flush()
                currentStream?.close()
            } catch (_: Exception) {
            } finally {
                currentStream = null
            }

            val file = currentOutFile
            val name = currentDisplayName
            currentOutFile = null
            currentDisplayName = null

            when (extractOperationResult) {
                ExtractOperationResult.OK -> {
                    if (file != null && name != null && file.exists()) {
                        onFileReady(name, file)
                        onProgress()
                    }
                }
                ExtractOperationResult.WRONG_PASSWORD -> {
                    file?.delete()
                    passwordError = true
                }
                else -> {
                    file?.delete()
                    if (extractOperationResult == ExtractOperationResult.DATA_ERROR && password != null) {
                        passwordError = true
                    } else if (errorMessage == null) {
                        errorMessage = "解压失败（${extractOperationResult.name}）"
                    }
                }
            }
        }
    }
}
