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

package androidx.compose.ui.platform

import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Text
import androidx.compose.ui.test.findNodeWithLabelOrNull
import androidx.compose.ui.test.getAccessibilityTree
import androidx.compose.ui.test.runUIKitInstrumentedTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PlatformScreenReaderStateTest {

    @Test
    fun screenReaderStateIsActiveWhenAccessibilityTreeIsRead() = runUIKitInstrumentedTest {
        var screenReader: PlatformScreenReader? = null
        setContent {
            screenReader = LocalPlatformScreenReader.current
            Text("Screen reader state test")
        }

        val state = assertNotNull(screenReader)
        assertFalse(
            state.isActive,
            "The screen reader state should be inactive while the accessibility tree is not read"
        )

        getAccessibilityTree()

        assertTrue(
            state.isActive,
            "Reading the accessibility tree should activate the screen reader state"
        )
    }

    @Test
    fun material3ComponentsReactToAccessibilityServicesState() = runUIKitInstrumentedTest {
        setContent {
            // HorizontalFloatingToolbar stays expanded when accessibility services are active
            // because its accessibility behavior depends on material3's
            // rememberAccessibilityServiceState.
            HorizontalFloatingToolbar(
                expanded = false,
                leadingContent = { Text("Leading toolbar content") },
                trailingContent = { Text("Trailing toolbar content") },
            ) {
                Text("Main toolbar content")
            }
        }

        getAccessibilityTree()

        // The leading and trailing content is hidden while the toolbar is collapsed and must
        // become visible even though `expanded = false` is passed, to keep the toolbar content
        // reachable by accessibility services.
        waitUntil(
            "The floating toolbar should stay expanded when accessibility services are active"
        ) {
            findNodeWithLabelOrNull("Leading toolbar content") != null &&
                findNodeWithLabelOrNull("Trailing toolbar content") != null
        }

        assertTrue(
            findNodeWithLabelOrNull("Main toolbar content") != null,
            "The toolbar main content should be exposed to the accessibility tree"
        )
    }
}
