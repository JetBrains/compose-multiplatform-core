/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui

import platform.Foundation.NSLock

/**
 * Temporary diagnostics for iOS waitForIdle investigations.
 *
 * Events are kept in a bounded in-memory buffer and are printed only when a test times out. This
 * avoids stdout work in the rendering and keyboard paths until a failure has actually occurred.
 */
internal object IOSIdleDiagnostics {
    private const val Capacity = 512
    private const val NoFrame = -1
    private const val NoTransaction = -1L

    private val lock = NSLock()
    private val owners = arrayOfNulls<String>(Capacity)
    private val events = arrayOfNulls<String>(Capacity)
    private val details = arrayOfNulls<String>(Capacity)
    private val frameIds = IntArray(Capacity) { NoFrame }
    private val transactionIndices = LongArray(Capacity) { NoTransaction }
    private val sequences = LongArray(Capacity)
    private var nextIndex = 0
    private var nextSequence = 0L

    fun record(
        owner: String,
        event: String,
        frameId: Int = NoFrame,
        transactionIndex: Long = NoTransaction,
        details: String = "",
    ) {
        lock.lock()
        try {
            val index = nextIndex
            owners[index] = owner
            events[index] = event
            this.details[index] = details
            frameIds[index] = frameId
            transactionIndices[index] = transactionIndex
            sequences[index] = nextSequence
            nextIndex = (index + 1) % Capacity
            nextSequence++
        } finally {
            lock.unlock()
        }
    }

    fun dump() {
        val trace = snapshot()
        if (trace.isEmpty()) return

        println("BUGDBG:ios-keyboard-idle-flake eventTraceBegin count=${trace.size}")
        trace.forEach(::println)
        println("BUGDBG:ios-keyboard-idle-flake eventTraceEnd")
    }

    private fun snapshot(): List<String> {
        lock.lock()
        try {
            if (nextSequence == 0L) return emptyList()

            val count = minOf(nextSequence, Capacity.toLong()).toInt()
            val startIndex = if (count == Capacity) nextIndex else 0
            return List(count) { offset ->
                val index = (startIndex + offset) % Capacity
                val frame = frameIds[index].takeIf { it != NoFrame }?.let { " frame=$it" } ?: ""
                val transaction = transactionIndices[index]
                    .takeIf { it != NoTransaction }
                    ?.let { " transactionIndex=$it" } ?: ""
                val eventDetails = details[index]
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { " $it" } ?: ""
                "BUGDBG:ios-keyboard-idle-flake eventTrace " +
                    "sequence=${sequences[index]} owner=${owners[index]} " +
                    "event=${events[index]}$frame$transaction$eventDetails"
            }
        } finally {
            lock.unlock()
        }
    }
}
