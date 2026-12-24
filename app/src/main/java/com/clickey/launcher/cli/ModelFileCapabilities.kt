package com.clickey.launcher.cli

enum class FileInputRoute {
    NATIVE_DOCUMENT,
    NATIVE_VISION,
    NATIVE_SPEECH,
    LOCAL_DOCUMENT_TEXT,
    METADATA_ONLY
}

data class ModelFileCapabilities(
    val visionEntry: String = "",
    val transcribeEntry: String = "",
    val documentEntry: String = "",
    val documentMimeTypes: List<String> = emptyList()
) {
    val supportsVision: Boolean get() = visionEntry.isNotBlank()
    val supportsSpeech: Boolean get() = transcribeEntry.isNotBlank()

    fun supportsNativeDocument(mime: String, ext: String): Boolean {
        if (documentEntry.isBlank()) return false
        if (documentMimeTypes.isEmpty()) return true
        return documentMimeTypes.any { matchesMime(it, mime, ext) }
    }

    fun routeFor(mime: String, ext: String): FileInputRoute {
        val normalizedMime = mime.lowercase().substringBefore(';').trim()
        val normalizedExt = ext.lowercase().trimStart('.')
        if (supportsNativeDocument(normalizedMime, normalizedExt)) return FileInputRoute.NATIVE_DOCUMENT
        if (isImage(normalizedMime, normalizedExt) && supportsVision) return FileInputRoute.NATIVE_VISION
        if (isAudio(normalizedMime, normalizedExt) && supportsSpeech) return FileInputRoute.NATIVE_SPEECH
        if (isPdf(normalizedMime, normalizedExt) || isOfficeDocument(normalizedMime, normalizedExt)) {
            return FileInputRoute.LOCAL_DOCUMENT_TEXT
        }
        return FileInputRoute.METADATA_ONLY
    }

    companion object {
        fun isImage(mime: String, ext: String): Boolean =
            mime.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic")

        fun isAudio(mime: String, ext: String): Boolean =
            mime.startsWith("audio/") || ext in setOf("mp3", "wav", "m4a", "flac", "ogg", "aac", "amr")

        fun isPdf(mime: String, ext: String): Boolean =
            mime == "application/pdf" || ext == "pdf"

        fun isOfficeDocument(mime: String, ext: String): Boolean = when (ext) {
            "docx", "xlsx", "pptx" -> true
            else -> mime in setOf(
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            )
        }

        fun isExtractableDocument(fileName: String): Boolean =
            fileName.substringAfterLast('.', "").lowercase() in setOf("pdf", "docx", "xlsx", "pptx")

        fun matchesMime(pattern: String, mime: String, ext: String): Boolean {
            val p = pattern.lowercase().trim()
            if (p.isBlank()) return false
            if (p.startsWith(".")) return ext == p.drop(1)
            if (p.endsWith("/*")) return mime.startsWith(p.dropLast(1))
            if (p.startsWith("ext:")) return ext == p.removePrefix("ext:")
            if ("/" !in p) return ext == p
            return mime == p
        }
    }
}
