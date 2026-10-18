package com.lightsticks.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Runs the last submitted action once nothing new came for `delayMs`. */
class Debouncer(private val scope: CoroutineScope, private val delayMs: Long) {
    private var job: Job? = null

    fun submit(action: () -> Unit) {
        job?.cancel()
        job = scope.launch {
            delay(delayMs)
            action()
        }
    }

    /** Drops the action that has not run yet. */
    fun cancel() {
        job?.cancel()
        job = null
    }
}
