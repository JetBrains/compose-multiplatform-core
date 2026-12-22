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

package androidx.compose.ui.text.input

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.EmptyInputTraits
import androidx.compose.ui.platform.NativeTextInputContextMenuCustomAction
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.SkikoUITextInputTraits
import androidx.compose.ui.platform.TextEditingDelegate
import androidx.compose.ui.platform.TextEditorOffsetMapping
import androidx.compose.ui.platform.getUITextInputTraits
import androidx.compose.ui.platform.isValidIn
import androidx.compose.ui.platform.mapFromTransformed
import androidx.compose.ui.platform.mapToTransformed
import androidx.compose.ui.platform.movePositionByGraphemes
import androidx.compose.ui.scene.ComposeSceneFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.uikit.density
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.window.BackgroundInputView
import androidx.compose.ui.window.ComposeTextInputView
import androidx.compose.ui.window.FocusedViewsList
import androidx.compose.ui.window.NativeTextInputView
import androidx.compose.ui.window.OverlayInputView
import kotlin.math.min
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import platform.UIKit.UIView
import platform.UIKit.reloadInputViews

internal abstract class TextInputConnection(
    protected var updateView: () -> Unit,
    protected val coroutineScope: CoroutineScope,
    protected val focusedViewsList: FocusedViewsList?,
    private var focusManager: () -> ComposeSceneFocusManager?,
): TextEditingDelegate {

    private var textInputServiceInvalidationsCount = 0
    val hasInvalidations: Boolean
        get() = textInputServiceInvalidationsCount > 0 || isTextMenuTransitioning

    /**
     * Whether the text menu is scheduled to appear, or its appearance or disappearance is animating.
     */
    protected open val isTextMenuTransitioning: Boolean get() = false

    /**
     * When `true`, [onTextFieldValueUpdated] callbacks coming back through the state snapshot flow
     * during an [edit] cycle are absorbed without notifying UITextInputDelegate. This avoids
     * resetting multi-stage IME state when UIKit itself initiated the change.
     */
    private var postponeSelectionUpdate: Boolean = false

    private var floatingCursorTranslation : Offset? = null
    private var currentRequest: PlatformTextInputMethodRequest? = null

    protected abstract val textInputView: UIView
    protected var currentTextFieldValue: TextFieldValue? = null
        private set

    protected val transformedTextLayoutResult get() = currentRequest?.textLayoutResult()

    protected val offsetMapping: TextEditorOffsetMapping
        get() = currentRequest?.offsetMapping ?: TextEditorOffsetMapping.Identity

    protected val unclippedTextOffsetInRoot get() = currentRequest?.unclippedTextOffsetInRoot()
    protected val textFieldRectInRoot get() = currentRequest?.textFieldRectInRoot()

    abstract val rootView: UIView

    open fun start(request: PlatformTextInputMethodRequest) {
        val inputViewWasFirstResponder = textInputView.isFirstResponder
        currentRequest = request
        currentTextFieldValue = request.stateSnapshot()

        inputTraits = getUITextInputTraits(request.imeOptions)
        showKeyboard()

        if (inputViewWasFirstResponder) {
            textInputView.reloadInputViews()
        }
    }

    open fun stop() {
        currentRequest = null
        currentTextFieldValue = null
        inputTraits = EmptyInputTraits

        dismissKeyboard()
    }

    open fun dispose() {
        stop()

        updateView = {}
        focusManager = { null }
    }

    open fun showKeyboard() {
        focusedViewsList?.addAndFocus(textInputView)
    }

    open fun dismissKeyboard() {
        focusedViewsList?.remove(textInputView, delay = CLEAR_FOCUS_DELAY)
    }

    open fun onTextFieldValueUpdated(newValue: TextFieldValue) {
        if (postponeSelectionUpdate) {
            currentTextFieldValue = newValue
            return
        }
        val internalOldValue = currentTextFieldValue
        val textChanged = internalOldValue == null || internalOldValue.text != newValue.text
        val selectionChanged = textChanged || internalOldValue.selection != newValue.selection

        stateWillChange(textChanged, selectionChanged)
        currentTextFieldValue = newValue
        stateDidChange(textChanged, selectionChanged)
    }

    protected abstract fun stateWillChange(textChanged: Boolean, selectionChanged: Boolean)
    protected abstract fun stateDidChange(textChanged: Boolean, selectionChanged: Boolean)

    /**
     * Refreshes [currentTextFieldValue] from the latest request snapshot. The snapshot flow can lag
     * behind, so call this where the most up-to-date state matters — e.g. when building the context
     * menu contents.
     */
    protected fun syncTextFieldValueFromRequestSnapshot() {
        if (postponeSelectionUpdate) return
        currentTextFieldValue = currentRequest?.stateSnapshot() ?: return
    }

    abstract fun onViewGeometryUpdated()

    fun onPreviewKeyEvent(event: KeyEvent): Boolean {
        return when (event.key) {
            Key.Enter -> handleEnterKey(event)
            Key.Backspace -> handleBackspace(event)
            Key.Escape -> handleEscape(event)
            else -> false
        }
    }

    abstract fun setAvailableEditMenuActions(
        copy: (() -> Unit)?,
        paste: (() -> Unit)?,
        cut: (() -> Unit)?,
        selectAll: (() -> Unit)?,
        customActions: List<NativeTextInputContextMenuCustomAction>?
    )

    /**
     * Workaround to prevent IME action from being called multiple times with hardware keyboards.
     * When the hardware return key is held down, iOS sends multiple newline characters to the application,
     * which makes TextInputService call the current IME action multiple times without an additional
     * debouncing logic.
     *
     * @see _tempHardwareReturnKeyPressed is set to true when the return key is pressed with a
     * hardware keyboard.
     * @see _tempImeActionIsCalledWithHardwareReturnKey is set to true when the
     * current IME action has been called within the current hardware return key press.
     */
    private var _tempHardwareReturnKeyPressed: Boolean = false
    private var _tempImeActionIsCalledWithHardwareReturnKey: Boolean = false
    private fun handleEnterKey(event: KeyEvent): Boolean {
        _tempImeActionIsCalledWithHardwareReturnKey = false
        return when (event.type) {
            KeyEventType.KeyUp -> {
                _tempHardwareReturnKeyPressed = false
                false
            }

            KeyEventType.KeyDown -> {
                _tempHardwareReturnKeyPressed = true
                // This prevents two new line characters from being added for one hardware return key press.
                true
            }

            else -> false
        }
    }

    private fun handleBackspace(event: KeyEvent): Boolean {
        // This prevents two characters from being removed for one hardware backspace key press.
        return event.type == KeyEventType.KeyDown
    }

    private fun handleEscape(event: KeyEvent): Boolean {
        return if (currentRequest != null) {
            if (event.type == KeyEventType.KeyDown) {
                focusManager()?.releaseFocus()
            }
            true
        } else {
            false
        }
    }

    /**
     * Applies an editing operation produced by UIKit on top of the current text field state.
     *
     * The operation is executed via [PlatformTextInputMethodRequest.editText], so the change goes
     * through the regular Compose snapshot/recomposition path. While the edit runs,
     * [postponeSelectionUpdate] suppresses UITextInputDelegate notifications that would otherwise
     * fire from the snapshot subscription and reset multi-stage IME state.
     *
     * @param requireUpdateView when `true`, request an immediate redraw after the edit. Some UIKit
     * call sites (selection-only changes, marked text updates) rely on the next animation frame
     * driven by Compose's normal redraw cycle and pass `false` to avoid extra work.
     */
    private fun edit(
        requireUpdateView: Boolean = true,
        performCommand: TextEditingScope.() -> Unit
    ) {
        currentRequest?.let {
            postponeSelectionUpdate = true
            it.editText {
                performCommand()
            }
            if (requireUpdateView && isFocused) {
                updateView()
            }
            onTextFieldValueUpdated(it.stateSnapshot())
            postponeSelectionUpdate = false
        }
    }

    private fun imeActionRequired(): Boolean =
        currentRequest?.imeOptions?.run {
            singleLine || (
                imeAction != ImeAction.None
                    && imeAction != ImeAction.Default
                    && !(imeAction == ImeAction.Search && _tempHardwareReturnKeyPressed)
                )
        } ?: false

    private fun runImeActionIfRequired(): Boolean {
        val imeOptions = currentRequest?.imeOptions ?: return false
        val imeAction = imeOptions.imeAction
        val imeActionHandler = currentRequest?.onImeAction ?: return false
        if (!imeActionRequired()) {
            return false
        }
        if (!_tempImeActionIsCalledWithHardwareReturnKey) {
            val performedImeAction =
                if (imeAction == ImeAction.Default) ImeAction.Done else imeAction
            imeActionHandler(performedImeAction)
            if (imeOptions.singleLine && shouldReleaseFocusAfterImeAction(performedImeAction)) {
                focusManager()?.releaseFocus()
            }
        }
        if (_tempHardwareReturnKeyPressed) {
            _tempImeActionIsCalledWithHardwareReturnKey = true
        }
        return true
    }

    private fun shouldReleaseFocusAfterImeAction(imeAction: ImeAction): Boolean =
        when (imeAction) {
            ImeAction.Go,
            ImeAction.Search,
            ImeAction.Send,
            ImeAction.Done -> true
            else -> false
        }

    /**
     * Returns true if there is a focused view in the window hierarchy that is an external text
     * input — i.e. a native UITextField or UITextView inserted via interop, or a Compose text input
     * view owned by another independent scene.
     *
     * Used to distinguish the case where the user tapped a native interop text field (in which
     * case Compose focus should be released) or another Compose scene's text field from the case
     * where focus simply moved inside the same focused views hierarchy (in which case Compose
     * handles focus internally and no action is needed).
     */
    private fun hasFocusedExternalInputViewInWindowHierarchy(): Boolean {
        fun hasFocusedExternalInputView(view: UIView): Boolean {
            if (view.isFirstResponder) {
                return if (view is NativeTextInputView ||
                    view is ComposeTextInputView ||
                    view is OverlayInputView ||
                    view is BackgroundInputView
                ) {
                    focusedViewsList?.contains(view) == false
                } else {
                    true
                }
            }
            return view.subviews.any { it is UIView && hasFocusedExternalInputView(it) }
        }
        return rootView.window?.let { hasFocusedExternalInputView(it) } ?: false
    }

    override var inputTraits: SkikoUITextInputTraits = EmptyInputTraits

    var isFocused: Boolean = false
        private set

    override fun onFocus() {
        isFocused = true
    }

    override fun onResignFocus() {
        isFocused = false
        textInputServiceInvalidationsCount++
        coroutineScope.launch {
            if (hasFocusedExternalInputViewInWindowHierarchy()) {
                focusManager()?.releaseFocus()
            }
            textInputServiceInvalidationsCount--
        }
    }

    override fun updateFloatingCursor(offset: DpOffset) {
        val translation = floatingCursorTranslation ?: return
        val layout = transformedTextLayoutResult ?: return

        val fingerPx = offset.toOffset(rootView.density)
        val virtualCursorPx = fingerPx + translation
        val transformedCursorOffset = layout.getOffsetForPosition(virtualCursorPx)
        val cursorOffset = offsetMapping.mapFromTransformed(transformedCursorOffset)

        // Re-anchor translation to the text edge, not the touch position — otherwise a fast
        // swipe past the text makes the user drag that whole distance back (and cursor looks frozen)
        val line = layout.getLineForOffset(transformedCursorOffset)
        val lineLeft = layout.getLineLeft(line)
        val lineRight = layout.getLineRight(line)
        val textTop = layout.getLineTop(0)
        val textBottom = layout.getLineBottom(layout.lineCount - 1)

        val boundedX = virtualCursorPx.x.coerceIn(lineLeft, lineRight)
        val boundedY = virtualCursorPx.y.coerceIn(textTop, textBottom)
        val outOfBoundsX = virtualCursorPx.x != boundedX
        val outOfBoundsY = virtualCursorPx.y != boundedY

        if (outOfBoundsX || outOfBoundsY) {
            floatingCursorTranslation = Offset(
                x = if (outOfBoundsX) boundedX - fingerPx.x else translation.x,
                y = if (outOfBoundsY) boundedY - fingerPx.y else translation.y,
            )
        }

        edit(requireUpdateView = false) {
            setSelection(cursorOffset, cursorOffset)
        }
    }

    override fun beginFloatingCursor(offset: DpOffset) {
        val start = currentTextFieldValue?.selection?.min ?: return
        val cursorRect =
            transformedTextLayoutResult?.getCursorRect(offsetMapping.mapToTransformed(start)) ?: return
        floatingCursorTranslation = cursorRect.center - offset.toOffset(rootView.density)
    }

    override fun endFloatingCursor() {
        floatingCursorTranslation = null
    }

    override fun hasText(): Boolean = currentTextFieldValue?.text?.isNotEmpty() ?: false

    override fun insertText(text: String) {
        if (text == "\n") {
            if (runImeActionIfRequired()) {
                return
            }
        }
        edit {
            commitText(text, 1)
        }
    }

    override fun deleteBackward() {
        if (currentTextFieldValue?.selection?.collapsed == true) {
            edit {
                deleteSurroundingTextInCodePoints(1, 0)
            }
        } else {
            edit {
                commitText("", 0)
            }
        }
    }

    override fun endOfDocument(): Int = currentTextFieldValue?.text?.length ?: 0

    override fun getSelectedTextRange(): TextRange? = currentTextFieldValue?.selection?.let {
        TextRange(it.min, it.max)
    }

    override fun setSelectedTextRange(range: TextRange?) {
        edit(requireUpdateView = false) {
            if (range != null) {
                setSelection(range.start, range.end)
            } else {
                setSelection(endOfDocument(), endOfDocument())
            }
        }
    }

    override fun selectAll() {
        edit {
            setSelection(0, endOfDocument())
        }
    }

    override fun textInRange(range: TextRange): String? {
        if (isIncorrect(range)) {
            return null
        }
        val text = currentTextFieldValue?.text ?: return null
        return text.substring(range.min, range.max)
    }

    override fun replaceRange(range: TextRange, text: String) {
        edit {
            setComposingRegion(range.min, range.max)
            setComposingText(text, 1)
            finishComposingText()
        }
    }

    override fun setMarkedText(markedText: String, selectedRange: TextRange) {
        val range = currentTextFieldValue?.composition ?: currentTextFieldValue?.selection ?: return
        edit {
            setComposingText(markedText, 1)
            val newSelection = TextRange(
                start = range.min + selectedRange.start,
                end = range.min + selectedRange.end
            )
            setSelection(newSelection.start, newSelection.end)
        }
    }

    override fun markedTextRange(): TextRange? {
        return currentTextFieldValue?.composition
    }

    override fun unmarkText() {
        edit {
            finishComposingText()
        }
    }

    override fun positionFromPosition(position: Int, offset: Int): Int? =
        currentTextFieldValue?.text?.movePositionByGraphemes(position, offset)

    override fun verticalPositionFromPosition(position: Int, verticalOffset: Int): Int? {
        val text = currentTextFieldValue?.text ?: return null
        val layoutResult = transformedTextLayoutResult ?: return null

        // Lines are measured in the transformed text.
        val mapping = offsetMapping
        val transformedPosition = mapping.mapToTransformed(position)
        val line = layoutResult.getLineForOffset(transformedPosition)
        val lineStartOffset = layoutResult.getLineStart(line)
        val offsetInLine = transformedPosition - lineStartOffset
        val targetLine = line + verticalOffset
        return when {
            targetLine < 0 -> 0
            targetLine >= layoutResult.lineCount -> text.length
            else -> {
                val targetLineEnd = layoutResult.getLineEnd(targetLine)
                val lineStart = layoutResult.getLineStart(targetLine)
                layoutResult.layoutInput.text.text
                    .movePositionByGraphemes(lineStart, min(offsetInLine, targetLineEnd - lineStart))
                    ?.let { mapping.mapFromTransformed(it) }
            }
        }
    }

    protected fun mapToTransformedOrdered(range: TextRange): TextRange {
        val transformedRange = offsetMapping.mapToTransformed(range)
        return TextRange(transformedRange.min, transformedRange.max)
    }

    protected fun isIncorrect(range: TextRange): Boolean =
        range.min < 0 || range.max > endOfDocument()

    companion object {
        // Due to unexpected delays between the commands to show/hide the keyboard,
        // it may jump when switching between text fields.
        // Adding a delay to the 'resignFirstResponder' function call to eliminate this issue.
        internal val CLEAR_FOCUS_DELAY: Duration = 10.milliseconds

        /**
         * Matches DefaultCursorThickness
         *
         * Must be at least 1.dp to make caret interactable
         */
        internal val CURSOR_THICKNESS = 2.dp
    }
}

internal fun PlatformTextInputMethodRequest.stateSnapshot() =
    TextFieldValue(state.text, state.selection, state.composition)
