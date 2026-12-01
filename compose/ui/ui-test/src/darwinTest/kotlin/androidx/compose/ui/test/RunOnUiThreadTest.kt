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

package androidx.compose.ui.test

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import platform.Foundation.NSRunLoop
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

class RunOnUiThreadTest {

    @Test
    fun runOnUiThreadRunsNestedActionsOutsideTheMainRunLoop() {
        // Records the mode of the main run loop in three nested actions. It is null when an action
        // runs directly, not inside a run of the main run loop.
        val modes = runOnUiThread {
            listOf(NSRunLoop.mainRunLoop.currentMode) +
                runOnUiThread {
                    listOf(NSRunLoop.mainRunLoop.currentMode) +
                        runOnUiThread { listOf(NSRunLoop.mainRunLoop.currentMode) }
                }
        }
        assertEquals(listOf<String?>(null, null, null), modes)
    }

    @Test
    fun runOnUiThreadRunsWorkQueuedOnTheMainThread() {
        // Queues a block on the main queue, as `Dispatchers.Main` does, and checks that it has run
        // when runOnUiThread returns.
        var hasRun = false
        dispatch_async(dispatch_get_main_queue()) { hasRun = true }
        runOnUiThread {}
        assertTrue(hasRun)
    }
}
