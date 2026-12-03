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

@file:Suppress("DEPRECATION")

package androidx.compose.ui.interaction

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.TextInputRange
import androidx.compose.ui.test.UIKitInstrumentedTest
import androidx.compose.ui.test.findFocusedUITextInput
import androidx.compose.ui.test.runUIKitInstrumentedTest
import androidx.compose.ui.test.utils.BasicTextFieldType
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.PlatformImeOptions
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGPoint
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectIsNull
import platform.Foundation.NSMakeRange
import platform.UIKit.UITextInputProtocol
import platform.UIKit.UITextPosition
import platform.UIKit.UITextRange
import platform.UIKit.UITextSelectionRect

/** reversed text ranges keep their selection direction */
@OptIn(ExperimentalForeignApi::class)
class TextInputReversedRangeTest {

    @Test
    fun setMarkedTextReplacesReversedSelection() = runReversedSelectionTest { state, input ->
        // ime composing over the backwards cde selection
        input.setMarkedText(markedText = "XY", selectedRange = NSMakeRange(1u, 0u))
        waitForIdle()

        assertEquals("abXYfgh", state.text, "Marked text should replace the selection")
        assertEquals(TextRange(2, 4), state.composition, "Composition should cover the marked text")
        assertEquals(TextRange(3), state.selection, "Selection should be relative to the marked text start")
        assertEquals(TextRange(2, 4), input.toTextRangeOrNull(input.markedTextRange()), "Unexpected markedTextRange")

        input.unmarkText()
        waitForIdle()

        assertEquals("abXYfgh", state.text, "Unmarked text should stay in the field")
        assertEquals(TextRange(3), state.selection, "Selection should be kept after unmarkText")
    }

    @Test
    fun selectedTextRangeOfReversedSelectionIsOrdered() = runReversedSelectionTest { state, input ->
        val selectedRange = assertNotNull(input.selectedTextRange, "No selected text range")

        assertEquals(TextRange(2, 5), input.toTextRange(selectedRange), "UIKit range should be ordered")
        assertEquals("cde", input.textInRange(selectedRange), "Unexpected selected text")
        assertEquals(TextRange(5, 2), state.selection, "Reading the selection should not change it")
    }

    @Test
    fun setSelectedTextRangeWithSameBoundsKeepsReversedSelection() = runReversedSelectionTest { state, input ->
        // uikit returns the same bounds without the selection direction
        input.setSelectedTextRange(input.selectedTextRange)
        waitForIdle()

        assertEquals(TextRange(5, 2), state.selection, "Same bounds should keep the reversed selection")
        assertEquals("abcdefgh", state.text, "Text should not change")

        // a new reversed range keeps its direction so compare the bounds
        input.setSelectedTextRange(input.textRange(TextRange(1, 3)))
        waitForIdle()

        val selection = state.selection
        assertEquals(TextRange(1, 3), TextRange(selection.min, selection.max), "A new range should replace the selection")
    }

    @Test
    fun floatingCursorStartsAtReversedSelectionStart() = runReversedSelectionTest { state, input ->
        // the floating cursor starts at the first selected offset
        val point = CGPointMake(10.0, 10.0)
        input.beginFloatingCursorAtPoint(point)
        input.updateFloatingCursorAtPoint(point)
        input.endFloatingCursor()
        waitForIdle()

        val uiKitSelectionStart = 2
        assertEquals(TextRange(uiKitSelectionStart), state.selection, "Floating cursor should start at the selection start")
    }

    @Test
    fun characterRangeAtPointIsOrderedForReversingTransformation() = runReversingTransformationTest(
        usingNativeTextInput = true,
    ) { _, input ->
        val point = input.pointOverTransformedTextStart()

        // the transformed word maps to the original def text
        val range = assertNotNull(input.characterRangeAtPoint(point), "No character range at point")
        assertEquals(TextRange(4, 7), input.toTextRange(range), "Character range should be ordered")
        assertEquals("def", input.textInRange(range), "Unexpected text of the character range")

        // the position stays within the returned range
        val position = assertNotNull(
            input.closestPositionToPoint(point, withinRange = range),
            "No position within the character range"
        )
        val offset = input.offsetFromPosition(input.beginningOfDocument, toPosition = position).toInt()
        assertTrue(offset in 4..7, "Position $offset should be within the character range")
    }

    @Test
    fun selectionRectsAreOrderedForReversingTransformation() = runReversingTransformationTest(
        usingNativeTextInput = true,
    ) { _, input ->
        // the original abc range maps to reversed transformed offsets
        val range = input.textRange(TextRange(0, 3))

        val rects = input.selectionRectsForRange(range).map { (it as UITextSelectionRect).rect }
        assertTrue(rects.isNotEmpty(), "Selected text should have selection rects")
        rects.forEach { rect ->
            rect.useContents {
                assertTrue(size.width > 0.0, "Selection rect should have a positive width: $this")
            }
        }

        val firstRect = input.firstRectForRange(range)
        assertTrue(!CGRectIsNull(firstRect), "First rect should not be null")
        firstRect.useContents {
            assertTrue(size.width > 0.0, "First rect should have a positive width: $this")
        }
    }

