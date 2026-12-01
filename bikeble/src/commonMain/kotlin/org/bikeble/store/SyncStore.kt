package org.bikeble.store

import org.bikeble.model.ActivitySummary
import org.bikeble.model.DataSample
import org.bikeble.model.DeviceDateTime

/**
 * Persistence hook supplied by the application. The library never stores anything itself.
 *
 * All methods may suspend (do your disk I/O here) and may throw; a thrown exception aborts the sync with
 * [org.bikeble.session.StoreException], and the device is *not* told the data was saved.
 *
 * Contract details that matter:
 * - [saveSummaries] and [saveSamples] must be **idempotent**: after a dropped connection a ride is
 *   downloaded again from the start, so the same rows will arrive twice.
 * - [saveSummaries] must **not reset** the downloaded state of a ride that is already stored. (The original
 *   app used SQLite `REPLACE` here, which silently re-queued every previously downloaded ride.)
 * - Rides are identified by `(deviceId, stopTime)`.
 * - A ride whose detailed data the device has **purged** (see [markDataUnavailable]) must stop being returned by
 *   [undownloadedActivities], or every sync would ask for it again.
 */
public interface SyncStore {
    /** Stores ride summaries. Returns `false` to tell the device they were not saved. */
    public suspend fun saveSummaries(deviceId: String, summaries: List<ActivitySummary>): Boolean

    /** Rides of [deviceId] whose samples have not been fully downloaded, oldest first. */
    public suspend fun undownloadedActivities(deviceId: String): List<ActivitySummary>

    /** Stores a batch of samples for the ride that stopped at [activityStop]. Returns `false` to refuse. */
    public suspend fun saveSamples(deviceId: String, activityStop: DeviceDateTime, samples: List<DataSample>): Boolean

    /** Called once the device has confirmed it sent every sample of the ride. */
    public suspend fun markDownloaded(deviceId: String, activityStop: DeviceDateTime)

    /**
     * Called when the device lists a ride (it still has the summary) but has no recorded data points for it: it keeps
     * summaries but, being short of memory, deletes the detailed data of its oldest rides. Remember this so the ride is
     * shown as "data removed by the bike" and is not requested again. Calling it is a permanent verdict, so the library
     * only does so for a clean "no data" answer, never for a timeout or an error code.
     */
    public suspend fun markDataUnavailable(deviceId: String, activityStop: DeviceDateTime)
}
