package org.bikeble.model

import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSCalendarUnitMinute
import platform.Foundation.NSCalendarUnitMonth
import platform.Foundation.NSCalendarUnitSecond
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSDate
import platform.Foundation.NSTimeZone
import platform.Foundation.localTimeZone

public actual fun systemLocalTime(): LocalTimeSnapshot {
    val now = NSDate()
    val units = NSCalendarUnitYear or NSCalendarUnitMonth or NSCalendarUnitDay or
        NSCalendarUnitHour or NSCalendarUnitMinute or NSCalendarUnitSecond
    val c = NSCalendar.currentCalendar.components(units, fromDate = now)
    return LocalTimeSnapshot(
        dateTime = DeviceDateTime(
            c.year.toInt(), c.month.toInt(), c.day.toInt(),
            c.hour.toInt(), c.minute.toInt(), c.second.toInt(),
        ),
        utcOffsetSeconds = NSTimeZone.localTimeZone.secondsFromGMTForDate(now).toInt(),
    )
}
