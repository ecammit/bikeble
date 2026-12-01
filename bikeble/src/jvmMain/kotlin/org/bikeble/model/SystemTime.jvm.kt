package org.bikeble.model

import java.time.ZoneId
import java.time.ZonedDateTime

public actual fun systemLocalTime(): LocalTimeSnapshot {
    val now = ZonedDateTime.now(ZoneId.systemDefault())
    return LocalTimeSnapshot(
        dateTime = DeviceDateTime(now.year, now.monthValue, now.dayOfMonth, now.hour, now.minute, now.second),
        utcOffsetSeconds = now.offset.totalSeconds,
    )
}
