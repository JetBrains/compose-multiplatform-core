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

package androidx.compose.ui.keyboard

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.TextInputPosition
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.UIKitInstrumentedTest
import androidx.compose.ui.test.findAllUITextInputViews
import androidx.compose.ui.test.findNodeWithTag
import androidx.compose.ui.test.utils.BasicTextFieldType
import androidx.compose.ui.test.utils.TestTextField
import androidx.compose.ui.test.utils.TestTextFieldState
import androidx.compose.ui.test.utils.runTextFieldTest
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.PlatformImeOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.NativeTextInputView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSSelectorFromString
import platform.UIKit.UITextAutocorrectionType
import platform.UIKit.UITextContentTypePassword
import platform.UIKit.UITextGranularity
import platform.UIKit.UITextInputProtocol
import platform.UIKit.UITextSpellCheckingType
import platform.UIKit.UITextStorageDirectionForward
import platform.UIKit.UIView

internal class SecureTextFieldSuggestionsTest {
    private companion object {
        private const val PASSWORD = "correct horse battery"
        private const val SECURE_FIELD_TAG = "securePasswordField"
        private val LAST_WORD_START = PASSWORD.lastIndexOf(' ') + 1
    }

    @Test
    fun testSecureInputViewDisablesAutocorrectionAndSpellChecking() =
        runTextFieldTest { _, usingNativeTextInput, textFieldType ->
            setFocusedSecurePasswordField(usingNativeTextInput, textFieldType)

            val input = findSecurePasswordInput() as UITextInputProtocol
            val variation = "$textFieldType, nativeInput=$usingNativeTextInput"

            assertTrue(
                input.isSecureTextEntry(),
                "$variation: expected a secure text entry field"
            )
            assertEquals(
                UITextAutocorrectionType.UITextAutocorrectionTypeNo,
                input.autocorrectionType,
                "$variation: expected autocorrectionType No"
            )
            assertEquals(
                UITextSpellCheckingType.UITextSpellCheckingTypeNo,
                input.spellCheckingType,
                "$variation: expected spellCheckingType No"
            )
        }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun testSecureInputViewDoesNotOfferTextReplacement() =
        runTextFieldTest(usingNativeTextInput = true) { _, _, textFieldType ->
            setFocusedSecurePasswordField(nativeInput = true, textFieldType)

            val view = findSecurePasswordInput()

            assertFalse(
                view.canPerformAction(NSSelectorFromString("replace:"), withSender = null),
                "$textFieldType: a secure field must not offer the Replace… action"
            )
        }

    @Test
    fun testSecureInputViewSelectActionSelectsTheWholeField() =
        runTextFieldTest(usingNativeTextInput = true) { _, _, textFieldType ->
            setFocusedSecurePasswordField(nativeInput = true, textFieldType)

            val view = findSecurePasswordInput()
            val input = view as UITextInputProtocol

            val endPosition = input.endOfDocument
            input.setSelectedTextRange(
                input.textRangeFromPosition(endPosition, endPosition)
            )

            val nativeTextInputView = view as NativeTextInputView
            nativeTextInputView.select(sender = null)

            val selectedRange = assertNotNull(input.selectedTextRange)
            assertEquals(
                PASSWORD,
                input.textInRange(selectedRange),
                "$textFieldType: the Select action must select the whole field"
            )
            assertEquals(
                0L,
                input.offsetFromPosition(input.beginningOfDocument, selectedRange.start),
                "$textFieldType: the Select action must start at the document beginning"
            )
        }

    @Test
    fun testSecureInputViewWordGranularityCoversTheWholeField() =
        runTextFieldTest { _, usingNativeTextInput, textFieldType ->
            setFocusedSecurePasswordField(usingNativeTextInput, textFieldType)

            val view = findSecurePasswordInput()
            val input = view as UITextInputProtocol
            val variation = "$textFieldType, nativeInput=$usingNativeTextInput"

            val wordRange = assertNotNull(
                input.tokenizer().rangeEnclosingPosition(
                    position = TextInputPosition(10), // inside "horse"
                    withGranularity = UITextGranularity.UITextGranularityWord,
                    inDirection = UITextStorageDirectionForward
                ),
                "$variation: expected a word-granularity range"
            )
            assertEquals(
                PASSWORD,
                input.textInRange(wordRange),
                "$variation: the word granularity must cover the whole field"
            )
        }

    @Test
    fun testDoubleTapInSecureFieldSelectsTheWholeField() =
        runTextFieldTest(usingNativeTextInput = true) { _, _, textFieldType ->
            val focusRequester = FocusRequester()
            val state = TestTextFieldState(
                text = PASSWORD,
                textFieldType = textFieldType
            )

            setContent {
                Box(Modifier.fillMaxSize()) {
                    @Suppress("DEPRECATION")
                    TestTextField(
                        state = state,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .focusRequester(focusRequester)
                            .testTag(SECURE_FIELD_TAG)
                            .padding(16.dp),
                        keyboardOptions = securePasswordKeyboardOptions(nativeInput = true),
                        visualTransformation = PasswordVisualTransformation(),
                    )
                }

                LaunchedEffect(focusRequester) {
                    focusRequester.requestFocus()
                }
            }

            waitUntil("The secure password field should be focused.") {
                findAllUITextInputViews().any { it.isFirstResponder }
            }

            findNodeWithTag(SECURE_FIELD_TAG).warmUpMultiTap()
            findNodeWithTag(SECURE_FIELD_TAG).multiTapCharacter(
                offset = LAST_WORD_START + 3,
                count = 2,
            )
            waitForIdle()

            assertEquals(
                TextRange(0, PASSWORD.length),
                state.selection,
                "$textFieldType: a double tap must select the whole field"
            )
        }

    private fun UIKitInstrumentedTest.setFocusedSecurePasswordField(
        nativeInput: Boolean,
        textFieldType: BasicTextFieldType
    ) {
        val focusRequester = FocusRequester()
        val state = TestTextFieldState(
            text = PASSWORD,
            textFieldType = textFieldType
        )

        setContent {
            Box(Modifier.fillMaxSize()) {
                @Suppress("DEPRECATION")
                TestTextField(
                    state = state,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .focusRequester(focusRequester)
                        .padding(16.dp),
                    keyboardOptions = securePasswordKeyboardOptions(nativeInput),
                    visualTransformation = PasswordVisualTransformation(),
                )
            }

            LaunchedEffect(focusRequester) {
                focusRequester.requestFocus()
            }
        }

        waitUntil("$textFieldType: the secure password field should be focused.") {
            findAllUITextInputViews().any { it.isFirstResponder }
        }
    }

    private fun securePasswordKeyboardOptions(nativeInput: Boolean) = KeyboardOptions(
        keyboardType = KeyboardType.Password,
        platformImeOptions = PlatformImeOptions {
            textContentType(UITextContentTypePassword)
            isSecureTextEntry(true)
            usingNativeTextInput(nativeInput)
        }
    )

    private fun UIKitInstrumentedTest.findSecurePasswordInput(): UIView {
        val matching = findAllUITextInputViews().filter {
            (it as UITextInputProtocol).textContentType == UITextContentTypePassword
        }
        assertEquals(
            1,
            matching.size,
            "Expected exactly one secure password input view, found ${matching.size}."
        )
        return matching.single()
    }
}
