package com.dconnect.storage

/**
 * Extension → MIME map used when saving (issue #28 §4): the type is stored in
 * metadata once, and `GET /files` / `GET /files/{id}` answer from metadata
 * (spec #1: "Content-Type из метаданных"), never by re-guessing at response
 * time. Moved out of `FileRepository` — pure data, no repository state.
 */
internal object MimeTypes {
    private val BY_EXTENSION =
        mapOf(
            "txt" to "text/plain",
            "md" to "text/markdown",
            "html" to "text/html",
            "htm" to "text/html",
            "css" to "text/css",
            "js" to "text/javascript",
            "json" to "application/json",
            "xml" to "application/xml",
            "pdf" to "application/pdf",
            "csv" to "text/csv",
            "png" to "image/png",
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "gif" to "image/gif",
            "webp" to "image/webp",
            "svg" to "image/svg+xml",
            "ico" to "image/x-icon",
            "bmp" to "image/bmp",
            "heic" to "image/heic",
            "mp3" to "audio/mpeg",
            "wav" to "audio/wav",
            "ogg" to "audio/ogg",
            "m4a" to "audio/mp4",
            "mp4" to "video/mp4",
            "mkv" to "video/x-matroska",
            "mov" to "video/quicktime",
            "avi" to "video/x-msvideo",
            "zip" to "application/zip",
            "gz" to "application/gzip",
            "tar" to "application/x-tar",
            "7z" to "application/x-7z-compressed",
            "rar" to "application/vnd.rar",
            "apk" to "application/vnd.android.package-archive",
            "doc" to "application/msword",
            "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "xls" to "application/vnd.ms-excel",
            "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "ppt" to "application/vnd.ms-powerpoint",
            "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "woff" to "font/woff",
            "woff2" to "font/woff2",
            "ttf" to "font/ttf",
            "wasm" to "application/wasm",
        )

    /** Best-effort MIME type from the file extension, [FileStore.DEFAULT_MIME] when unknown. */
    fun guess(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return BY_EXTENSION[ext] ?: FileStore.DEFAULT_MIME
    }
}
