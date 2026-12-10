package com.quickdaily.util

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import com.quickdaily.ObsidianConfigSync
import com.quickdaily.ObsidianFileIndex
import com.quickdaily.ObsidianLinkPolicy
import com.quickdaily.ObsidianRules

/** 图片处理工具 */
object ImageUtil {

    private val TIMESTAMP_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss")
    private const val ATTACHMENT_LEDGER_PREFS = "QuickDailyAttachmentLedger"
    private val UNSAFE_FILE_NAME_CHARS = Regex("[\\u0000-\\u001f<>:\"/\\\\|?*#\\[\\]^]")
    private const val MAX_UNIQUE_SUFFIX_ATTEMPTS = 100

    internal fun sanitizeFileNamePart(raw: String, fallback: String = "image"): String =
        raw.replace(UNSAFE_FILE_NAME_CHARS, "_")
            .trim()
            .trim('.')
            .ifBlank { fallback }

    internal fun sanitizeFileName(fileName: String, fallbackBase: String = "image"): String {
        val leaf = fileName.substringAfterLast('/').substringAfterLast('\\').trim()
        val dotIndex = leaf.lastIndexOf('.')
        if (dotIndex <= 0 || dotIndex == leaf.lastIndex) {
            return sanitizeFileNamePart(leaf, fallbackBase)
        }
        val base = sanitizeFileNamePart(leaf.substring(0, dotIndex), fallbackBase)
        val ext = leaf.substring(dotIndex + 1)
            .replace(UNSAFE_FILE_NAME_CHARS, "_")
            .trim()
            .trim('.')
        return if (ext.isBlank()) base else "$base.$ext"
    }

    /**
     * 根据命名格式生成图片文件名。
     * @param format 命名格式: timestamp_ext | timestamp_original | original
     * @param displayName 原始文件名（不含扩展名）
     * @param extension 扩展名（含点号，如 .jpg）
     */
    fun generateFileName(format: String, displayName: String, extension: String, customPattern: String = ""): String {
        val ts = LocalDateTime.now().format(TIMESTAMP_FMT)
        val safeDisplayName = sanitizeFileNamePart(displayName, "image")
        val cleanExt = extension.trim().removePrefix(".")
            .replace(UNSAFE_FILE_NAME_CHARS, "_")
            .trim('.')
        val safeExt = if (cleanExt.isBlank()) "" else ".$cleanExt"
        val rawName = when (format) {
            "timestamp_ext" -> "$ts$safeExt"
            "timestamp_original" -> "${ts}_${safeDisplayName}$safeExt"
            "original" -> "${safeDisplayName}$safeExt"
            "custom" -> {
                if (customPattern.isBlank()) "${ts}_${safeDisplayName}$safeExt"
                else {
                    var result = customPattern
                    // Replace timestamp pattern tokens with actual values
                    val now = LocalDateTime.now()
                    result = result.replace("yyyy", now.format(java.time.format.DateTimeFormatter.ofPattern("yyyy")))
                    result = result.replace("MM", now.format(java.time.format.DateTimeFormatter.ofPattern("MM")))
                    result = result.replace("dd", now.format(java.time.format.DateTimeFormatter.ofPattern("dd")))
                    result = result.replace("HH", now.format(java.time.format.DateTimeFormatter.ofPattern("HH")))
                    result = result.replace("mm", now.format(java.time.format.DateTimeFormatter.ofPattern("mm")))
                    result = result.replace("ss", now.format(java.time.format.DateTimeFormatter.ofPattern("ss")))
                    result = result.replace("SSS", now.format(java.time.format.DateTimeFormatter.ofPattern("SSS")))
                    // Replace placeholders
                    result = result.replace("{filename}", safeDisplayName)
                    result = result.replace("{ext}", safeExt)
                    result
                }
            }
            else -> "$ts$safeExt"
        }
        return sanitizeFileName(rawName, safeDisplayName)
    }

    /**
     * Generate preview of the filename with given format.
     */
    fun generateFileNamePreview(format: String, displayName: String, extension: String, customPattern: String = ""): String {
        return generateFileName(format, displayName, extension, customPattern)
    }

    /**
     * Generate markdown link preview.
     */
    fun markdownLinkPreview(relativePath: String, format: String): String {
        return markdownLink(relativePath, format)
    }

    /**
     * 生成 Markdown 图片引用。
     * @param relativePath 相对于 vault 的路径（含文件名）
     * @param format "bare" 或 "described"
     */
    fun markdownLink(relativePath: String, format: String): String {
        return when (format) {
            "bare" -> "![]($relativePath)"
           "described" -> "![${relativePath.substringAfterLast("/").substringBeforeLast(".")}]($relativePath)"
            "obsidian_wikilink" -> "![[${relativePath.substringAfterLast("/")}]]"
            else -> "![]($relativePath)"
        }
    }

