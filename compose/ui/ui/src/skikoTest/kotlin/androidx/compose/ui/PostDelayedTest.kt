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

import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.Delay
import kotlinx.coroutines.InternalCoroutinesApi

class PostDelayedTest {

    // Without Delay, postDelayed falls back to launching a coroutine for each call
    // If there's a need to support a target that can't provide a `PostDelayedDispatcher` with a
    // `Delay` implementation, exclude it in this test.
    @OptIn(InternalCoroutinesApi::class)
    @Test
    fun postDelayedDispatcherImplementsDelay() {
        val dispatcher = PostDelayedDispatcher[ContinuationInterceptor]
        assertTrue(dispatcher is Delay, "$dispatcher doesn't implement Delay")
    }
}
