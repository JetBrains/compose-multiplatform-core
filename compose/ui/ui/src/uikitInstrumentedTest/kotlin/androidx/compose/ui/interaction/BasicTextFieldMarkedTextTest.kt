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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.findFocusedUITextInput
import androidx.compose.ui.test.runUIKitInstrumentedTest
import androidx.compose.ui.text.input.PlatformImeOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSDate
import platform.Foundation.NSMakeRange
import platform.Foundation.NSRunLoop
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.UIKit.UIView

@OptIn(ExperimentalForeignApi::class)
class BasicTextFieldMarkedTextTest {

    @Test
    fun emptyMarkedTextAfterFocusLossDoesNotCrash() =
        runUIKitInstrumentedTest(params = listOf(false, true)) { useNativeTextInput ->
            val state = TextFieldState("你好")
            val focusRequester = FocusRequester()
            lateinit var focusManager: FocusManager
            setContent {
                focusManager = LocalFocusManager.current
                Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                    BasicTextField(
                        state = state,
                        modifier = Modifier.focusRequester(focusRequester),
                        keyboardOptions = KeyboardOptions(
                            platformImeOptions = PlatformImeOptions {
                                usingNativeTextInput(useNativeTextInput)
                            }
                        ),
                    )
                }
            }
            focusRequester.requestFocus()
            waitForIdle()

            val input = assertNotNull(findFocusedUITextInput(), "No focused UITextInput")
            input.setMarkedText("ㄇㄚ", NSMakeRange(2u, 0u))
            waitForIdle()
            assertEquals("你好ㄇㄚ", state.text.toString())

            focusManager.clearFocus()

            // Clear the marked text, as UIKit may do, until the view resigns the first responder.
            val inputView = input as UIView
            val deadline = TimeSource.Monotonic.markNow() + 1.seconds
            var calls = 0
            while (inputView.isFirstResponder() && deadline.hasNotPassedNow()) {
                input.setMarkedText("", NSMakeRange(0u, 0u))
                calls++
                NSRunLoop.currentRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.001))
            }
            waitForIdle()

            assert(calls > 0) { "The view resigned before the empty marked text was sent" }
            assertFalse(inputView.isFirstResponder(), "The view should resign the first responder")
            // Focus loss commits the composition, and the late UIKit call is ignored.
            assertEquals("你好ㄇㄚ", state.text.toString())
            assertNull(state.composition)
        }
}
