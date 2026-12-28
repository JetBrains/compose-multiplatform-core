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

import androidx.compose.runtime.TestOnly
import androidx.compose.ui.input.key.toComposeEvent
import androidx.compose.ui.text.input.BackspaceCommand
import androidx.compose.ui.text.input.CommitTextCommand
import androidx.compose.ui.text.input.DeleteSurroundingTextCommand
import androidx.compose.ui.text.input.SetComposingTextCommand
import androidx.compose.ui.text.input.SetSelectionCommand
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastForEach
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.toDouble
import org.w3c.dom.events.CompositionEvent
import org.w3c.dom.events.InputEvent
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.UIEvent

/**
 * Processes native input events and handles their translation to commands
 * for Compose-based input handling and text editing. This class aggregates
 * events such as keyboard, composition, and input events, managing their
 * scheduling and execution in defined checkpoints.
 *
 * @param composeSender The communicator responsible for transmitting edit
 * commands and keyboard events to the Compose system.
 */
internal abstract class NativeInputEventsProcessor(
    private val composeSender: ComposeCommandCommunicator
) {

    private val collectedEvents = mutableListOf<UIEvent>()

    @get:TestOnly
    @set:TestOnly
    internal var isCheckpointScheduled = false

    internal var lastCompositionEndTimestamp = 0.0 // Double because of k/wasm where Number.toLong() leads to a compilation error

    /**
     * Schedules a checkpoint for processing input events.
     *
     * Realistically, it would schedule the checkpoint to the next Animation Frame:
     * window.requestAnimationFrame { runCheckpoint(...) }.
     *
     * But we keep it abstract to simplify the testing (unit tests).
     */
    abstract fun scheduleCheckpoint()

    private fun internalScheduleCheckpoint() {
        if (!isCheckpointScheduled) {
            scheduleCheckpoint()
            isCheckpointScheduled = true
        }
    }

    fun runCheckpoint(currentTextFieldValue: TextFieldValue) {
        isCheckpointScheduled = false

        sortCollectedEvents()

        val isInIMEComposition = collectedEvents.fastAny {
                it.type == "compositionend"
                || it.type == "keydown" && (it as KeyboardEvent).isComposing
                || it.type == "beforeinput" && (it as InputEvent).isComposing
        }

        collectedEvents.fastForEach { evt ->
            val timestamp = evt.timeStamp.toDouble()

            when (evt.type) {
                "keydown" -> {
                    if (isInIMEComposition) return@fastForEach

                    evt as KeyboardEvent
                    if (isModifyingEvent(evt)) {
                        // see  https://youtrack.jetbrains.com/issue/CMP-8773
                        return@fastForEach
                    }

                    val isFromLastComposition = timestamp < lastCompositionEndTimestamp

                    // see https://youtrack.jetbrains.com/issue/CMP-8745/Web-Mobile.-iOS.-Composite-input.-Characters-arent-deleted
                    // on mobile iOS we cannot rely on the timestamp of the "keydown" event, it's always zero
                    // it might seem strange that we are ignoring the isFromLastComposition safeguard
                    // which was historically introduced exactly to resolve issues in Safari -
                    // but isFromLastComposition is needed so that we won't type a number digit if it was pressed during composition mode
                    // this is something that is not supposed to happen on mobile devices
                    val shouldBeProcessed = !timestamp.isPositiveFinite() || !isFromLastComposition

                    if (shouldBeProcessed) {
                        composeSender.sendKeyboardEvent(evt.toComposeEvent())
                    }
                }

                "compositionend" -> {
                    if (timestamp.isPositiveFinite()) {
                        lastCompositionEndTimestamp = timestamp
                    }
                    composeSender.sendEditCommand(CommitTextCommand((evt as CompositionEvent).data, 1))
                }

                "beforeinput" -> {
                    evt.asInputEventExt().process()
                }
            }
        }

        collectedEvents.clear()
    }

    private fun sortCollectedEvents() {
        val size = collectedEvents.size
        if (size <= 1) return

        // Events without a positive finite timestamp (e.g. mobile iOS WebKit keydown with 0.0,
        // see CMP-8745) and beforeinput events carrying live DOM targetRanges act as barriers
        // so reordering never crosses an unknown timestamp or invalidates sequential DOM offsets.
        var segmentStart = 0
        while (segmentStart < size) {
            var prevTimestamp = collectedEvents[segmentStart].sortableTimestampOrNaN()
            if (prevTimestamp.isNaN()) {
                segmentStart++
                continue
            }

            var segmentEnd = segmentStart + 1
            var isSegmentSorted = true
            while (segmentEnd < size) {
                val timestamp = collectedEvents[segmentEnd].sortableTimestampOrNaN()
                if (timestamp.isNaN()) break
                if (timestamp < prevTimestamp) {
                    isSegmentSorted = false
                }
                prevTimestamp = timestamp
                segmentEnd++
            }

            if (!isSegmentSorted) {
                sortEventSegment(segmentStart, segmentEnd)
            }
            segmentStart = segmentEnd + 1
        }
    }

    @OptIn(ExperimentalWasmJsInterop::class)
    private fun sortEventSegment(start: Int, end: Int) {
        if (end - start <= 32) {
            for (i in (start + 1) until end) {
                val event = collectedEvents[i]
                val timestamp = event.timeStamp.toDouble()
                var j = i - 1
                while (j >= start && collectedEvents[j].timeStamp.toDouble() > timestamp) {
                    collectedEvents[j + 1] = collectedEvents[j]
                    j--
                }
                collectedEvents[j + 1] = event
            }
        } else {
            collectedEvents.subList(start, end).sortBy { it.timeStamp.toDouble() }
        }
    }

    private fun InputEventExt.process() {
        val editCommands = when (inputType) {
            "deleteContentBackward" -> buildList {
                resolveSelection()?.let {
                    add(it)
                    add(BackspaceCommand())
                }
            }

            "deleteWordBackward" -> buildList {
                resolveSelection()?.let {
                    add(it)
                    add(BackspaceCommand())
                }
            }

            "insertReplacementText" -> buildList {
                val text = data ?: dataTransfer?.getData("text/plain") ?: return@buildList
                resolveSelection()?.let { add(it) }

                add(CommitTextCommand(text, 1))
            }

            "insertText" -> buildList {
                if (data == null) return@buildList

                resolveSelection()?.let { add(it) }

                add(CommitTextCommand(data, 1))
            }

            "insertCompositionText" -> buildList {
                if (data == null) return@buildList
                resolveSelection()?.let { add(it) }
                add(SetComposingTextCommand(data, 1))
            }

            // "insertFromComposition", "deleteCompositionText" are triggered in Safari just before the 'compositionEnd' event.
            // They're ignored because Safari also sends 'insertCompositionText' which we handle (alongside 'compositionEnd')
            else -> emptyList()
        }

        if (editCommands.isNotEmpty()) {
            composeSender.sendEditCommand(editCommands)
        }
    }

    internal fun registerEvent(event: UIEvent) {
        collectedEvents.add(event)
        internalScheduleCheckpoint()
    }

    @TestOnly
    internal fun getCollectedEvents() = collectedEvents
}

/**
 * The target range reported by the browser is authoritative positional information:
 * it states where exactly the edit has to be applied.
 *
 * A collapsed range is meaningful too - it pins the insertion point and makes the command
 * immune to a caret drift on the Compose side (see https://youtrack.jetbrains.com/issue/CMP-10753).
 */
private fun InputEventExt.resolveSelection(): SetSelectionCommand? =
    firstRange?.let { SetSelectionCommand(it.startOffset, it.endOffset) }

@OptIn(ExperimentalWasmJsInterop::class)
private fun UIEvent.sortableTimestampOrNaN(): Double {
    if (type == "beforeinput" && asInputEventExt().firstRange != null) return Double.NaN
    val timestamp = timeStamp.toDouble()
    return if (timestamp.isPositiveFinite()) timestamp else Double.NaN
}

private fun Double.isPositiveFinite(): Boolean = this > 0.0 && isFinite()
