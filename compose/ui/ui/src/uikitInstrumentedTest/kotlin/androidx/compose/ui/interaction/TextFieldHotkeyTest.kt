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

package androidx.compose.ui.interaction

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.UIKitInstrumentedTest
import androidx.compose.ui.test.findNodeWithTag
import androidx.compose.ui.test.focusedUITextInput
import androidx.compose.ui.test.isContextMenuVisible
import androidx.compose.ui.test.runUIKitInstrumentedTest
import androidx.compose.ui.test.tapContextMenuButton
import androidx.compose.ui.test.utils.BasicTextFieldType
import androidx.compose.ui.test.utils.runTextFieldTest
import androidx.compose.ui.test.waitForContextMenu
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PlatformImeOptions
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.NativeTextInputView
import kotlin.test.Test
import kotlin.test.assertEquals
import platform.UIKit.UIKeyModifierCommand
import platform.UIKit.UIPasteboard

class TextFieldHotkeyTest {

    @Test
    fun copySelectedText() = runTestsWithTextField(
        initialText = "Hello World",
        initialSelection = TextRange(0, 5),
        actions = {
            UIPasteboard.generalPasteboard().string = null
            keystroke('c', modifierFlags = UIKeyModifierCommand)
        },
        validate = {
            assertEquals("Hello", UIPasteboard.generalPasteboard().string)
        }
    )

    @Test
    fun cutSelectedText() = runTestsWithTextField(
        initialText = "Hello World",
        initialSelection = TextRange(0, 5),
        actions = {
            UIPasteboard.generalPasteboard().string = null
            keystroke('x', modifierFlags = UIKeyModifierCommand)
        },
        validate = { value ->
            assertEquals("Hello", UIPasteboard.generalPasteboard().string)
            assertEquals(" World", value.text)
        }
    )

    @Test
    fun selectAllText() = runTestsWithTextField(
        initialText = "Hello World",
        actions = {
            keystroke('a', modifierFlags = UIKeyModifierCommand)
        },
        validate = { value ->
            assertEquals(TextRange(0, "Hello World".length), value.selection)
        }
    )

    @Test
    fun pasteClipboardAtCursor() = runTestsWithTextField(
        initialText = "Hello ",
        initialSelection = TextRange(6),
        actions = {
            keystroke('v', modifierFlags = UIKeyModifierCommand)
        },
        validate = { value ->
            assertEquals("Hello Kotlin", value.text)
        }
    )

    @Test
    fun pasteClipboardAddsSeparators() {
        data class PasteCase(
            val text: String,
            val selection: TextRange,
            val clipboard: String,
            val expected: String,
            val cursor: Int,
        )
        val cases = listOf(
            PasteCase("Hello", TextRange(5), "Kotlin", "Hello Kotlin", 12),
            PasteCase("Hello", TextRange(5), "!", "Hello !", 7),
            PasteCase("Hello", TextRange(5), " Kotlin", "Hello Kotlin", 12),
            PasteCase("Hello", TextRange(5), "\nKotlin", "Hello\nKotlin", 12),
            PasteCase("Hello-", TextRange(6), "Kotlin", "Hello-Kotlin", 12),
            PasteCase("Hello\nWorld", TextRange(6), "Kotlin", "Hello\nKotlin World", 13),
            PasteCase("Hello\n\nWorld", TextRange(6), "Kotlin", "Hello\n\nKotlin\n\nWorld", 14),
            PasteCase("World", TextRange(1, 3), "Kotlin", "W Kotlin ld", 9),
            PasteCase("你好世界", TextRange(2), "Kotlin", "你好Kotlin世界", 8),
            PasteCase("ไทย", TextRange(3), "Kotlin", "ไทย Kotlin", 10),
            PasteCase("ไทย", TextRange(3), "ภาษา", "ไทยภาษา", 7),
            PasteCase("Hello世界", TextRange(5), "Kotlin", "Hello Kotlin世界", 12),
            PasteCase("a𠀀b", TextRange(3), "X", "a𠀀X b", 5),
        )
        for ((text, selection, clipboard, expected, cursor) in cases) {
            runTextFieldTest(newContextMenuEnabled = false, textFieldType = BasicTextFieldType.V2) {
                    _, usingNativeTextInput, _ ->
                val requester = FocusRequester()
                val state = TextFieldState(text, selection)
                UIPasteboard.generalPasteboard().string = clipboard
                setContent {
                    LaunchedEffect(Unit) { requester.requestFocus() }
                    Column(Modifier.safeDrawingPadding().padding(30.dp)) {
                        BasicTextField(
                            state = state,
                            modifier = Modifier.focusRequester(requester),
                            keyboardOptions = KeyboardOptions(
                                platformImeOptions = PlatformImeOptions {
                                    usingNativeTextInput(usingNativeTextInput)
                                },
                            ),
                        )
                    }
                }
                keystroke('v', modifierFlags = UIKeyModifierCommand)
                waitForIdle()
                assertEquals(expected, state.text.toString())
                assertEquals(TextRange(cursor), state.selection)
            }
        }
    }

