/*
 * Copyright 2023 The Android Open Source Project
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

package androidx.compose.ui.window

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.CompositionLocalContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.testutils.assertPixels
import androidx.compose.ui.DialogState
import androidx.compose.ui.FillBox
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.assertReceived
import androidx.compose.ui.assertReceivedLast
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.scene.ComposeSceneLayer
import androidx.compose.ui.scene.Content
import androidx.compose.ui.scene.LocalComposeSceneContext
import androidx.compose.ui.scene.rememberComposeSceneLayer
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.InternalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertPositionInRootIsEqualTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runInternalSkikoComposeUiTest
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.touch
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay

@OptIn(ExperimentalTestApi::class)
class DialogTest {

    @Suppress("DEPRECATION")
    @Test
    fun dialogIsCenteredInWindow() = runSkikoComposeUiTest(
        size = Size(100f, 100f)
    ) {
        val dialog = DialogState(
            IntSize(40, 40)
        )

        setContent {
            Box(Modifier.size(10.dp)) {
                dialog.Content()
            }
        }
        onNodeWithTag(dialog.tag).assertPositionInRootIsEqualTo(30.dp, 30.dp)
    }

    @Suppress("DEPRECATION")
    @Test
    fun openDialog() = runSkikoComposeUiTest(
        size = Size(100f, 100f)
    ) {
        val openDialog = mutableStateOf(false)
        val background = FillBox {
            openDialog.value = true
        }
        val dialog = DialogState(
            IntSize(40, 40),
            onDismissRequest = {
                openDialog.value = false
            }
        )

        setContent {
            background.Content()
            if (openDialog.value) {
                dialog.Content()
            }
        }

        onNodeWithTag(dialog.tag).assertDoesNotExist()

        // Click (Press-Release cycle) opens popup and sends all events to "background"
        val buttons = PointerButtons(
            isPrimaryPressed = true
        )
        scene.sendPointerEvent(PointerEventType.Press, Offset(10f, 10f), buttons = buttons, button = PointerButton.Primary)
        scene.sendPointerEvent(PointerEventType.Release, Offset(10f, 10f), button = PointerButton.Primary)
        onNodeWithTag(dialog.tag).assertIsDisplayed()

        background.events.assertReceived(PointerEventType.Enter, Offset(10f, 10f))
        background.events.assertReceived(PointerEventType.Press, Offset(10f, 10f))
        background.events.assertReceived(PointerEventType.Release, Offset(10f, 10f))
        background.events.assertReceivedLast(PointerEventType.Exit, Offset(10f, 10f))
    }

    @Suppress("DEPRECATION")
    @Test
    fun closeDialog() = runSkikoComposeUiTest(
        size = Size(100f, 100f)
    ) {
        val openDialog = mutableStateOf(false)
        val background = FillBox {
            openDialog.value = true
        }
        val dialog = DialogState(
            IntSize(40, 40),
            onDismissRequest = {
                openDialog.value = false
            }
        )

        setContent {
            background.Content()
            if (openDialog.value) {
                dialog.Content()
            }
        }

        // Moving without popup generates Enter because it's in bounds
        scene.sendPointerEvent(PointerEventType.Move, Offset(15f, 15f))
        background.events.assertReceivedLast(PointerEventType.Enter, Offset(15f, 15f))

        // Open dialog
        openDialog.value = true
        onNodeWithTag(dialog.tag).assertIsDisplayed()
        background.events.assertReceivedLast(PointerEventType.Exit, Offset(15f, 15f))

        // Click (Press-Move-Release cycle) outside closes popup and sends only Enter event to background
        val buttons = PointerButtons(
            isPrimaryPressed = true
        )
        scene.sendPointerEvent(PointerEventType.Press, Offset(10f, 10f), buttons = buttons, button = PointerButton.Primary)
        onNodeWithTag(dialog.tag).assertIsDisplayed() // Close should happen only on Release event

        scene.sendPointerEvent(PointerEventType.Move, Offset(11f, 11f), buttons = buttons)
        scene.sendPointerEvent(PointerEventType.Release, Offset(11f, 11f), button = PointerButton.Primary)
        onNodeWithTag(dialog.tag).assertDoesNotExist()

        background.events.assertReceivedLast(PointerEventType.Enter, Offset(11f, 11f))
    }

    @Suppress("DEPRECATION")
    @Test
    fun secondTouchDoesNotDismissPopup() = runSkikoComposeUiTest(
        size = Size(100f, 100f)
    ) {
        val background = FillBox()
        val dialog = DialogState(
            IntSize(40, 40),
            onDismissRequest = {
                fail()
            }
        )

        setContent {
            background.Content()
            dialog.Content()
        }

        scene.sendPointerEvent(
            PointerEventType.Press,
            pointers = listOf(
                touch(50f, 50f, pressed = true, id = 1),
            )
        )
        scene.sendPointerEvent(
            PointerEventType.Press,
            pointers = listOf(
                touch(50f, 50f, pressed = true, id = 1),
                touch(10f, 10f, pressed = true, id = 2),
            )
        )
        scene.sendPointerEvent(
            PointerEventType.Release,
            pointers = listOf(
                touch(50f, 50f, pressed = false, id = 1),
                touch(10f, 10f, pressed = true, id = 2),
            )
        )
        scene.sendPointerEvent(
            PointerEventType.Release,
            pointers = listOf(
                touch(10f, 10f, pressed = false, id = 2),
            )
        )
    }

    @Suppress("DEPRECATION")
    @Test
    fun secondaryButtonClickDoesNotDismissDialog() = runSkikoComposeUiTest(
        size = Size(100f, 100f)
    ) {
        val background = FillBox()
        val dialog = DialogState(
            IntSize(40, 40),
            onDismissRequest = { fail() }
        )

        setContent {
            background.Content()
            dialog.Content()
        }

        val buttons = PointerButtons(
            isSecondaryPressed = true
        )
        scene.sendPointerEvent(
            PointerEventType.Press,
            position = Offset(10f, 10f),
            buttons = buttons,
            button = PointerButton.Secondary
        )
        scene.sendPointerEvent(
            PointerEventType.Release,
            position = Offset(10f, 10f),
            button = PointerButton.Secondary
        )
    }

    @OptIn(InternalTestApi::class)
    @Test
    fun dialogCompositionSubscribesToStateChangesImmediately() = runInternalSkikoComposeUiTest {
        // https://github.com/JetBrains/compose-multiplatform/issues/4609
        var showDialog by mutableStateOf(false)
        var lastValueInComposition: Int? = null
        setContent {
            if (showDialog) {
                Dialog(onDismissRequest = { showDialog = false }) {
                    // https://issuetracker.google.com/issues/334996925
                    var value by remember {
                        mutableStateOf(0)
                            .also {
                                it.value = 1
                            }
                    }
                    lastValueInComposition = value
                    LaunchedEffect(Unit) {
                        delay(1.seconds)
                        value = 2
                    }
                }
            }
        }

        assertEquals(null, lastValueInComposition)
        showDialog = true
        waitForIdle()
        mainClock.advanceTimeBy(1000)
        assertEquals(2, lastValueInComposition)
    }

    @Suppress("DEPRECATION")
    @Test
    fun checkUpdatedDismissCallbackInDialog() = runSkikoComposeUiTest(
        size = Size(100f, 100f)
    ) {
        val eventList = mutableListOf<Int>()
        val closeHandler1: () -> Unit = { eventList.add(1) }
        val closeHandler2: () -> Unit = { eventList.add(2) }
        var useSecondHandler by mutableStateOf(false)

        val navEventInput = DirectNavigationEventInput()

        setContent {
            val owner = LocalNavigationEventDispatcherOwner.current
            LaunchedEffect(owner) {
                owner?.navigationEventDispatcher?.addInput(navEventInput)
            }
            Dialog(
                onDismissRequest =
                    if (useSecondHandler) closeHandler2
                    else closeHandler1
                ,
                properties = DialogProperties(),
                content = { }
            )
        }

        navEventInput.backCompleted()
        assertContentEquals(listOf(1), eventList)

        navEventInput.backCompleted()
        assertContentEquals(listOf(1, 1), eventList)

        useSecondHandler = true
        waitForIdle()

        navEventInput.backCompleted()
        assertContentEquals(listOf(1, 1, 2), eventList)

        useSecondHandler = false
        waitForIdle()

        navEventInput.backCompleted()
        assertContentEquals(listOf(1, 1, 2, 1), eventList)
    }

    @Suppress("DEPRECATION")
    @Test
    fun testComposeSceneLayerSetContent() = runSkikoComposeUiTest {
        var useContent2 by mutableStateOf(false)

        setContent {
            val content1 = @Composable {
                Box(Modifier.size(200.dp).testTag("content1"))
            }
            val content2 = @Composable {
                Box(Modifier.size(200.dp).testTag("content2"))
            }

            val layer = rememberComposeSceneLayer()
            layer.Content(content = if (useContent2) content2 else content1)
            DisposableEffect(Unit) {
                onDispose {
                    layer.close()
                }
            }
        }

        onNodeWithTag("content1").assertIsDisplayed()
        onNodeWithTag("content2").assertDoesNotExist()

        useContent2 = true
        waitForIdle()

        onNodeWithTag("content1").assertDoesNotExist()
        onNodeWithTag("content2").assertIsDisplayed()
    }

    @Suppress("DEPRECATION")
    @Test
    fun testDialogScrimColorChange() = runSkikoComposeUiTest(
        size = Size(100f, 100f)
    ) {
        val scrimColor = mutableStateOf(Color.Red)
        setContent {
            Dialog(
                onDismissRequest = {},
                properties = DialogProperties(scrimColor = scrimColor.value)
            ) {}
        }

        captureToImage().assertPixels { Color.Red }

        scrimColor.value = Color.Blue
        waitForIdle()

        captureToImage().assertPixels { Color.Blue }
    }

    @Suppress("DEPRECATION")
    @Test
    fun testMovableContentWithDialogAnimation_noCrash() = runSkikoComposeUiTest(
        size = Size(100f, 100f)
    ) {
        val text = mutableStateOf("Hello")
        val content = movableContentOf { Text(text.value) }
        val showDialog = mutableStateOf(true)
        setContent {
            if (showDialog.value) {
                Dialog(
                    onDismissRequest = {},
                    properties = DialogProperties(animateTransition = true)
                ) {
                    content()
                }
            } else {
                content()
            }
        }

        waitForIdle()
        showDialog.value = false
        waitForIdle()

        // If not crash then test passed
    }

    // https://youtrack.jetbrains.com/issue/CMP-11276: a Dialog's layer composes its content
    // only at the first layout in a window. A Dialog removed before that must still close its
    // layer, otherwise the leaked layer keeps later dialogs from being shown.
    @OptIn(InternalComposeUiApi::class)
    @Test
    fun dialogRemovedBeforeLayerContentIsComposedClosesItsLayer() = runSkikoComposeUiTest {
        val createdLayers = mutableListOf<DeferredContentComposeSceneLayer>()
        val sceneContext = object : ComposeSceneContext {
            override val platformContext = PlatformContext.Empty()
            override fun createLayer(
                density: Density,
                layoutDirection: LayoutDirection,
                focusable: Boolean,
                consumePointerInputOutside: Boolean,
            ): ComposeSceneLayer = DeferredContentComposeSceneLayer().also {
                createdLayers.add(it)
            }
        }

        var showDialog by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalComposeSceneContext provides sceneContext) {
                if (showDialog) {
                    Dialog(
                        onDismissRequest = {},
                        properties = DialogProperties(usePlatformDefaultWidth = false)
                    ) {
                        Box(Modifier.size(100.dp))
                    }
                }
            }
        }

        // Like a dialog under a full-screen cover: in the composition, but never laid out.
        waitForIdle()
        val layer = createdLayers.single()
        assertFalse(layer.isContentComposed)

        showDialog = false
        waitForIdle()

        assertEquals(1, layer.closeCount, "The layer of a removed Dialog must be closed")
    }
}

/**
 * A [ComposeSceneLayer] that defers composing its content until the first layout in a window,
 * like on iOS; the layout never happens in this test.
 */
private class DeferredContentComposeSceneLayer : ComposeSceneLayer {
    var closeCount = 0

    /** The content of [setContent] is never composed: the layer is never laid out. */
    var isContentComposed = false
        private set

    override var density: Density = Density(1f)
    override var layoutDirection: LayoutDirection = LayoutDirection.Ltr
    override var boundsInWindow: IntRect = IntRect.Zero
    override var compositionLocalContext: CompositionLocalContext? = null
    override var scrimColor: Color? = null
    override var focusable: Boolean = false
    override var consumePointerInputOutside: Boolean = false

    override fun close() {
        closeCount++
    }

    override fun setContent(
        parentCompositionContext: CompositionContext,
        content: @Composable () -> Unit
    ) {
        // The content composes on the first layout in a window, which never happens here.
    }

    override fun setKeyEventListener(
        onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
        onKeyEvent: ((KeyEvent) -> Boolean)?,
    ) {}

    override fun setOutsidePointerEventListener(
        onOutsidePointerEvent: ((
            eventType: PointerEventType,
            button: PointerButton?
        ) -> Unit)?,
    ) {}

    override fun calculateLocalPosition(positionInWindow: IntOffset) = positionInWindow
}