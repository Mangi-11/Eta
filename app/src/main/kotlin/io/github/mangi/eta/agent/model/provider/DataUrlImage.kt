package io.github.mangi.eta.agent.model.provider

/**
 * 协议请求边界统一的 `data:...;base64,...` 图片解析器。
 */
internal data class DataUrlImage(
    val mimeType: String,
    val base64Data: String,
) {
    companion object {
        fun parseBase64(
            reference: String,
            requireImageMediaType: Boolean = false,
            defaultMimeType: String = "image/jpeg",
        ): DataUrlImage? {
            if (!reference.startsWith("data:", ignoreCase = true)) return null
            val commaIndex = reference.indexOf(',')
            if (commaIndex <= 5) return null
            val header = reference.substring(5, commaIndex)
            val segments = header.split(';')
            val hasBase64 = segments.drop(1).any { it.equals("base64", ignoreCase = true) }
            if (!hasBase64) return null
            val rawMime = segments.firstOrNull()?.trim().orEmpty()
            if (requireImageMediaType && !rawMime.startsWith("image/", ignoreCase = true)) {
                return null
            }
            val data = reference.substring(commaIndex + 1)
            if (data.isBlank()) return null
            return DataUrlImage(
                mimeType = rawMime.ifEmpty { defaultMimeType },
                base64Data = data,
            )
        }
    }
}
