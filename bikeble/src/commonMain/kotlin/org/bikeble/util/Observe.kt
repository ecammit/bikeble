package org.bikeble.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** Handle returned by [observe]; call [cancel] to stop receiving values. */
public interface Cancellable {
    public fun cancel()
}

/**
 * Collects this flow, calling [onEach] for each value on a background thread, and [onComplete] once with
 * `null` when the flow ends normally or with the exception that ended it. Not called on [Cancellable.cancel].
 *
 * Exists mainly so Swift (and other non-coroutine callers) can consume `Flow`s without implementing
 * `FlowCollector`; the Swift package wraps it in `AsyncStream`.
 */
public fun <T> Flow<T>.observe(onEach: (T) -> Unit, onComplete: (Throwable?) -> Unit = {}): Cancellable {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    scope.launch {
        try {
            collect { onEach(it) }
            onComplete(null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            onComplete(e)
        }
    }
    return object : Cancellable {
        override fun cancel() = scope.cancel()
    }
}
