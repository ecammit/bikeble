package org.bikeble.model

/**
 * A wall-clock date and time exactly as the device stores it: six decimal fields, with no time zone.
 *
 * The device clock is set by the phone ([org.bikeble.session.BikeComputer.syncClock]) to the phone's
 * *local* time, and every timestamp the device records is in that same local time. The offset to UTC
 * is therefore not part of the data; callers choose one when converting with [toEpochMillis].
 *
 * Activities are identified by the [DeviceDateTime] at which they stopped. Because the device matches
 * on these exact digits when you request an activity's samples, always keep this value (not an
 * epoch-millis conversion of it) as the identity.
 */
public data class DeviceDateTime(
    val year: Int,
    val month: Int,
    val day: Int,
    val hour: Int,
    val minute: Int,
    val second: Int,
) : Comparable<DeviceDateTime> {

    init {
        require(year in 2000..2099) { "year out of range: $year" }
        require(month in 1..12) { "month out of range: $month" }
        require(day in 1..31) { "day out of range: $day" }
        require(hour in 0..23) { "hour out of range: $hour" }
        require(minute in 0..59) { "minute out of range: $minute" }
        require(second in 0..59) { "second out of range: $second" }
    }

    /** Milliseconds since the Unix epoch, treating this wall-clock time as being at [utcOffsetSeconds] from UTC. */
    public fun toEpochMillis(utcOffsetSeconds: Int): Long =
        (daysFromCivil(year, month, day) * 86_400L + hour * 3_600L + minute * 60L + second - utcOffsetSeconds) * 1_000L

    /** Sortable key `yyyyMMddHHmmss` (e.g. `20241031235959`). */
    public fun toSortableLong(): Long =
        year * 10_000_000_000L + month * 100_000_000L + day * 1_000_000L + hour * 10_000L + minute * 100L + second

    override fun compareTo(other: DeviceDateTime): Int = toSortableLong().compareTo(other.toSortableLong())

    override fun toString(): String =
        "${year.pad(4)}-${month.pad(2)}-${day.pad(2)}T${hour.pad(2)}:${minute.pad(2)}:${second.pad(2)}"

    public companion object {
        /** Like the constructor, but returns `null` instead of throwing when a field is out of range. */
        public fun tryCreate(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): DeviceDateTime? =
            if (year in 2000..2099 && month in 1..12 && day in 1..31 && hour in 0..23 && minute in 0..59 && second in 0..59) {
                DeviceDateTime(year, month, day, hour, minute, second)
            } else {
                null
            }

        /** Builds a [DeviceDateTime] from epoch milliseconds, expressed in a zone [utcOffsetSeconds] from UTC. */
        public fun fromEpochMillis(epochMillis: Long, utcOffsetSeconds: Int): DeviceDateTime {
            val local = floorDivLong(epochMillis, 1_000L) + utcOffsetSeconds
            val days = floorDivLong(local, 86_400L)
            val secOfDay = (local - days * 86_400L).toInt()
            val (y, m, d) = civilFromDays(days)
            return DeviceDateTime(y, m, d, secOfDay / 3_600, secOfDay % 3_600 / 60, secOfDay % 60)
        }

        /** Parses the output of [toSortableLong]. */
        public fun fromSortableLong(value: Long): DeviceDateTime = DeviceDateTime(
            year = (value / 10_000_000_000L).toInt(),
            month = (value / 100_000_000L % 100).toInt(),
            day = (value / 1_000_000L % 100).toInt(),
            hour = (value / 10_000L % 100).toInt(),
            minute = (value / 100L % 100).toInt(),
            second = (value % 100).toInt(),
        )
    }
}

private fun Int.pad(width: Int): String = toString().padStart(width, '0')

private fun floorDivLong(a: Long, b: Long): Long {
    var q = a / b
    if ((a % b != 0L) && ((a < 0) != (b < 0))) q--
    return q
}

/** Days since 1970-01-01 for a proleptic Gregorian civil date (Howard Hinnant's algorithm). */
internal fun daysFromCivil(year: Int, month: Int, day: Int): Long {
    val y = (if (month <= 2) year - 1 else year).toLong()
    val era = floorDivLong(y, 400)
    val yoe = y - era * 400
    val mp = (month + 9) % 12
    val doy = (153 * mp + 2) / 5 + day - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return era * 146_097 + doe - 719_468
}

internal fun civilFromDays(days: Long): Triple<Int, Int, Int> {
    val z = days + 719_468
    val era = floorDivLong(z, 146_097)
    val doe = z - era * 146_097
    val yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365
    val y = yoe + era * 400
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
    val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
    return Triple((y + if (m <= 2) 1 else 0).toInt(), m, d)
}

/** A snapshot of the phone's local clock: the wall-clock fields plus the zone's current UTC offset. */
public data class LocalTimeSnapshot(
    val dateTime: DeviceDateTime,
    /** Total offset from UTC in seconds, including any daylight-saving offset. */
    val utcOffsetSeconds: Int,
)

/** Reads the system clock and time zone. Implemented per platform. */
public expect fun systemLocalTime(): LocalTimeSnapshot
