package com.icapps.background_location_tracker.managed

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

internal object ShiftTimeUtil {
    const val DEFAULT_TIMEZONE_ID = "Asia/Kolkata"

    private const val PRE_CUTOFF_HOUR = 23
    private const val PRE_CUTOFF_MINUTE = 40
    private const val PRE_CUTOFF_SECOND = 0

    private const val HARD_CUTOFF_HOUR = 23
    private const val HARD_CUTOFF_MINUTE = 55
    private const val HARD_CUTOFF_SECOND = 15

    private val availableZoneIds: Set<String> by lazy { TimeZone.getAvailableIDs().toHashSet() }
    private val ymdRegex = Regex("""^(\d{4})-(\d{2})-(\d{2})$""")

    fun resolveTimeZone(timezoneId: String?): TimeZone {
        val candidate = timezoneId?.trim()
        return if (!candidate.isNullOrEmpty() && candidate in availableZoneIds) {
            TimeZone.getTimeZone(candidate)
        } else {
            TimeZone.getDefault()
        }
    }

    fun currentDateYmd(nowMs: Long, timezoneId: String?): String {
        val cal = Calendar.getInstance(resolveTimeZone(timezoneId)).apply {
            timeInMillis = nowMs
        }
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)
        return String.format(Locale.US, "%04d-%02d-%02d", year, month, day)
    }

    fun isPastHardCutoff(nowMs: Long, punchDateYmd: String, timezoneId: String?): Boolean {
        val cutoffMs = epochAtTime(
            punchDateYmd,
            timezoneId,
            HARD_CUTOFF_HOUR,
            HARD_CUTOFF_MINUTE,
            HARD_CUTOFF_SECOND
        ) ?: return true
        return nowMs >= cutoffMs
    }

    fun millisUntilPreCutoff(nowMs: Long, punchDateYmd: String, timezoneId: String?): Long? {
        val targetMs = epochAtTime(
            punchDateYmd,
            timezoneId,
            PRE_CUTOFF_HOUR,
            PRE_CUTOFF_MINUTE,
            PRE_CUTOFF_SECOND
        ) ?: return null
        val delta = targetMs - nowMs
        return if (delta > 0L) delta else null
    }

    fun millisUntilHardCutoff(nowMs: Long, punchDateYmd: String, timezoneId: String?): Long {
        val targetMs = epochAtTime(
            punchDateYmd,
            timezoneId,
            HARD_CUTOFF_HOUR,
            HARD_CUTOFF_MINUTE,
            HARD_CUTOFF_SECOND
        ) ?: return 0L
        return (targetMs - nowMs).coerceAtLeast(0L)
    }

    internal fun epochAtTime(
        dateYmd: String,
        timezoneId: String?,
        hour: Int,
        minute: Int,
        second: Int
    ): Long? {
        val match = ymdRegex.matchEntire(dateYmd.trim()) ?: return null
        val year = match.groupValues[1].toIntOrNull() ?: return null
        val month = match.groupValues[2].toIntOrNull() ?: return null
        val day = match.groupValues[3].toIntOrNull() ?: return null
        if (month !in 1..12 || day !in 1..31) return null

        val cal = Calendar.getInstance(resolveTimeZone(timezoneId)).apply {
            isLenient = false
            clear()
            set(year, month - 1, day, hour, minute, second)
            set(Calendar.MILLISECOND, 0)
        }
        return try {
            cal.timeInMillis
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
