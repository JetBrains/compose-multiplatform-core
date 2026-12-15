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
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSSelectorFromString
import platform.UIKit.UITextAutocorrectionType
import platform.UIKit.UITextInputProtocol
import platform.UIKit.UITextSpellCheckingType
import platform.UIKit.UIView

internal class SecureTextEntryTest {

    @Test
    fun testSecureTextEntryDisablesAutocorrectionAndSpellChecking() =
        runTextFieldTest { _, usingNativeTextInput, textFieldType ->
            setSecureTextFieldContent(usingNativeTextInput, textFieldType)
            val input = assertNotNull(findSecureTextField() as? UITextInputProtocol)
            val variation = "$textFieldType, nativeInput=$usingNativeTextInput"
            assertEquals(
                UITextAutocorrectionType.UITextAutocorrectionTypeNo,
                input.autocorrectionType,
                "autocorrectionType, $variation"
            )
            assertEquals(
                UITextSpellCheckingType.UITextSpellCheckingTypeNo,
                input.spellCheckingType,
                "spellCheckingType, $variation"
            )
        }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun testSecureTextEntryDoesNotOfferReplaceAction() =
        runTextFieldTest(usingNativeTextInput = true) { _, _, textFieldType ->
            setSecureTextFieldContent(
                nativeInput = true,
                textFieldType = textFieldType,
                selection = TextRange(LAST_WORD_START, TEXT.length)
            )
            assertFalse(
                findSecureTextField()
                    .canPerformAction(NSSelectorFromString("replace:"), withSender = null),
                "$textFieldType: a secure field must not offer the Replace… action"
            )
        }

    @Test
    fun testDoubleTapInSecureTextEntrySelectsAllText() =
        runTextFieldTest(usingNativeTextInput = true) { _, _, textFieldType ->
            val state = setSecureTextFieldContent(nativeInput = true, textFieldType = textFieldType)

            findNodeWithTag(TAG).warmUpMultiTap()
            findNodeWithTag(TAG).multiTapCharacter(offset = LAST_WORD_START + 3, count = 2)
            waitForIdle()
            assertEquals(
                TextRange(0, TEXT.length),
                state.selection,
                "$textFieldType: a double tap must select the whole field"
            )
        }

    private fun UIKitInstrumentedTest.setSecureTextFieldContent(
        nativeInput: Boolean,
        textFieldType: BasicTextFieldType,
        selection: TextRange = TextRange(TEXT.length),
    ): TestTextFieldState {
        val focusRequester = FocusRequester()
        val state = TestTextFieldState(
            text = TEXT,
            selection = selection,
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
                        .testTag(TAG)
                        .padding(16.dp),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        platformImeOptions = PlatformImeOptions {
                            isSecureTextEntry(true)
                            usingNativeTextInput(nativeInput)
                        }
                    ),
                    outputTransformation = OutputTransformation {
                        replace(0, length, "*".repeat(length))
                    },
                    visualTransformation = PasswordVisualTransformation(),
                )
            }

            LaunchedEffect(focusRequester) {
                focusRequester.requestFocus()
            }
        }
        waitUntil("The secure field should be focused.") {
            findAllUITextInputViews().any { it.isFirstResponder }
        }
        return state
    }

    private fun UIKitInstrumentedTest.findSecureTextField(): UIView =
        assertNotNull(findAllUITextInputViews().firstOrNull())

    private companion object {
        const val TAG = "secureTextField"
        const val TEXT = "because because becasue"
        val LAST_WORD_START = TEXT.lastIndexOf(' ') + 1
    }
}
