package com.lightsticks.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Runs a submitted action at once, then at most once per `periodMs`: what
 * comes in between waits, and only the last of it runs when the period ends.
 */
class Throttler(private val scope: CoroutineScope, private val periodMs: Long) {
    private var cooldown: Job? = null
    private var pending: (() -> Unit)? = null

    fun submit(action: () -> Unit) {
        if (cooldown?.isActive == true) {
            pending = action
            return
        }
        run(action)
    }

    /** Drops the action that has not run yet. */
    fun cancel() {
        pending = null
    }

    private fun run(action: () -> Unit) {
        action()
        cooldown = scope.launch {
            delay(periodMs)
            val next = pending ?: return@launch
            pending = null
            run(next)
        }
    }
}
