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

package androidx.compose.ui.platform

import androidx.compose.ui.SkikoComposeTestBase
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.input.BackspaceCommand
import androidx.compose.ui.text.input.CommitTextCommand
import androidx.compose.ui.text.input.EditCommand
import androidx.compose.ui.text.input.EditingBuffer
import androidx.compose.ui.text.input.SetComposingTextCommand
import androidx.compose.ui.text.input.SetSelectionCommand
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.input.key.InternalKeyEvent
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.events.beforeInput
import androidx.compose.ui.events.beforeInputWithDataTransfer
import androidx.compose.ui.events.compositionEnd
import androidx.compose.ui.events.compositionStart
import androidx.compose.ui.events.keyEvent
import androidx.compose.ui.events.setFirstRange
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.w3c.dom.events.InputEvent
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.UIEvent

// There is a helper for testing:
// - Run the mpp demo in a browser
// - then open http://localhost:8080/input-events/ - you can type in the input and see the events received by it.
// The events logs can be helpful when writing the tests.
// Note: the order of events is different in different browsers (at least for Composite input).
// So try in all of them, and also in mobile browsers :D
class NativeInputEventsProcessorTest : SkikoComposeTestBase() {

    /**
     * A mock implementation of ComposeCommandCommunicator for testing
     */
    private open class MockComposeCommandCommunicator(
        startingTextFieldValue: TextFieldValue = TextFieldValue("")
    ) : ComposeCommandCommunicator {

        private val editingBuffer = EditingBuffer(
            text = startingTextFieldValue.annotatedString,
            selection = startingTextFieldValue.selection
        )

        val editCommands = mutableListOf<EditCommand>()
        val keyboardEvents = mutableListOf<KeyEvent>()

        private val fontFamilyResolver = createFontFamilyResolver()

        override fun sendEditCommand(commands: List<EditCommand>) {
            editCommands.addAll(commands)
            commands.forEach { it.applyTo(editingBuffer) }
        }

        override fun sendKeyboardEvent(keyboardEvent: KeyEvent): Boolean {
            keyboardEvents.add(keyboardEvent)
            return true
        }

        @Suppress("INVISIBLE_REFERENCE")
        fun currentTextFieldValue(): TextFieldValue {
            return TextFieldValue(
                text = editingBuffer.toString(),
                selection = TextRange(editingBuffer.selectionStart, editingBuffer.selectionEnd)
            )
        }
    }

    /**
     * A test implementation of NativeInputEventsProcessor that allows controlling when checkpoints are run
     */
    private class TestNativeInputEventsProcessor(
        composeSender: ComposeCommandCommunicator
    ) : NativeInputEventsProcessor(composeSender) {

        override fun scheduleCheckpoint() {
            isCheckpointScheduled = true
        }

        fun manuallyRunCheckpoint(currentTextFieldValue: TextFieldValue) {
            isCheckpointScheduled = false
            runCheckpoint(currentTextFieldValue)
        }
    }

