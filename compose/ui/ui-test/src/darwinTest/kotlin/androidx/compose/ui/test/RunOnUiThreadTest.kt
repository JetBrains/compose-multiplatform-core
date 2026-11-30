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

import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import platform.Foundation.NSRunLoop

class RunOnUiThreadTest {

    @Test
    fun runOnUiThreadRunsNestedActionsOutsideTheMainRunLoop() {
        // Running an action from inside a run of the main run loop nests those runs, and a nested
        // run can take the only wake-up of the run around it, which then waits forever.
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
    fun waitUntilRunsMainDispatcherWork() = runComposeUiTest {
        setContent {}
        // The test runs on the main thread, so this runs only when ui-test runs the main run loop.
        val job = CoroutineScope(Dispatchers.Main).launch {}
        waitUntil { job.isCompleted }
    }
}
