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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.TextInputContainer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.findNodeWithTag
import androidx.compose.ui.test.runUIKitInstrumentedTest
import androidx.compose.ui.test.utils.findFirstDescendant
import androidx.compose.ui.test.utils.isLoupeView
import androidx.compose.ui.test.utils.up
import androidx.compose.ui.text.input.PlatformImeOptions
import androidx.compose.ui.uikit.LocalTextInputContainer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents

class TextFieldMagnifierTest {

    private val params = listOf(
        TextFieldMagnifierParam(useNativeTextInput = false) { fr -> BTF1(fr, false) },
        TextFieldMagnifierParam(useNativeTextInput = false) { fr -> BFT2(fr, false) },
        TextFieldMagnifierParam(useNativeTextInput = true) { fr -> BTF1(fr, true) },
        TextFieldMagnifierParam(useNativeTextInput = true) { fr -> BFT2(fr, true) },
    )

    private val nonNativeParams = params.filterNot { it.useNativeTextInput }

    @Test
    fun testMagnifierShownOnTouchAndHold() = runUIKitInstrumentedTest(
        params = params
    ) { factory ->
        val focusRequester = FocusRequester()
        var nativeTextInputContext: TextInputContainer? = null

        setContent {
            val currentNativeTextInputContext = LocalTextInputContainer.current
            SideEffect {
                nativeTextInputContext = currentNativeTextInputContext
            }
            Column {
                Box(Modifier.height(200.dp).fillMaxWidth())
                factory(focusRequester)
            }
        }

        focusRequester.requestFocus()

        waitForIdle()

        assertEquals(
            expected = factory.useNativeTextInput,
            actual = nativeTextInputContext?.activeSessionUsesNativeTextInput(),
            message = "Text input mode should be ${factory.textInputModeName}"
        )

        val touch = findNodeWithTag("textField").touchDown()

        waitUntil {
            findFirstDescendant { it.isLoupeView } != null
        }

        touch.up()
    }

    @Test
    fun testMagnifierHidesOnLift() = runUIKitInstrumentedTest(
        params = params
    ) { factory ->
        val focusRequester = FocusRequester()
        var nativeTextInputContext: TextInputContainer? = null

        setContent {
            val currentNativeTextInputContext = LocalTextInputContainer.current
            SideEffect {
                nativeTextInputContext = currentNativeTextInputContext
            }
            Column {
                Box(Modifier.height(200.dp).fillMaxWidth())
                factory(focusRequester)
            }
        }

        focusRequester.requestFocus()

        waitForIdle()

        assertEquals(
            expected = factory.useNativeTextInput,
            actual = nativeTextInputContext?.activeSessionUsesNativeTextInput(),
            message = "Text input mode should be ${factory.textInputModeName}"
        )

        val touch = findNodeWithTag("textField").touchDown()

        waitUntil {
            findFirstDescendant { it.isLoupeView } != null
        }

        touch.up()

        waitUntil {
            findFirstDescendant { it.isLoupeView } == null
        }
    }

