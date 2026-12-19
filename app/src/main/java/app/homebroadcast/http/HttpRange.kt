package app.homebroadcast.http

data class ByteRange(val start: Long, val endInclusive: Long) {
    val length: Long get() = endInclusive - start + 1
}

sealed interface RangeOutcome {
    data class Partial(val range: ByteRange) : RangeOutcome
    data object Full : RangeOutcome
    data object Unsatisfiable : RangeOutcome
}

/** Parses a single-range HTTP `Range` header (bytes=...) against a content length. */
object HttpRange {
    fun parse(header: String?, total: Long): RangeOutcome {
        if (header.isNullOrBlank()) return RangeOutcome.Full
        val h = header.trim()
        if (!h.startsWith("bytes=", ignoreCase = true)) return RangeOutcome.Full
        if (total <= 0) return RangeOutcome.Unsatisfiable
        val spec = h.substring(6).substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return RangeOutcome.Full
        val startStr = spec.substring(0, dash).trim()
        val endStr = spec.substring(dash + 1).trim()

        if (startStr.isEmpty()) {
            // Suffix range: last N bytes.
            val suffix = endStr.toLongOrNull() ?: return RangeOutcome.Full
            if (suffix <= 0) return RangeOutcome.Unsatisfiable
            val start = maxOf(0L, total - suffix)
            return RangeOutcome.Partial(ByteRange(start, total - 1))
        }

        val start = startStr.toLongOrNull() ?: return RangeOutcome.Full
        if (start < 0 || start >= total) return RangeOutcome.Unsatisfiable
        val end = if (endStr.isEmpty()) {
            total - 1
        } else {
            (endStr.toLongOrNull() ?: return RangeOutcome.Full).coerceAtMost(total - 1)
        }
        if (end < start) return RangeOutcome.Unsatisfiable
        return RangeOutcome.Partial(ByteRange(start, end))
    }
}
