package com.prworkspace.app.core.common

fun interface Clock {
    fun nowMillis(): Long
}

object SystemClock : Clock {
    override fun nowMillis(): Long = System.currentTimeMillis()
}

object RelativeTime {
    fun format(epochMillis: Long, nowMillis: Long): String {
        val diff = nowMillis - epochMillis
        if (diff < 45_000L) return "just now"
        if (diff < 90_000L) return "1 min ago"
        if (diff < 3_600_000L) return "${diff / 60_000L} min ago"
        if (diff < 7_200_000L) return "1 hr ago"
        if (diff < 86_400_000L) return "${diff / 3_600_000L} hr ago"
        if (diff < 172_800_000L) return "yesterday"
        if (diff < 31_536_000_000L) return "${diff / 86_400_000L} d ago"
        return "${diff / 2_592_000_000L} mo ago"
    }
}
