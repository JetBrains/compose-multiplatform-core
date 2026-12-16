/*
 * Copyright 2024 The Android Open Source Project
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

import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The dispatcher [postDelayed] runs its blocks on. It should implement [Delay]; otherwise
 * [postDelayed] falls back to a slower implementation.
 */
internal expect val PostDelayedDispatcher: CoroutineContext

@OptIn(DelicateCoroutinesApi::class, InternalCoroutinesApi::class)
internal actual fun postDelayed(delayMillis: Long, block: () -> Unit): Any {
    // TODO https://youtrack.jetbrains.com/issue/CMP-7153

    // RectManager posts and removes a callback on every frame, so schedule directly on the
    // dispatcher's timer when it has one. Cancelling a coroutine resumes it with a
    // CancellationException, and throwing is expensive, especially on Kotlin/Native.
    val context = PostDelayedDispatcher
    val delay = context[ContinuationInterceptor] as? Delay
    if (delay != null) {
        return delay.invokeOnTimeout(delayMillis, Runnable { block() }, context)
    }

    return GlobalScope.launch(context) {
        @Suppress("ConvertLongToDuration")
        delay(delayMillis)
        block()
    }
}

// Reuse a pre-created exception to avoid capturing a new stack trace on every cancellation.
private val PostDelayedCancellationException =
    CancellationException("PostDelayedCancellationException")

internal actual fun removePost(token: Any?) {
    when (token) {
        is DisposableHandle -> token.dispose()
        is Job -> token.cancel(PostDelayedCancellationException)
    }
}