    @Test
    fun pasteFromContextMenuAddsSpace() = runTextFieldTest(
        newContextMenuEnabled = false,
        textFieldType = BasicTextFieldType.V2,
    ) { _, usingNativeTextInput, _ ->
        val requester = FocusRequester()
        val state = TextFieldState("Hello")
        UIPasteboard.generalPasteboard().string = "Kotlin"
        setContent {
            LaunchedEffect(Unit) { requester.requestFocus() }
            Column(Modifier.safeDrawingPadding().padding(30.dp)) {
                BasicTextField(
                    state = state,
                    modifier = Modifier.width(200.dp).focusRequester(requester).testTag("TextField"),
                    keyboardOptions = KeyboardOptions(
                        platformImeOptions = PlatformImeOptions {
                            usingNativeTextInput(usingNativeTextInput)
                        },
                    ),
                )
            }
        }
        findNodeWithTag("TextField").longPressCharacter(5)
        waitForContextMenu()
        if (usingNativeTextInput) {
            (focusedUITextInput() as NativeTextInputView).paste(null)
        } else {
            tapContextMenuButton("Paste")
        }
        waitForIdle()
        assertEquals("Hello Kotlin", state.text.toString())
        assertEquals(TextRange(12), state.selection)
    }

    @Test
    fun rejectedPasteDismissesContextMenu() = runTextFieldTest(
        newContextMenuEnabled = false,
        usingNativeTextInput = false,
        textFieldType = BasicTextFieldType.V2,
    ) { _, _, _ ->
        val requester = FocusRequester()
        val state = TextFieldState("Hello")
        UIPasteboard.generalPasteboard().string = "Kotlin"
        setContent {
            LaunchedEffect(Unit) { requester.requestFocus() }
            Column(Modifier.safeDrawingPadding().padding(30.dp)) {
                BasicTextField(
                    state = state,
                    modifier = Modifier.width(200.dp).focusRequester(requester).testTag("TextField"),
                    inputTransformation = InputTransformation { revertAllChanges() },
                    keyboardOptions = KeyboardOptions(
                        platformImeOptions = PlatformImeOptions { usingNativeTextInput(false) },
                    ),
                )
            }
        }
        findNodeWithTag("TextField").longPressCharacter(5)
        waitForContextMenu()
        tapContextMenuButton("Paste")
        waitForIdle()
        assertEquals("Hello", state.text.toString())
        waitUntil("Paste should dismiss the menu") { !isContextMenuVisible }
    }

    @Test
    fun pasteIntoSecureFieldPreservesClipboardText() = runTextFieldTest(
        newContextMenuEnabled = false,
        textFieldType = BasicTextFieldType.V2,
    ) { _, usingNativeTextInput, _ ->
        val requester = FocusRequester()
        val state = TextFieldState("Hello", TextRange(5))
        UIPasteboard.generalPasteboard().string = "Kotlin"
        setContent {
            LaunchedEffect(Unit) { requester.requestFocus() }
            Column(Modifier.safeDrawingPadding().padding(30.dp)) {
                BasicSecureTextField(
                    state = state,
                    modifier = Modifier.focusRequester(requester),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        platformImeOptions = PlatformImeOptions {
                            usingNativeTextInput(usingNativeTextInput)
                        },
                    ),
                )
            }
        }
        keystroke('v', modifierFlags = UIKeyModifierCommand)
        waitForIdle()
        assertEquals("HelloKotlin", state.text.toString())
    }

    @Test
    fun pasteClipboardReplacesSelection() = runTestsWithTextField(
        initialText = "Hello World",
        initialSelection = TextRange(6, 11),
        actions = {
            keystroke('v', modifierFlags = UIKeyModifierCommand)
        },
        validate = { value ->
            assertEquals("Hello Kotlin", value.text)
        }
    )

    @Test
    fun showEditMenuThenPasteWithHotkey() = runTestsWithTextField(
        initialText = "Hello-LongLongLongLongLongLong-text",
        actions = {
            // Select a word and bring up the edit menu via double-tap.
            findNodeWithTag("TextField").doubleTap()
            waitForContextMenu()

            // Replace the selected word with clipboard content via the keyboard shortcut,
            // without touching any menu button.
            keystroke('v', modifierFlags = UIKeyModifierCommand)
        },
        validate = { value ->
            // Double-tap selects "LongLongLongLongLongLong" (the long middle word).
            assertEquals("Hello-Kotlin-text", value.text)
        }
    )

    private fun runTestsWithTextField(
        initialText: String,
        initialSelection: TextRange = TextRange.Zero,
        actions: UIKitInstrumentedTest.() -> Unit,
        validate: UIKitInstrumentedTest.(value: TextFieldValue) -> Unit,
    ) {
        println("BasicTextField:")
        runUIKitInstrumentedTest {
            val requester = FocusRequester()
            val valueState = mutableStateOf(TextFieldValue(initialText, initialSelection))
            UIPasteboard.generalPasteboard().string = "Kotlin"

            setContent {
                LaunchedEffect(Unit) { requester.requestFocus() }
                Column(modifier = Modifier.safeDrawingPadding().padding(30.dp)) {
                    @Suppress("DEPRECATION")
                    BasicTextField(
                        value = valueState.value,
                        onValueChange = { valueState.value = it },
                        modifier = Modifier
                            .focusRequester(requester)
                            .testTag("TextField"),
                    )
                }
            }
            actions()

            validate(valueState.value)
        }

        println("BasicTextField 2:")
        runUIKitInstrumentedTest {
            val requester = FocusRequester()
            val state = TextFieldState(initialText, initialSelection)
            UIPasteboard.generalPasteboard().string = "Kotlin"

            setContent {
                LaunchedEffect(Unit) { requester.requestFocus() }
                Column(modifier = Modifier.safeDrawingPadding().padding(30.dp)) {
                    BasicTextField(
                        state = state,
                        modifier = Modifier
                            .focusRequester(requester)
                            .testTag("TextField"),
                    )
                }
            }
            actions()
            waitForIdle()
            validate(TextFieldValue(state.text.toString(), state.selection))
        }
    }
}