    @Test
    fun closestPositionToPointWithinReversedRangeDoesNotCrash() = runReversedSelectionTest(
        usingNativeTextInput = true,
    ) { _, input ->
        val point = CGPointMake(1.0, 1.0)
        val reversedRange = TextInputRange(start = 5, end = 2)

        val position = assertNotNull(
            input.closestPositionToPoint(point, withinRange = reversedRange),
            "No position within the range"
        )
        val offset = input.offsetFromPosition(input.beginningOfDocument, toPosition = position).toInt()
        assertTrue(offset in 2..5, "Position $offset should be within the range")
    }

    /** runs the block with a backwards cde selection */
    private fun runReversedSelectionTest(
        usingNativeTextInput: Boolean? = null,
        block: UIKitInstrumentedTest.(TestTextFieldState, UITextInputProtocol) -> Unit
    ) {
        val nativeInputOptions = usingNativeTextInput?.let(::listOf) ?: listOf(false, true)
        for (textFieldType in BasicTextFieldType.entries) {
            for (nativeInput in nativeInputOptions) {
                runUIKitInstrumentedTest {
                    val state = TestTextFieldState("abcdefgh", TextRange(5, 2), textFieldType)
                    setTextFieldContent(state, nativeInput)
                    assertEquals(
                        TextRange(5, 2),
                        state.selection,
                        "The selection should stay reversed after focus"
                    )
                    block(state, assertNotNull(findFocusedUITextInput()))
                }
            }
        }
    }

    /** runs the block with reversed text and offset mapping */
    private fun runReversingTransformationTest(
        usingNativeTextInput: Boolean? = null,
        block: UIKitInstrumentedTest.(TestTextFieldState, UITextInputProtocol) -> Unit
    ) {
        val nativeInputOptions = usingNativeTextInput?.let(::listOf) ?: listOf(false, true)
        for (nativeInput in nativeInputOptions) {
            runUIKitInstrumentedTest {
                val state = TestTextFieldState("abc def", TextRange(0), BasicTextFieldType.V1)
                setTextFieldContent(state, nativeInput, ReversingVisualTransformation)
                block(state, assertNotNull(findFocusedUITextInput()))
            }
        }
    }

    private fun UIKitInstrumentedTest.setTextFieldContent(
        state: TestTextFieldState,
        nativeInput: Boolean,
        visualTransformation: VisualTransformation = VisualTransformation.None,
    ) {
        val focusRequester = FocusRequester()
        val keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            platformImeOptions = PlatformImeOptions { usingNativeTextInput(nativeInput) }
        )
        setContent {
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                when (state.textFieldType) {
                    BasicTextFieldType.V1 -> BasicTextField(
                        value = state.v1Value.value,
                        onValueChange = { state.v1Value.value = it },
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                        keyboardOptions = keyboardOptions,
                        visualTransformation = visualTransformation,
                    )
                    BasicTextFieldType.V2 -> BasicTextField(
                        state = state.v2State,
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                        keyboardOptions = keyboardOptions,
                    )
                }
            }
            LaunchedEffect(Unit) { focusRequester.requestFocus() }
        }
        waitForIdle()
    }

    /** point over the first transformed character */
    private fun UITextInputProtocol.pointOverTransformedTextStart(): CValue<CGPoint> {
        // the original end is the reversed text start
        val caret = caretRectForPosition(endOfDocument)
        return caret.useContents {
            CGPointMake(origin.x + size.width / 2 + 2.0, origin.y + size.height / 2)
        }
    }

    private fun UITextInputProtocol.textRange(range: TextRange): UITextRange {
        val start = positionFromPosition(beginningOfDocument, range.start.toLong())!!
        val end = positionFromPosition(beginningOfDocument, range.end.toLong())!!
        return textRangeFromPosition(start, end)!!
    }

    private fun UITextInputProtocol.offset(position: UITextPosition): Int =
        offsetFromPosition(beginningOfDocument, toPosition = position).toInt()

    private fun UITextInputProtocol.toTextRange(range: UITextRange): TextRange =
        TextRange(offset(range.start), offset(range.end))

    private fun UITextInputProtocol.toTextRangeOrNull(range: UITextRange?): TextRange? =
        range?.let { toTextRange(it) }

    /** reverses the text and every mapped range */
    private object ReversingVisualTransformation : VisualTransformation {
        override fun filter(text: AnnotatedString): TransformedText {
            val length = text.length
            return TransformedText(
                AnnotatedString(text.text.reversed()),
                object : OffsetMapping {
                    override fun originalToTransformed(offset: Int): Int = length - offset
                    override fun transformedToOriginal(offset: Int): Int = length - offset
                }
            )
        }
    }

    private class TestTextFieldState(
        text: String,
        selection: TextRange,
        val textFieldType: BasicTextFieldType,
    ) {
        val v1Value = mutableStateOf(TextFieldValue(text, selection))
        val v2State = TextFieldState(text, selection)

        val text: String
            get() = when (textFieldType) {
                BasicTextFieldType.V1 -> v1Value.value.text
                BasicTextFieldType.V2 -> v2State.text.toString()
            }

        val selection: TextRange
            get() = when (textFieldType) {
                BasicTextFieldType.V1 -> v1Value.value.selection
                BasicTextFieldType.V2 -> v2State.selection
            }

        val composition: TextRange?
            get() = when (textFieldType) {
                BasicTextFieldType.V1 -> v1Value.value.composition
                BasicTextFieldType.V2 -> v2State.composition
            }
    }
}
