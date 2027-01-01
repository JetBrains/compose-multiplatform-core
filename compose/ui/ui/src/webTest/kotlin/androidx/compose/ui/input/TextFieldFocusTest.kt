/*
 * Copyright 2025 The Android Open Source Project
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

package androidx.compose.ui.input

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.TextField
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ComposeUiFlags
import androidx.compose.ui.Modifier
import androidx.compose.ui.OnCanvasTests
import androidx.compose.ui.WebApplicationScope
import androidx.compose.ui.background
import androidx.compose.ui.events.beforeInput
import androidx.compose.ui.events.compositionEnd
import androidx.compose.ui.events.compositionStart
import androidx.compose.ui.events.keyEvent
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.isClearFocusOnMouseDownEnabled
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.yield
import org.w3c.dom.Element
import org.w3c.dom.HTMLSpanElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.pointerevents.PointerEvent
import org.w3c.dom.pointerevents.PointerEventInit

class TextFieldFocusTest : OnCanvasTests {

    private suspend fun waitForSingleLineHtmlInput(): HTMLSpanElement {
        while (true) {
            val element = getShadowRoot().querySelector("span.compose-backing-field")
            if (element is HTMLSpanElement) {
                return element
            }
            yield()
        }
    }

    @Test
    fun canMoveFocusForwardAndBackUsingTab() = runApplicationTest {
        val focusRequester = FocusRequester()

        var firstTextFieldFocusState: FocusState? = null
        var secondTextFieldFocusState: FocusState? = null

        createComposeWindow {
            Column {
                TextField(
                    state = rememberTextFieldState(initialText = "Hello"),
                    modifier = Modifier
                        .focusRequester(focusRequester)
                        .onFocusChanged {
                            firstTextFieldFocusState = it
                        },
                    lineLimits = TextFieldLineLimits.SingleLine
                )

                TextField(
                    state = rememberTextFieldState(initialText = "World"),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.onFocusChanged {
                        secondTextFieldFocusState = it
                    }
                )
            }
        }

        var lastKeydownEventOnRoot: Event? = null

        focusRequester.requestFocus()

        val htmlInput1 = waitForSingleLineHtmlInput()
        assertNotNull(firstTextFieldFocusState)
        assertNotNull(secondTextFieldFocusState)
        assertEquals(true, firstTextFieldFocusState.isFocused)
        assertEquals(false, secondTextFieldFocusState.isFocused)

        getShadowRoot().addEventListener("keydown") {
            lastKeydownEventOnRoot = it
        }

        val tabKeyDown = keyEvent(
            key = "Tab",
            type = "keydown",
            keyCode = Key.Tab.keyCode.toInt(),
            code = "Tab"
        )
        htmlInput1.dispatchEvent(tabKeyDown)
        awaitAnimationFrame()
        assertNotNull(lastKeydownEventOnRoot)
        assertEquals("Tab", (lastKeydownEventOnRoot as KeyboardEvent).key)
        assertFalse((lastKeydownEventOnRoot as KeyboardEvent).shiftKey)
        assertTrue(lastKeydownEventOnRoot!!.defaultPrevented)
        lastKeydownEventOnRoot = null

        assertEquals(false, firstTextFieldFocusState.isFocused)
        assertEquals(true, secondTextFieldFocusState.isFocused)

        /* Now move focus back using Tab+Shift */

        val htmlInput2 = waitForSingleLineHtmlInput()
        val tabKeyDownWithShift = keyEvent(
            key = "Tab",
            type = "keydown",
            keyCode = Key.Tab.keyCode.toInt(),
            code = "Tab",
            shiftKey = true
        )

        htmlInput2.dispatchEvent(tabKeyDownWithShift)
        awaitAnimationFrame()

        assertEquals(true, firstTextFieldFocusState.isFocused)
        assertEquals(false, secondTextFieldFocusState.isFocused)

        assertNotNull(lastKeydownEventOnRoot)
        assertEquals("Tab", (lastKeydownEventOnRoot as KeyboardEvent).key)
        assertTrue((lastKeydownEventOnRoot as KeyboardEvent).shiftKey)
        assertTrue(lastKeydownEventOnRoot!!.defaultPrevented)
    }

    private fun mouseDownPointerEvent(
        x: Int, y: Int,
    ): PointerEvent = PointerEvent(
        "pointerdown",
        PointerEventInit(
            clientX = x, clientY = y,
            button = 0, buttons = 1,
            pointerType = "mouse"
        )
    )

    @Test
    fun mouseClickOutsideClearsFocusWithClearFocusOnMouseDownEnabled() {
        val prevClearFocusOnMouseDownEnabled = ComposeUiFlags.isClearFocusOnMouseDownEnabled
        ComposeUiFlags.isClearFocusOnMouseDownEnabled = true
        try {
            runApplicationTest {
                val focusRequester = FocusRequester()
                var focusState: FocusState? = null

                createComposeWindow {
                    Column(Modifier.size(300.dp, 400.dp)) {
                        Box(Modifier.testTag("box").size(100.dp).background(Color.Gray))
                        BasicTextField(
                            state = rememberTextFieldState(),
                            modifier = Modifier
                                .testTag("textField")
                                .focusRequester(focusRequester)
                                .onFocusChanged {
                                    focusState = it
                                }
                        )
                        LaunchedEffect(Unit) {
                            focusRequester.requestFocus()
                        }
                    }
                }
                assertNotNull(focusState)
                assertTrue(focusState.isFocused, "Expected to be focused after requestFocus")

                dispatchEvents(mouseDownPointerEvent(50, 50))
                awaitIdle()
                assertFalse(focusState.isFocused, "Expected to lose focus after clicking outside")
            }
        } finally {
            ComposeUiFlags.isClearFocusOnMouseDownEnabled = prevClearFocusOnMouseDownEnabled
        }
    }

    @Test
    fun mouseClickOutsideDoesntClearsFocusWhenDisabled() = runApplicationTest {
        ComposeUiFlags.isClearFocusOnMouseDownEnabled = true // opposite of local config
        val focusRequester = FocusRequester()
        var focusState: FocusState? = null

        createComposeWindow(
            configure = {
                isClearFocusOnMouseDownEnabled = false
            }
        ) {
            Column(Modifier.size(300.dp, 400.dp)) {
                Box(Modifier.testTag("box").size(100.dp).background(Color.Gray))
                BasicTextField(
                    state = rememberTextFieldState(),
                    modifier = Modifier
                        .testTag("textField")
                        .focusRequester(focusRequester)
                        .onFocusChanged {
                            focusState = it
                        }
                )
                LaunchedEffect(Unit) {
                    focusRequester.requestFocus()
                }
            }
        }
        assertNotNull(focusState)
        assertTrue(focusState.isFocused, "Expected to be focused after requestFocus")

        dispatchEvents(mouseDownPointerEvent(50, 50))
        awaitIdle()
        assertTrue(focusState.isFocused, "Expected to keep focus despite clicking outside")
    }

    @Test
    fun mouseClickOutsideClearsFocusWhenEnabled() = runApplicationTest {
        ComposeUiFlags.isClearFocusOnMouseDownEnabled = false // opposite of local config
        val focusRequester = FocusRequester()
        var focusState: FocusState? = null

        createComposeWindow(
            configure = {
                isClearFocusOnMouseDownEnabled = true
            }
        ) {
            Column(Modifier.size(300.dp, 400.dp)) {
                Box(Modifier.testTag("box").size(100.dp).background(Color.Gray))
                BasicTextField(
                    state = rememberTextFieldState(),
                    modifier = Modifier
                        .testTag("textField")
                        .focusRequester(focusRequester)
                        .onFocusChanged {
                            focusState = it
                        }
                )
                LaunchedEffect(Unit) {
                    focusRequester.requestFocus()
                }
            }
        }
        assertNotNull(focusState)
        assertTrue(focusState.isFocused, "Expected to be focused after requestFocus")

        dispatchEvents(mouseDownPointerEvent(50, 50))
        awaitIdle()
        assertFalse(focusState.isFocused, "Expected to lose focus after clicking outside")
    }

    @Test
    fun canvasRetainsFocusAfterTextFieldStopsInput() = runApplicationTest {
        val focusRequester = FocusRequester()
        var focusManager: FocusManager? = null

        createComposeWindow {
            Column {
                focusManager = LocalFocusManager.current
                BasicTextField(
                    state = rememberTextFieldState("test"),
                    modifier = Modifier.focusRequester(focusRequester),
                    lineLimits = TextFieldLineLimits.SingleLine
                )
            }
        }

        val shadowRoot = getShadowRoot()

        getCanvas().focus()
        assertEquals(getCanvas(), shadowRoot.activeElement, "Canvas should be focused after explicit focus() call")

        focusRequester.requestFocus()
        awaitIdle()

        // Wait for the backing HTML input to appear and be focused
        val htmlInput = waitForSingleLineHtmlInput()
        assertEquals(htmlInput, shadowRoot.activeElement, "Backing input should have DOM focus")

        // Clear focus — this triggers stopInput() which removes the backing input
        focusManager!!.clearFocus()
        awaitIdle()

        assertFalse(htmlInput.isConnected, "Backing input should be removed")
        assertEquals(getCanvas(), shadowRoot.activeElement, "Canvas should retain focus after the html input is removed")
    }

    private val firstField = TextFieldState()
    private val secondField = TextFieldState()
    private val firstFocusRequester = FocusRequester()
    private val secondFocusRequester = FocusRequester()
    private var isDialogOpen by mutableStateOf(false)

    private fun backingInput(): Element? =
        getShadowRoot().querySelector(".compose-backing-field")

    private suspend fun WebApplicationScope.settle() {
        awaitIdle()
        awaitAnimationFrame()
        awaitIdle()
    }

    private suspend fun WebApplicationScope.type(text: String) {
        assertNotNull(backingInput()).dispatchEvent(beforeInput("insertText", text))
        settle()
    }

    private suspend fun WebApplicationScope.focusFirstField() {
        // Text fields only start input when the window is focused, which is not guaranteed in tests
        getCanvas().focus()
        firstFocusRequester.requestFocus()
        settle()
    }

    /**
     * Starts a composition which, as in a real browser, ends when the backing input loses focus.
     */
    private suspend fun WebApplicationScope.startCompositionInFirstField(text: String) {
        val input = assertNotNull(backingInput(), "Backing input should exist in a focused window")
        input.addEventListener("blur") { input.dispatchEvent(compositionEnd(text)) }
        input.dispatchEvent(compositionStart())
        input.dispatchEvent(beforeInput("insertCompositionText", text, isComposing = true))
        settle()
        assertEquals(text, firstField.text.toString())
        assertNotNull(firstField.composition, "Composition should be active while the input is focused")
    }

    // https://youtrack.jetbrains.com/issue/CMP-11366
    @Test
    fun fieldReceivesInputAfterDialogWithFieldCloses() = runApplicationTest {
        createComposeWindow {
            BasicTextField(firstField, Modifier.focusRequester(firstFocusRequester))
            if (isDialogOpen) {
                Dialog(onDismissRequest = {}) {
                    BasicTextField(secondField, Modifier.focusRequester(secondFocusRequester))
                    LaunchedEffect(Unit) { secondFocusRequester.requestFocus() }
                }
            }
        }
        focusFirstField()
        type("a")
        assertEquals("a", firstField.text.toString())

        isDialogOpen = true
        settle()
        type("b")
        assertEquals("a", firstField.text.toString())
        assertEquals("b", secondField.text.toString())

        isDialogOpen = false
        settle()
        type("c")
        assertEquals("ac", firstField.text.toString())
        assertEquals("b", secondField.text.toString())
        assertEquals(backingInput(), getShadowRoot().activeElement)
    }

    // https://youtrack.jetbrains.com/issue/CMP-11371
    @Test
    fun fieldHasNoBackingInputUnderDialogWithoutField() = runApplicationTest {
        createComposeWindow {
            BasicTextField(firstField, Modifier.focusRequester(firstFocusRequester))
            if (isDialogOpen) {
                Dialog(onDismissRequest = {}) {
                    Box(Modifier.size(10.dp).focusRequester(secondFocusRequester).focusable())
                    LaunchedEffect(Unit) { secondFocusRequester.requestFocus() }
                }
            }
        }
        focusFirstField()
        type("a")
        assertEquals("a", firstField.text.toString())

        isDialogOpen = true
        settle()
        assertNull(backingInput())
        // The canvas must be focused in order for the dialog to receive key events
        assertEquals(getCanvas(), getShadowRoot().activeElement)

        isDialogOpen = false
        settle()
        type("b")
        assertEquals("ab", firstField.text.toString())
    }

    @Test
    fun compositionIsCommittedOnceWhenDialogOpens() = runApplicationTest {
        createComposeWindow {
            BasicTextField(firstField, Modifier.focusRequester(firstFocusRequester))
            if (isDialogOpen) {
                Dialog(onDismissRequest = {}) {
                    Box(Modifier.size(10.dp).focusRequester(secondFocusRequester).focusable())
                    LaunchedEffect(Unit) { secondFocusRequester.requestFocus() }
                }
            }
        }
        focusFirstField()
        startCompositionInFirstField("k")

        isDialogOpen = true
        settle()
        assertNull(backingInput())
        assertNull(firstField.composition)
        assertEquals("k", firstField.text.toString())
    }

    @Test
    fun compositionIsCommittedOnceWhenFocusMovesToAnotherField() = runApplicationTest {
        createComposeWindow {
            Column {
                BasicTextField(firstField, Modifier.focusRequester(firstFocusRequester))
                BasicTextField(secondField, Modifier.focusRequester(secondFocusRequester))
            }
        }
        focusFirstField()
        startCompositionInFirstField("k")

        secondFocusRequester.requestFocus()
        settle()
        assertNull(firstField.composition)
        assertEquals("k", firstField.text.toString())
        assertEquals("", secondField.text.toString())
    }
}