    @Test
    fun testMagnifierHidesOnDragOutsideTextField() = runUIKitInstrumentedTest(
        params = nonNativeParams // magnifier is not visible but its object still remains after dragging outside text field with NITI
    ) { factory ->
        val focusRequester = FocusRequester()

        setContent {
            Column {
                Box(Modifier.height(200.dp).fillMaxWidth())
                factory(focusRequester)
            }
        }

        focusRequester.requestFocus()

        waitForIdle()

        val touch = findNodeWithTag("textField").touchDown()

        waitUntil {
            findFirstDescendant { it.isLoupeView } != null
        }

        touch.dragBy(dy = 100.dp, duration = 0.1.seconds)

        waitUntil {
            findFirstDescendant { it.isLoupeView } == null
        }

        touch.up()
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun testMagnifierPositionWithCustomDensity() = runUIKitInstrumentedTest(
        params = nonNativeParams
    ) { factory ->
        val focusRequester = FocusRequester()
        var densityOverride by mutableStateOf<Density?>(null)

        setContent {
            // Keep the field's horizontal bounds fixed when its local density changes.
            Column(Modifier.padding(start = 100.dp, end = 100.dp)) {
                Box(Modifier.height(200.dp))
                CompositionLocalProvider(
                    LocalDensity provides (densityOverride ?: LocalDensity.current)
                ) {
                    factory(focusRequester)
                }
            }
        }

        focusRequester.requestFocus()
        val (defaultX, customX) = listOf(null, Density(1.4f)).map { density ->
            densityOverride = density
            waitForIdle()

            val touch = findNodeWithTag("textField").touchDown()
            val centerX = try {
                waitUntil("Selection loupe should appear after long press") {
                    findFirstDescendant { it.isLoupeView } != null
                }

                val loupe = checkNotNull(findFirstDescendant { it.isLoupeView })
                checkNotNull(loupe.superview)
                    .convertPoint(loupe.center, toView = viewController.view)
                    .useContents { x }
            } finally {
                touch.up()
            }

            waitUntil { findFirstDescendant { it.isLoupeView } == null }
            centerX
        }

        assertEquals(defaultX, customX, absoluteTolerance = 2.0)
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun testMagnifierDragLimitWithCustomDensity() = runUIKitInstrumentedTest(
        params = nonNativeParams
    ) { factory ->
        val focusRequester = FocusRequester()
        // The loupe width hard-coded in Compose
        val loupeWidth = 115.0
        // Compose clamps the magnifier center to a quarter of its width past the field.
        val maxLoupeOverhang = loupeWidth / 4

        setContent {
            Column(Modifier.padding(start = loupeWidth.dp, end = loupeWidth.dp, top = 200.dp)) {
                CompositionLocalProvider(LocalDensity provides Density(1.4f)) {
                    factory(focusRequester)
                }
            }
        }

        focusRequester.requestFocus()
        waitForIdle()

        val field = findNodeWithTag("textField")
        val fieldRight = checkNotNull(field.frame).right.value.toDouble()
        val view = viewController.view
        val onePixelInPoints = 1.0 / checkNotNull(view.window).screen.scale

        val touch = field.touchDown()
        try {
            waitUntil { findFirstDescendant { it.isLoupeView } != null }

            fun loupeCenterX(): Double? {
                val loupe = findFirstDescendant { it.isLoupeView } ?: return null
                return checkNotNull(loupe.superview)
                    .convertPoint(loupe.center, toView = view)
                    .useContents { x }
            }

            fun dragAndAssert(dragTarget: Double, expectedLoupeX: Double) {
                fun loupeAtExpectedPosition(): Boolean {
                    val centerX = loupeCenterX() ?: return false
                    return abs(centerX - expectedLoupeX) <= onePixelInPoints
                }

                touch.dragTo(x = dragTarget.dp)
                waitForIdle()
                waitUntil("Loupe should move to x=$expectedLoupeX") {
                    loupeAtExpectedPosition()
                }
                // waitUntil is not enough, we need to be sure that it is not dragged further after
                // it is satisfied
                delay(0.2.seconds)

                assertTrue(loupeAtExpectedPosition(), "Loupe should stay at x=$expectedLoupeX")
            }

            dragAndAssert(fieldRight + maxLoupeOverhang - 10.0, fieldRight + maxLoupeOverhang - 10.0)
            dragAndAssert(fieldRight + maxLoupeOverhang + 10.0, fieldRight + maxLoupeOverhang)
        } finally {
            touch.up()
        }
    }

    private val textValue = "TEXT"
    private fun keyboardOptions(useNativeTextInput: Boolean) = KeyboardOptions(
        platformImeOptions = PlatformImeOptions {
            usingNativeTextInput(useNativeTextInput)
        }
    )

    private fun modifier(focusRequester: FocusRequester): Modifier = Modifier
        .testTag("textField")
        .height(40.dp)
        .fillMaxWidth()
        .focusRequester(focusRequester)

    @Suppress("DEPRECATION")
    @Composable
    private fun BTF1(
        focusRequester: FocusRequester,
        useNativeTextInput: Boolean
    ) = BasicTextField(
        textValue,
        onValueChange = {},
        keyboardOptions = keyboardOptions(useNativeTextInput),
        modifier = modifier(focusRequester)
    )

    @Composable
    private fun BFT2(
        focusRequester: FocusRequester,
        useNativeTextInput: Boolean
    ) {
        val state = remember { TextFieldState(textValue) }
        BasicTextField(
            state,
            keyboardOptions = keyboardOptions(useNativeTextInput),
            modifier = modifier(focusRequester)
        )
    }
}

private class TextFieldMagnifierParam(
    val useNativeTextInput: Boolean,
    private val content: @Composable (FocusRequester) -> Unit
) {
    val textInputModeName = if (useNativeTextInput) "NITI" else "non-NITI"

    @Composable
    operator fun invoke(focusRequester: FocusRequester) {
        content(focusRequester)
    }
}
