package com.jdcr.jdcrhttp.download

internal data class ParsedContentRange(
    val start: Long,
    val endInclusive: Long,
    val total: Long?,
)

/** 在写入分片前检查 206 响应与请求偏移、响应长度是否一致。 */
internal fun checkedPartialRange(value: String?, offset: Long, contentLength: Long?): ParsedContentRange {
    val range = parseContentRange(value)
        ?: throw JdcrDownloadProtocolException("206 响应缺少合法的 Content-Range")
    if (range.start != offset) {
        throw JdcrDownloadProtocolException("Content-Range 起点错误，expected=$offset, actual=${range.start}")
    }
    if (contentLength != null && contentLength != range.endInclusive - range.start + 1L) {
        throw JdcrDownloadProtocolException("Content-Length 与 Content-Range 不一致")
    }
    return range
}

internal fun parseContentRange(value: String?): ParsedContentRange? {
    val match = value?.trim()?.let(CONTENT_RANGE_REGEX::matchEntire) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    // 写入完成后的字节数为 end + 1，未知总长也必须能表示该偏移。
    if (end < start || end == Long.MAX_VALUE) return null
    val total = when (val raw = match.groupValues[3]) {
        "*" -> null
        else -> raw.toLongOrNull() ?: return null
    }
    if (total != null && end >= total) return null
    return ParsedContentRange(start, end, total)
}

internal fun parseUnsatisfiedContentRange(value: String?): Long? {
    val match = value?.trim()?.let(UNSATISFIED_CONTENT_RANGE_REGEX::matchEntire) ?: return null
    return match.groupValues[1].toLongOrNull()
}

private val CONTENT_RANGE_REGEX = Regex(
    pattern = "^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$",
    option = RegexOption.IGNORE_CASE,
)
private val UNSATISFIED_CONTENT_RANGE_REGEX = Regex(
    pattern = "^bytes\\s+\\*/(\\d+)$",
    option = RegexOption.IGNORE_CASE,
)
