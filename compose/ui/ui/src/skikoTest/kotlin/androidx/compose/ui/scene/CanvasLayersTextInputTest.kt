/*
 * Copyright 2027 The Android Open Source Project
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

package androidx.compose.ui.scene

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.SkikoComposeTestBase
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.jetbrains.skia.Surface

/**
 * Tests that only the text field in the focused layer is connected to the platform's text input.
 */
class CanvasLayersTextInputTest : SkikoComposeTestBase() {
    private val windowField = TextFieldState("window")
    private val layerField = TextFieldState("layer")
    private val windowFocusRequester = FocusRequester()
    private val layerFocusRequester = FocusRequester()

    private var isLayerOpen by mutableStateOf(false)

    // https://youtrack.jetbrains.com/issue/CMP-11366
    @Test
    fun fieldIsReconnectedAfterDialogWithFieldCloses() = runTextInputTest {
        scene.setContent {
            BasicTextField(windowField, Modifier.focusRequester(windowFocusRequester))
            if (isLayerOpen) {
                Dialog(onDismissRequest = {}) {
                    BasicTextField(layerField, Modifier.focusRequester(layerFocusRequester))
                }
            }
        }
        waitForIdle()
        windowFocusRequester.requestFocus()
        waitForIdle()
        assertConnected("window")

        isLayerOpen = true
        waitForIdle()
        layerFocusRequester.requestFocus()
        waitForIdle()
        assertConnected("layer")

        isLayerOpen = false
        waitForIdle()
        assertConnected("window")
    }

    // https://youtrack.jetbrains.com/issue/CMP-11371
    @Test
    fun fieldIsDisconnectedWhileDialogWithoutFieldIsOpen() = runTextInputTest {
        scene.setContent {
            BasicTextField(windowField, Modifier.focusRequester(windowFocusRequester))
            if (isLayerOpen) {
                Dialog(onDismissRequest = {}) {
                    Box(Modifier.size(10.dp).focusable())
                }
            }
        }
        waitForIdle()
        windowFocusRequester.requestFocus()
        waitForIdle()
        assertConnected("window")

        isLayerOpen = true
        waitForIdle()
        assertConnected()

        isLayerOpen = false
        waitForIdle()
        assertConnected("window")
    }

    @Test
    fun fieldFocusedUnderDialogIsConnectedOnlyAfterDialogCloses() = runTextInputTest {
        isLayerOpen = true
        scene.setContent {
            BasicTextField(windowField, Modifier.focusRequester(windowFocusRequester))
            if (isLayerOpen) {
                Dialog(onDismissRequest = {}) {
                    Box(Modifier.size(10.dp).focusable())
                }
            }
        }
        waitForIdle()
        windowFocusRequester.requestFocus()
        waitForIdle()
        assertConnected()

        isLayerOpen = false
        waitForIdle()
        assertConnected("window")
    }

    @Test
    fun fieldInPopupIsConnectedOnlyWhilePopupIsFocusable() = runTextInputTest {
        var isPopupFocusable by mutableStateOf(false)
        scene.setContent {
            BasicTextField(windowField, Modifier.focusRequester(windowFocusRequester))
            Popup(properties = PopupProperties(focusable = isPopupFocusable)) {
                BasicTextField(layerField, Modifier.focusRequester(layerFocusRequester))
            }
        }
        waitForIdle()
        windowFocusRequester.requestFocus()
        layerFocusRequester.requestFocus()
        waitForIdle()
        assertConnected("window")

        isPopupFocusable = true
        waitForIdle()
        assertConnected("layer")

        isPopupFocusable = false
        waitForIdle()
        assertConnected("window")
    }

    @Test
    fun onlyFieldInTopmostDialogIsConnected() = runTextInputTest {
        var isNestedDialogOpen by mutableStateOf(false)
        scene.setContent {
            BasicTextField(windowField, Modifier.focusRequester(windowFocusRequester))
            if (isLayerOpen) {
                Dialog(onDismissRequest = {}) {
                    BasicTextField(layerField, Modifier.focusRequester(layerFocusRequester))
                }
            }
            if (isNestedDialogOpen) {
                Dialog(onDismissRequest = {}) {
                    Box(Modifier.size(10.dp).focusable())
                }
            }
        }
        waitForIdle()
        windowFocusRequester.requestFocus()
        isLayerOpen = true
        waitForIdle()
        layerFocusRequester.requestFocus()
        isNestedDialogOpen = true
        waitForIdle()
        assertConnected()

        isNestedDialogOpen = false
        waitForIdle()
        assertConnected("layer")

        isLayerOpen = false
        waitForIdle()
        assertConnected("window")
    }

    @Test
    fun compositionIsFinishedWhenDialogOpens() = runTextInputTest {
        scene.setContent {
            BasicTextField(windowField, Modifier.focusRequester(windowFocusRequester))
            if (isLayerOpen) {
                Dialog(onDismissRequest = {}) {
                    Box(Modifier.size(10.dp).focusable())
                }
            }
        }
        waitForIdle()
        windowFocusRequester.requestFocus()
        waitForIdle()
        connectedRequests.single().editText { setComposingText("abc", 1) }
        waitForIdle()
        assertNotNull(windowField.composition)
        val text = windowField.text.toString()

        isLayerOpen = true
        waitForIdle()
        assertNull(windowField.composition)
        assertEquals(text, windowField.text.toString())
    }

    private class TextInputTestScope(
        private val testScope: TestScope,
        private val frameRecomposer: FrameRecomposer,
        val scene: ComposeScene,
        val connectedRequests: List<PlatformTextInputMethodRequest>,
    ) {
        private val surface = Surface.makeRasterN32Premul(100, 100)

        fun waitForIdle() {
            // Cursor blinking never ends, so run a fixed number of frames
            repeat(5) {
                Snapshot.sendApplyNotifications()
                testScope.testScheduler.runCurrent()
                frameRecomposer.performFrame(1)
                scene.measureAndLayout()
                scene.draw(surface.canvas.asComposeCanvas())
            }
        }

        fun assertConnected(vararg texts: String) {
            assertEquals(texts.toList(), connectedRequests.map { it.value().text })
        }
    }

    private fun runTextInputTest(
        block: TextInputTestScope.() -> Unit
    ) = runTest(StandardTestDispatcher()) {
        val connectedRequests = mutableListOf<PlatformTextInputMethodRequest>()
        val platformContext = object : PlatformContext by PlatformContext.Empty() {
            override suspend fun startInputMethod(
                request: PlatformTextInputMethodRequest
            ): Nothing {
                connectedRequests.add(request)
                try {
                    awaitCancellation()
                } finally {
                    connectedRequests.remove(request)
                }
            }
        }
        val frameRecomposer = FrameRecomposer(coroutineContext)
        CanvasLayersComposeScene(
            frameRecomposer = frameRecomposer,
            size = IntSize(100, 100),
            platformContext = platformContext,
        ).use { scene ->
            TextInputTestScope(this, frameRecomposer, scene, connectedRequests).block()
        }
        frameRecomposer.close()
    }
}
