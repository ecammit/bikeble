package org.bikeble

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** Collects [flow] in this scope, subscribing immediately (important for hot flows with no replay). */
fun <T> CoroutineScope.launchCollect(flow: Flow<T>, block: (T) -> Unit) {
    launch(start = CoroutineStart.UNDISPATCHED) { flow.collect { block(it) } }
}