    @Test
    fun testCheckpointScheduling() {
        val communicator = MockComposeCommandCommunicator()
        val processor = TestNativeInputEventsProcessor(communicator)
        assertFalse(processor.isCheckpointScheduled)

        processor.registerEvent(keyEvent("a"))
        assertTrue(processor.isCheckpointScheduled)

        processor.isCheckpointScheduled = false
        val compositionEvent = compositionStart()
        processor.registerEvent(compositionEvent)
        assertTrue(processor.isCheckpointScheduled)

        processor.isCheckpointScheduled = false
        processor.registerEvent(beforeInput("insertText", "") as InputEvent)
        assertTrue(processor.isCheckpointScheduled)

        assertEquals(3, processor.getCollectedEvents().size)
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())
        assertEquals(0, processor.getCollectedEvents().size)
    }

    @Test
    fun testKeyArrowEventProcessing() {
        val communicator = MockComposeCommandCommunicator()
        val processor = TestNativeInputEventsProcessor(communicator)

        processor.registerEvent(keyEvent("ArrowLeft"))
        processor.registerEvent(keyEvent("ArrowLeft", type = "keyup"))
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        assertEquals(1, communicator.keyboardEvents.size)
        val composeKeyEvent = communicator.keyboardEvents[0].nativeKeyEvent as InternalKeyEvent
        assertEquals("ArrowLeft", (composeKeyEvent.nativeEvent as KeyboardEvent).key)
    }

    @Test
    fun testCompositionEndEventProcessing() {
        val communicator = MockComposeCommandCommunicator()
        val processor = TestNativeInputEventsProcessor(communicator)

        processor.registerEvent(compositionEnd("test"))
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        assertEquals(1, communicator.editCommands.size)
        val command = communicator.editCommands[0]
        assertTrue(command is CommitTextCommand)
        assertEquals("test", command.text)
    }

    @Test
    fun testInsertText() {
        val communicator = MockComposeCommandCommunicator(
            TextFieldValue("qwerty", selection = TextRange( 6))
        )
        val processor = TestNativeInputEventsProcessor(communicator)

        processor.registerEvent(beforeInput("insertText", "a") as InputEvent)
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        assertEquals(1, communicator.editCommands.size)
        val command = communicator.editCommands[0]
        assertTrue(command is CommitTextCommand)
        assertEquals("a", command.text)

        assertEquals("qwertya", communicator.currentTextFieldValue().text)
    }

    @Test
    fun testInsertText_with_deleteContentBackward() {
        val communicator = MockComposeCommandCommunicator(
            TextFieldValue("test", selection = TextRange( 4))
        )
        val processor = TestNativeInputEventsProcessor(communicator)

        processor.registerEvent(
            beforeInput("insertText", "a").asInputEventExt().apply {
                setFirstRange(3, 4)
            }
        )
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        assertEquals(2, communicator.editCommands.size)
        val command1 = communicator.editCommands[0]
        assertTrue(command1 is SetSelectionCommand)
        assertEquals(3, command1.start)
        assertEquals(4, command1.end)

        val command2 = communicator.editCommands[1]
        assertTrue(command2 is CommitTextCommand)
        assertEquals("a", command2.text)

        assertEquals("tesa", communicator.currentTextFieldValue().text)
    }

    @Test
    fun testDeleteContentBackward() {
        val communicator = MockComposeCommandCommunicator(
            TextFieldValue("test", selection = TextRange( 4))
        )
        val processor = TestNativeInputEventsProcessor(communicator)

        processor.registerEvent(
            beforeInput("deleteContentBackward", "").asInputEventExt().apply {
                setFirstRange(3, 4)
            }
        )
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        assertEquals(2, communicator.editCommands.size)
        val command = communicator.editCommands[0]
        assertTrue(command is SetSelectionCommand)
        assertEquals(3, command.start)
        assertEquals(4, command.end)

        assertEquals("tes", communicator.currentTextFieldValue().text)
    }

    @Test
    fun testInsertText_collapsed_target_range_pins_the_insertion_point() {
        // see https://youtrack.jetbrains.com/issue/CMP-10753
        // The browser applies the edit natively and moves the DOM caret, which could reach Compose
        // as a selection change before the collected events are processed.
        // The collapsed target range reported by the browser must win over the drifted caret.
        val communicator = MockComposeCommandCommunicator(
            TextFieldValue("Text line 0 \nText line 1", selection = TextRange(12))
        )
        val processor = TestNativeInputEventsProcessor(communicator)

        processor.registerEvent(
            beforeInput("insertText", "is").asInputEventExt().apply {
                setFirstRange(12, 12)
            }
        )

        // the caret has drifted while the event was waiting for the checkpoint
        communicator.sendEditCommand(listOf(SetSelectionCommand(14, 14)))
        communicator.editCommands.clear()

        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        assertEquals(2, communicator.editCommands.size)
        val selectionCommand = communicator.editCommands[0]
        assertTrue(selectionCommand is SetSelectionCommand)
        assertEquals(12, selectionCommand.start)
        assertEquals(12, selectionCommand.end)

        assertEquals("Text line 0 is\nText line 1", communicator.currentTextFieldValue().text)
    }

    @Test
    fun testInsertCompositionText() {
        val communicator = MockComposeCommandCommunicator()
        val processor = TestNativeInputEventsProcessor(communicator)

        processor.registerEvent(beforeInput("insertCompositionText", "test") as InputEvent)
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        // Verify that the input event was processed and sent to the communicator
        assertEquals(1, communicator.editCommands.size)
        val command = communicator.editCommands[0]
        assertTrue(command is SetComposingTextCommand)
        assertEquals("test", command.text)

        assertEquals("test", communicator.currentTextFieldValue().text)
    }

    @Test
    fun when_NonCollapsedSelection_And_Backspace_Pressed_then_deleteContentBackward_is_ignored() {
        val communicator = MockComposeCommandCommunicator()
        val processor = TestNativeInputEventsProcessor(communicator)

        val backspaceEvent = keyEvent(
            key = "Backspace",
            code = "Backspace",
            type = "keydown"
        )
        processor.registerEvent(backspaceEvent)

        processor.registerEvent(
            beforeInput("deleteContentBackward", null).asInputEventExt().apply {
                setFirstRange(3, 4)
            }
        )
        processor.manuallyRunCheckpoint(TextFieldValue("test", selection = TextRange(3, 4)))

        assertEquals(0, communicator.keyboardEvents.size, "Backspace is not processed by compose")
        assertEquals(2, communicator.editCommands.size)
    }

    @Test
    fun testInsertReplacementText() {
        val communicator = MockComposeCommandCommunicator(
            TextFieldValue("test text", selection = TextRange( 9))
        )
        val processor = TestNativeInputEventsProcessor(communicator)

        processor.registerEvent(
            beforeInput("insertReplacementText", "replacement").asInputEventExt().apply {
                setFirstRange(5, 9)
            }
        )

        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())
        assertEquals(2, communicator.editCommands.size)

        val deleteCommand = communicator.editCommands[0]
        assertTrue(deleteCommand is SetSelectionCommand)
        assertEquals(5, deleteCommand.start)
        assertEquals(9, deleteCommand.end)

        val commitCommand = communicator.editCommands[1]
        assertTrue(commitCommand is CommitTextCommand)
        assertEquals("replacement", commitCommand.text)

        assertEquals("test replacement", communicator.currentTextFieldValue().text)
    }

    @Test
    fun testInsertReplacementTextWithDataTransfer() {
        val receivedCommands = mutableListOf<EditCommand>()
        val communicator = object : ComposeCommandCommunicator {
            override fun sendEditCommand(commands: List<EditCommand>) {
                receivedCommands.addAll(commands)
            }

            override fun sendKeyboardEvent(keyboardEvent: KeyEvent): Boolean = false
        }

        val processor = TestNativeInputEventsProcessor(communicator)

        processor.registerEvent(
            beforeInputWithDataTransfer("insertReplacementText", null, 5, 9, "hinting").asInputEventExt()
        )

        processor.manuallyRunCheckpoint(TextFieldValue("test text", selection = TextRange(9)))
        assertEquals(2, receivedCommands.size)

        val selectionCommand = receivedCommands[0]
        assertTrue(selectionCommand is SetSelectionCommand)
        assertEquals(5, selectionCommand.start)
        assertEquals(9, selectionCommand.end)

        val commitCommand = receivedCommands[1]
        assertTrue(commitCommand is CommitTextCommand)
        assertEquals("hinting", commitCommand.text)
    }

    @Test
    fun testAccentDialogInteraction() {
        val communicator = MockComposeCommandCommunicator()
        val processor = TestNativeInputEventsProcessor(communicator)

        // 1. Simulate a key being long-pressed (e.g., 'e' key)
        // First keydown without repeat
        processor.registerEvent(
            event = keyEvent(key = "e", type = "keydown", repeat = false)
        )
        // the first keydown is followed by the insertText
        processor.registerEvent(beforeInput("insertText", "e") as InputEvent)
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        assertEquals(1, communicator.editCommands.size)
        assertEquals(0, communicator.keyboardEvents.size)

        // Several keydown events with repeat=true to simulate long press
        repeat(3) {
            processor.registerEvent(
                event = keyEvent(key = "e", type = "keydown", repeat = true)
            )
            processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())
        }

        assertEquals(1, communicator.editCommands.size)
        assertEquals(0, communicator.keyboardEvents.size)

        processor.registerEvent(keyEvent(key = "e", type = "keyup"))
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        assertEquals(1, communicator.editCommands.size)
        assertEquals(0, communicator.keyboardEvents.size)

        // 2. Simulate selecting an accent by pressing a number key (e.g., '2' for é)
        processor.registerEvent(event = keyEvent(key = "2", code = "Digit2"))

        // 3. Simulate the input event for the accented character
        processor.registerEvent(
            beforeInput("insertText", "é").asInputEventExt().apply {
                setFirstRange(0, 1)
            }
        )

        // Process the events
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        // First check that keydown events were forwarded
        // We expect only non-repeat keydown events to be forwarded
        assertEquals(3, communicator.editCommands.size)
        assertEquals(0, communicator.keyboardEvents.size)

        val commitCommand1 = communicator.editCommands[0]
        assertTrue(commitCommand1 is CommitTextCommand)
        assertEquals("e", commitCommand1.text)

        val deleteCommand = communicator.editCommands[1]
        assertTrue(deleteCommand is SetSelectionCommand)
        assertEquals(0, deleteCommand.start)
        assertEquals(1, deleteCommand.end)

        val commitCommand2 = communicator.editCommands[2]
        assertTrue(commitCommand2 is CommitTextCommand)
        assertEquals("é", commitCommand2.text)

        assertEquals("é", communicator.currentTextFieldValue().text)
    }

    @Test
    fun testAccentDialogInteractionWithMouseSelection() {
        val communicator = MockComposeCommandCommunicator()
        val processor = TestNativeInputEventsProcessor(communicator)

        // 1. Simulate a key being long-pressed (e.g., 'e' key)
        // First keydown without repeat
        processor.registerEvent(
            event = keyEvent(key = "e", type = "keydown", repeat = false)
        )
        // the first keydown is followed by the insertText
        processor.registerEvent(beforeInput("insertText", "e") as InputEvent)
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        assertEquals(1, communicator.editCommands.size)
        assertEquals(0, communicator.keyboardEvents.size)

        // Several keydown events with repeat=true to simulate long press
        repeat(3) {
            processor.registerEvent(
                event = keyEvent(key = "e", type = "keydown", repeat = true)
            )
            processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())
        }

        assertEquals(1, communicator.editCommands.size)
        assertEquals(0, communicator.keyboardEvents.size)

        // Key up event when the accent dialog appears
        processor.registerEvent(keyEvent(key = "e", type = "keyup"))
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        assertEquals(1, communicator.editCommands.size)
        assertEquals(0, communicator.keyboardEvents.size)

        // 2. Simulate choosing 'é' from the accent dialogues using a mouse, so no keydown events here
        processor.registerEvent(
            beforeInput("insertText", "è").asInputEventExt().apply {
                // to replace `e`
                setFirstRange(0, 1)
            },
        )

        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        assertEquals(3, communicator.editCommands.size)
        assertEquals(0, communicator.keyboardEvents.size)

        val commitCommand1 = communicator.editCommands[0]
        assertTrue(commitCommand1 is CommitTextCommand)
        assertEquals("e", commitCommand1.text)

        val deleteCommand = communicator.editCommands[1]
        assertTrue(deleteCommand is SetSelectionCommand)
        assertEquals(0, deleteCommand.start)
        assertEquals(1, deleteCommand.end)

        val commitCommand2 = communicator.editCommands[2]
        assertTrue(commitCommand2 is CommitTextCommand)
        assertEquals("è", commitCommand2.text)

        assertEquals("è", communicator.currentTextFieldValue().text)
    }

    @Test
    fun testAccentDialogInteractionWithKeyboardNavigation() {
        val communicator = MockComposeCommandCommunicator()
        val processor = TestNativeInputEventsProcessor(communicator)

        // 1. Simulate a key being long-pressed (e.g., 'e' key)
        // First keydown without repeat
        processor.registerEvent(
            event = keyEvent(key = "e", type = "keydown", repeat = false)
        )
        // the first keydown is followed by the insertText
        processor.registerEvent(beforeInput("insertText", "e") as InputEvent)
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        assertEquals(1, communicator.editCommands.size)
        assertEquals(0, communicator.keyboardEvents.size)

        // Several keydown events with repeat=true to simulate long press
        repeat(3) {
            processor.registerEvent(
                event = keyEvent(key = "e", type = "keydown", repeat = true)
            )
            processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())
        }

        assertEquals(1, communicator.editCommands.size)
        assertEquals(0, communicator.keyboardEvents.size)

        // Key up event when the accent dialog appears
        processor.registerEvent(keyEvent(key = "e", type = "keyup"))
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        assertEquals(1, communicator.editCommands.size)
        assertEquals(0, communicator.keyboardEvents.size)

        // 2. Simulate arrow navigation through accent options
        processor.registerEvent(keyEvent(key = "ArrowRight", code = "ArrowRight", isComposing = true))
        processor.registerEvent(
            beforeInput("insertText", "è", isComposing = true).asInputEventExt().apply {
                setFirstRange(0, 1)
            }
        )
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())
        assertEquals(3, communicator.editCommands.size)
        assertEquals(0, communicator.keyboardEvents.size)

        processor.registerEvent(keyEvent(key = "ArrowRight", code = "ArrowRight", isComposing = true))
        processor.registerEvent(
            beforeInput("insertCompositionText", "é").asInputEventExt().apply {
                setFirstRange(0, 1)
            }
        )

        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())
        assertEquals(5, communicator.editCommands.size)
        assertEquals(0, communicator.keyboardEvents.size)

        processor.registerEvent(keyEvent(key = "ArrowRight", code = "ArrowRight", isComposing = true))
        processor.registerEvent(
            beforeInput("insertCompositionText", "ê").asInputEventExt().apply {
                setFirstRange(0, 1)
            }
        )

        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())
        assertEquals(7, communicator.editCommands.size)
        assertEquals(0, communicator.keyboardEvents.size)

        // Press ArrowLeft once to move back left
        processor.registerEvent(keyEvent(key = "ArrowLeft", code = "ArrowLeft", isComposing = true))
        processor.manuallyRunCheckpoint(TextFieldValue())

        processor.manuallyRunCheckpoint(TextFieldValue())
        assertEquals(7, communicator.editCommands.size)
        assertEquals(0, communicator.keyboardEvents.size)

        processor.registerEvent(
            beforeInput("insertCompositionText", "é").asInputEventExt().apply {
                setFirstRange(0, 1)
            }
        )

        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())
        assertEquals(9, communicator.editCommands.size)
        assertEquals(0, communicator.keyboardEvents.size)

        // 3. Press Enter to confirm selection
        processor.registerEvent(keyEvent(key = "Enter", code = "Enter"))

        // 4. Simulate the input event for the selected accented character
        processor.registerEvent(
            beforeInput("insertCompositionText", "é").asInputEventExt().apply {
                setFirstRange(0, 1)
            }
        )

        processor.registerEvent(compositionEnd("é"))
        processor.manuallyRunCheckpoint(TextFieldValue("e"))

        assertEquals(12, communicator.editCommands.size)
        assertEquals(0, communicator.keyboardEvents.size)

        assertTrue(communicator.editCommands[11] is CommitTextCommand)
        assertEquals("é", (communicator.editCommands[11] as CommitTextCommand).text)

        assertEquals("é", communicator.currentTextFieldValue().text)
    }

    @Test
    fun testDeleteContentBackward_with_non_collapsed_selection() {
        // Create a TextFieldValue with a non-collapsed selection
        val textFieldValue = TextFieldValue(
            text = "example text",
            selection = TextRange(2, 7) // Selection from "a" to "e" in "example"
        )
        val communicator = MockComposeCommandCommunicator(textFieldValue)
        val processor = TestNativeInputEventsProcessor(communicator)

        // Add deleteContentBackward event
        processor.registerEvent(
            beforeInput("deleteContentBackward", "").asInputEventExt().apply {
                setFirstRange(2, 7)
            }
        )

        // Process the event with a non-collapsed selection
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        assertEquals(2, communicator.editCommands.size)
        val command = communicator.editCommands[1]
        assertTrue(command is BackspaceCommand)

        assertEquals("ex text", communicator.currentTextFieldValue().text)
    }

    @Test
    fun testDeleteContentBackward_with_collapsed_selection() {
        // Create a TextFieldValue with a collapsed selection
        val textFieldValue = TextFieldValue(
            text = "example text",
            selection = TextRange(5) // Cursor after "p" in "example"
        )

        val communicator = MockComposeCommandCommunicator(textFieldValue)
        val processor = TestNativeInputEventsProcessor(communicator)

        // Add deleteContentBackward event
        processor.registerEvent(
            beforeInput("deleteContentBackward", "").asInputEventExt().apply {
                setFirstRange(3, 5)
            },
        )

        // Process the event with a collapsed selection
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        assertEquals(2, communicator.editCommands.size)
        val command = communicator.editCommands[0]
        assertTrue(command is SetSelectionCommand)
        assertEquals(3, command.start)
        assertEquals(5, command.end)

        assertEquals("exale text", communicator.currentTextFieldValue().text)
    }

    @Test
    fun testDeleteContentBackward_with_Backspace_key_pressed_same_frame() {
        val communicator = MockComposeCommandCommunicator()
        val processor = TestNativeInputEventsProcessor(communicator)

        val backspaceEvent = keyEvent(
            key = "Backspace",
            code = "Backspace",
            type = "keydown"
        )
        processor.registerEvent(backspaceEvent)

        processor.registerEvent(
            beforeInput("deleteContentBackward", "").asInputEventExt().apply {
                setFirstRange(2, 7)
            }
        )

        // With a non-collapsed selection
        val textFieldValue = TextFieldValue(
            text = "example text",
            selection = TextRange(2, 7) // Selection from "a" to "e" in "example"
        )

        processor.manuallyRunCheckpoint(textFieldValue)

        // The deleteContentBackward event should be ignored since Backspace key was pressed
        assertEquals(0, communicator.keyboardEvents.size, "Backspace is not processed by compose")
        assertEquals(2, communicator.editCommands.size)
    }

    @Test
    fun testDeleteContentBackward_with_collapsed_selection_and_Backspace_key_pressed_same_frame() {
        val textFieldValue = TextFieldValue(
            text = "example text",
            selection = TextRange(12) // collapsed selection at the very end
        )

        val communicator = MockComposeCommandCommunicator(textFieldValue)
        val processor = TestNativeInputEventsProcessor(communicator)

        val backspaceEvent = keyEvent(
            key = "Backspace",
            code = "Backspace",
            type = "keydown"
        )
        processor.registerEvent(backspaceEvent)

        processor.registerEvent(
            beforeInput("deleteContentBackward", "").asInputEventExt().apply {
                setFirstRange(8, 12)
            },
        )

        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        assertEquals(0, communicator.keyboardEvents.size, "Backspace is not processed by compose")
        assertEquals(2, communicator.editCommands.size)

        val selectionCommand = communicator.editCommands[0]
        assertTrue(selectionCommand is SetSelectionCommand)
        assertEquals(8, selectionCommand.start)
        assertEquals(12, selectionCommand.end)

        assertEquals("example ", communicator.currentTextFieldValue().text)
    }

    @Test
    fun testDeleteContentBackward_with_Backspace_key_pressed_different_frame() {
        val communicator = MockComposeCommandCommunicator()
        val processor = TestNativeInputEventsProcessor(communicator)

        // With a non-collapsed selection
        val textFieldValue = TextFieldValue(
            text = "example text",
            selection = TextRange(2, 7) // Selection from "a" to "e" in "example"
        )

        // First add a keydown event for Backspace
        val backspaceEvent = keyEvent(
            key = "Backspace",
            code = "Backspace",
            type = "keydown"
        )
        processor.registerEvent(backspaceEvent)

        processor.manuallyRunCheckpoint(textFieldValue)

        // Then add a deleteContentBackward event
        processor.registerEvent(
            beforeInput("deleteContentBackward", "").asInputEventExt().apply {
                setFirstRange(2, 7)
            },
        )

        processor.manuallyRunCheckpoint(textFieldValue)

        assertEquals(0, communicator.keyboardEvents.size, "Backspace is not processed by compose")
        assertEquals(2, communicator.editCommands.size)
    }

    @Test
    fun testRunCheckpoint_preservesOrderWhenIosKeydownHasZeroTimestamp() {
        assertEquals(
            listOf("commit:a", "keydown:Enter"),
            runCheckpointOrder(
                beforeInput("insertText", "a").withTimeStamp(1000.0),
                keyEvent(key = "Enter", code = "Enter").withTimeStamp(0.0),
            )
        )
    }

    @Test
    fun testRunCheckpoint_preservesArrivalOrderForMultipleZeroTimestampEvents() {
        assertEquals(
            listOf("keydown:ArrowLeft", "commit:a", "keydown:Enter"),
            runCheckpointOrder(
                keyEvent(key = "ArrowLeft", code = "ArrowLeft").withTimeStamp(0.0),
                beforeInput("insertText", "a").withTimeStamp(1000.0),
                keyEvent(key = "Enter", code = "Enter").withTimeStamp(0.0),
            )
        )
    }

    @Test
    fun testRunCheckpoint_treatsZeroAndNonFiniteTimestampsAsSortingBarriers() {
        assertEquals(
            listOf(
                "commit:a",
                "commit:b",
                "keydown:Enter",
                "commit:c",
                "commit:d",
                "keydown:ArrowLeft",
                "keydown:Tab",
                "keydown:Escape",
                "commit:e",
                "commit:f",
            ),
            runCheckpointOrder(
                beforeInput("insertText", "b").withTimeStamp(1000.8),
                beforeInput("insertText", "a").withTimeStamp(1000.2),
                keyEvent(key = "Enter", code = "Enter").withTimeStamp(0.0),
                beforeInput("insertText", "d").withTimeStamp(900.8),
                beforeInput("insertText", "c").withTimeStamp(900.2),
                keyEvent(key = "ArrowLeft", code = "ArrowLeft").withTimeStamp(Double.NaN),
                keyEvent(key = "Tab", code = "Tab").withTimeStamp(-5.0),
                keyEvent(key = "Escape", code = "Escape").withTimeStamp(Double.POSITIVE_INFINITY),
                beforeInput("insertText", "f").withTimeStamp(800.8),
                beforeInput("insertText", "e").withTimeStamp(800.2),
            )
        )
    }

    @Test
    fun testRunCheckpoint_preservesTargetedBeforeInputRelativeOrder() {
        val communicator = MockComposeCommandCommunicator(
            TextFieldValue("AB", selection = TextRange(1))
        )
        val processor = TestNativeInputEventsProcessor(communicator)
        processor.registerEvent(
            beforeInput("insertText", "x").asInputEventExt().apply {
                setFirstRange(1, 1)
            }.withTimeStamp(1000.8)
        )
        processor.registerEvent(
            beforeInput("insertText", "y").asInputEventExt().apply {
                setFirstRange(2, 2)
            }.withTimeStamp(1000.2)
        )
        processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())

        assertEquals("AxyB", communicator.currentTextFieldValue().text)
        assertEquals(TextRange(3), communicator.currentTextFieldValue().selection)

        assertEquals(
            listOf("commit:a", "keydown:Enter"),
            runCheckpointOrder(
                keyEvent(key = "Enter", code = "Enter").withTimeStamp(1000.8),
                beforeInput("insertText", "a").withTimeStamp(1000.2),
            )
        )
    }

    @Test
    fun testRunCheckpoint_ordersSubMillisecondAndAboveIntMaxTimestamps() {
        assertEquals(
            listOf("commit:a", "commit:b1", "commit:b2", "commit:c", "commit:d", "commit:e"),
            runCheckpointOrder(
                beforeInput("insertText", "b1").withTimeStamp(1000.8),
                beforeInput("insertText", "a").withTimeStamp(1000.2),
                beforeInput("insertText", "b2").withTimeStamp(1000.8),
                beforeInput("insertText", "c").withTimeStamp(2_147_483_647.0),
                beforeInput("insertText", "e").withTimeStamp(3_000_000_001.0),
                beforeInput("insertText", "d").withTimeStamp(3_000_000_000.0),
            )
        )
    }

    @Test
    fun invalidCompositionEndDoesNotResetTheLastValidTimestamp() {
        val communicator = MockComposeCommandCommunicator()
        val processor = TestNativeInputEventsProcessor(communicator)
        fun checkpoint(vararg events: UIEvent) {
            events.forEach(processor::registerEvent)
            processor.manuallyRunCheckpoint(communicator.currentTextFieldValue())
        }
        checkpoint(compositionEnd("甲").withTimeStamp(1000.7))
        checkpoint(compositionEnd("乙").withTimeStamp(0.0))
        checkpoint(keyEvent("ArrowLeft", code = "ArrowLeft").withTimeStamp(1000.6))
        assertTrue(communicator.keyboardEvents.isEmpty())
        checkpoint(keyEvent("ArrowRight", code = "ArrowRight").withTimeStamp(1000.8))
        checkpoint(keyEvent("Enter", code = "Enter").withTimeStamp(0.0))
        assertEquals(2, communicator.keyboardEvents.size)
    }

    private fun runCheckpointOrder(vararg events: UIEvent): List<String> {
        val dispatchOrder = mutableListOf<String>()
        val processor = TestNativeInputEventsProcessor(object : ComposeCommandCommunicator {
            override fun sendEditCommand(commands: List<EditCommand>) {
                commands.forEach { if (it is CommitTextCommand) dispatchOrder.add("commit:${it.text}") }
            }

            override fun sendKeyboardEvent(keyboardEvent: KeyEvent): Boolean {
                val nativeEvent = (keyboardEvent.nativeKeyEvent as InternalKeyEvent).nativeEvent as KeyboardEvent
                dispatchOrder.add("keydown:${nativeEvent.key}")
                return true
            }
        })
        events.forEach(processor::registerEvent)
        processor.manuallyRunCheckpoint(TextFieldValue(""))
        return dispatchOrder
    }

}

internal fun UIEvent.withTimeStamp(timeStamp: Double): UIEvent = apply { setTimeStamp(this, timeStamp) }

@OptIn(ExperimentalWasmJsInterop::class)
// language=js
private fun setTimeStamp(event: UIEvent, timeStamp: Double) {
    js("Object.defineProperty(event, 'timeStamp', { value: timeStamp, configurable: true })")
}