    /**
     * 从 content URI 获取文件扩展名。
     */
    fun getExtension(context: Context, uri: Uri): String {
        var name: String? = null
        try {
            val cursor = context.contentResolver.query(uri, null, null, null, null)
            cursor?.use {
                if (it.moveToFirst()) {
                    val idx = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) { name = it.getString(idx) }
                }
            }
        } catch (_: Exception) {}
        val n = name
        if (n != null && n.contains(".")) {
            return "." + n.substringAfterLast(".")
        }
        val mimeType = context.contentResolver.getType(uri) ?: return ".bin"
        return when {
            mimeType.contains("png") -> ".png"
            mimeType.contains("gif") -> ".gif"
            mimeType.contains("webp") -> ".webp"
            mimeType.contains("bmp") -> ".bmp"
            mimeType.contains("jpeg") || mimeType.contains("jpg") -> ".jpg"
            mimeType.contains("pdf") -> ".pdf"
            mimeType.contains("msword") || mimeType.contains("word") -> ".doc"
            mimeType.contains("spreadsheet") || mimeType.contains("excel") || mimeType.contains("sheet") -> ".xls"
            mimeType.contains("presentation") || mimeType.contains("powerpoint") || mimeType.contains("ppt") -> ".ppt"
            mimeType.contains("text") -> ".txt"
            mimeType.contains("html") -> ".html"
            mimeType.contains("json") -> ".json"
            mimeType.contains("zip") -> ".zip"
            mimeType.contains("rar") -> ".rar"
            mimeType.contains("octet-stream") -> ".bin"
            mimeType.contains("video") -> ".mp4"
            mimeType.contains("audio") -> ".mp3"
            else -> ".bin"
        }
    }

    /**
     * 获取图片的原始文件名（不含扩展名）。
     */
    fun getDisplayName(context: Context, uri: Uri): String {
        var name = "image"
        try {
            val cursor = context.contentResolver.query(uri, null, null, null, null)
            cursor?.use {
                if (it.moveToFirst()) {
                    val idx = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        name = it.getString(idx) ?: "image"
                        name = name.substringBeforeLast(".")
                    }
                }
            }
        } catch (_: Exception) {}
        return name
    }

    /**
     * 将图片从 content URI 复制到 vault 目录。
     * @return 相对于 vault 的文件路径（如 "assets/20260708_143021.jpg"），失败返回 null
     */
    fun copyToVault(
        context: Context,
        sourceUri: Uri,
        vaultPath: String,
        storagePath: String,
        namingFormat: String,
        linkFormat: String,
        customNamingFormat: String = "",
        sourceNote: String? = null,
    ): String? {
        return try {
            val ext = getExtension(context, sourceUri)
            val displayName = getDisplayName(context, sourceUri)
            // 确定存储目录
            val source = sourceNote ?: ObsidianConfigSync.sourceNote(context, vaultPath)
            val dir = ObsidianLinkPolicy.attachmentDirectory(storagePath, source) ?: return null
            val ledgerKey = attachmentLedgerKey(vaultPath, sourceUri.toString(), dir)
            val ledger = context.getSharedPreferences(ATTACHMENT_LEDGER_PREFS, Context.MODE_PRIVATE)
            val bytes = context.contentResolver.openInputStream(sourceUri)?.use { it.readBytes() }
                ?: return null
            val requestedFileName = generateFileName(namingFormat, displayName, ext, customNamingFormat)
            val relativePath = saveUniqueBytesToVault(
                vaultPath = vaultPath,
                directory = dir,
                fileName = requestedFileName,
                bytes = bytes,
                existingRelativePath = ledger.getString(ledgerKey, null),
            ) ?: return null
            ledger.edit().putString(ledgerKey, relativePath).apply()
            ObsidianFileIndex.added(vaultPath, relativePath)
            // 返回相对路径
            relativePath
        } catch (e: Exception) {
            android.util.Log.e("QuickDaily", "复制图片失败: ${e.message}")
            null
        }
    }

    /** Copies a locally-created capture (for example an M4A recording) into the vault. */
    fun copyLocalFileToVault(
        sourceFile: File,
        vaultPath: String,
        storagePath: String,
        namingFormat: String,
        customNamingFormat: String = "",
        sourceNote: String? = null,
    ): String? {
        return try {
            if (!sourceFile.isFile) return null
            val ext = sourceFile.extension.takeIf { it.isNotBlank() }?.let { ".${it}" } ?: ".bin"
            val source = sourceNote ?: ObsidianConfigSync.sourceNote(nullSafeContext(), vaultPath)
            val dir = ObsidianLinkPolicy.attachmentDirectory(storagePath, source) ?: return null
            val ledgerKey = attachmentLedgerKey(
                vaultPath,
                "local:${sourceFile.absolutePath}:${sourceFile.length()}:${sourceFile.lastModified()}",
                dir,
            )
            val ledger = StorageContextHolder.get()
                ?.getSharedPreferences(ATTACHMENT_LEDGER_PREFS, Context.MODE_PRIVATE)
            val requestedFileName = generateFileName(
                namingFormat,
                sourceFile.nameWithoutExtension,
                ext,
                customNamingFormat,
            )
            val bytes = sourceFile.readBytes()
            val relativePath = saveUniqueBytesToVault(
                vaultPath = vaultPath,
                directory = dir,
                fileName = requestedFileName,
                bytes = bytes,
                existingRelativePath = ledger?.getString(ledgerKey, null),
            ) ?: return null
            ledger?.edit()?.putString(ledgerKey, relativePath)?.apply()
            ObsidianFileIndex.added(vaultPath, relativePath)
            relativePath
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 批量处理图片并生成 Markdown 引用列表。
     */
    fun processImages(
        context: Context,
        uris: List<Uri>,
        vaultPath: String,
        storagePath: String,
        namingFormat: String,
        linkFormat: String,
        customNamingFormat: String = "",
        sourceNote: String? = null,
        rules: ObsidianRules? = null,
    ): List<String> {
        val state = ObsidianConfigSync.state(context, vaultPath)
        val effective = rules ?: if (state.appLoaded) state.rules else state.rules.copy(
            attachmentFolder = storagePath, markdownLinks = linkFormat != "obsidian_wikilink")
        val source = sourceNote ?: ObsidianConfigSync.sourceNote(context, vaultPath, rules = effective)
        ObsidianFileIndex.request(context, vaultPath)
        val links = uris.map { uri ->
            val relPath = copyToVault(context, uri, vaultPath, effective.attachmentFolder, namingFormat, linkFormat, customNamingFormat, source)
            relPath?.let {
                runCatching {
                    ObsidianLinkPolicy.safeLink(
                        source,
                        it,
                        effective,
                        label = if (!state.appLoaded && linkFormat == "bare") "" else it.substringAfterLast('/').substringBeforeLast('.'),
                        knownPaths = ObsidianFileIndex.paths(vaultPath),
                    )
                }.getOrNull()
            }
        }
        return if (links.all { it != null }) links.filterNotNull() else emptyList()
    }

    internal fun saveUniqueBytesToVault(
        vaultPath: String,
        directory: String,
        fileName: String,
        bytes: ByteArray,
        existingRelativePath: String? = null,
    ): String? {
        if (!existingRelativePath.isNullOrBlank()) {
            val destinationPath = VaultPathUtil.resolve(vaultPath, existingRelativePath) ?: return null
            val result = FileUtil.saveBytesResult(
                path = destinationPath,
                bytes = bytes,
                rejectDifferentExisting = true,
            )
            if (result.succeeded) return existingRelativePath
            if (result.status != FileSaveStatus.CONFLICT) return null
        }
        val safeName = sanitizeFileName(fileName)
        val dotIndex = safeName.lastIndexOf('.')
        val base = if (dotIndex > 0) safeName.substring(0, dotIndex) else safeName
        val ext = if (dotIndex > 0) safeName.substring(dotIndex) else ""
        for (attempt in 0 until MAX_UNIQUE_SUFFIX_ATTEMPTS) {
            val candidateName = if (attempt == 0) safeName else "${base}_$attempt$ext"
            val relativePath = if (directory.isNotEmpty()) "$directory/$candidateName" else candidateName
            val destinationPath = VaultPathUtil.resolve(vaultPath, relativePath) ?: return null
            val result = FileUtil.saveBytesResult(
                path = destinationPath,
                bytes = bytes,
                rejectDifferentExisting = true,
            )
            if (result.succeeded) return relativePath
            if (result.status != FileSaveStatus.CONFLICT) return null
        }
        return null
    }

    private fun attachmentLedgerKey(vaultPath: String, source: String, directory: String): String =
        "attachment_${FileFingerprint.sha256("$vaultPath|$directory|$source".toByteArray(Charsets.UTF_8)).take(32)}"

    private fun nullSafeContext(): Context =
        StorageContextHolder.get() ?: throw IllegalStateException("SAF context unavailable")
}
