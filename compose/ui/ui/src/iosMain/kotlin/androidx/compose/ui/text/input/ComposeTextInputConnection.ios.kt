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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.NativeTextEditingDelegate
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.TextInputSelectionRect
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.platform.NativeTextInputContextMenuCustomAction
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.detachedCopy
import androidx.compose.ui.platform.mapToTransformed
import androidx.compose.ui.scene.ComposeSceneFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.uikit.density
import androidx.compose.ui.uikit.utils.CMPEditMenuCustomAction
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.toCGRect
import androidx.compose.ui.unit.toDpOffset
import androidx.compose.ui.unit.toDpRect
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.window.ComposeTextInputView
import androidx.compose.ui.window.FocusedViewsList
import kotlin.math.max
import kotlin.math.min
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineScope
import platform.UIKit.UIView
import platform.UIKit.UIViewAutoresizingFlexibleHeight
import platform.UIKit.UIViewAutoresizingFlexibleWidth

internal open class ComposeTextInputConnection(
    private var inactiveTextEditingDelegate: NativeTextEditingDelegate,
    updateView: () -> Unit,
    coroutineScope: CoroutineScope,
    viewConfiguration: ViewConfiguration,
    focusedViewsList: FocusedViewsList?,
    focusManager: () -> ComposeSceneFocusManager?,
    private var onEditMenuHidden: (() -> Unit)?
) : TextInputConnection(
    updateView = updateView,
    coroutineScope = coroutineScope,
    focusedViewsList = focusedViewsList,
    focusManager = focusManager
) {
    // Fixes a problem where the menu is shown before the textInputView gets its final layout.
    private var showMenuOrUpdatePosition = {}

    override val isInteractive: Boolean = true

    override val isEditable: Boolean = true

    override val textInputView =
        ComposeTextInputView(
            doubleTapTimeoutMillis = viewConfiguration.doubleTapTimeoutMillis,
            initialInput = inactiveTextEditingDelegate,
        ).also {
            it.setAutoresizingMask(
                UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight
            )
        }

    override val rootView: UIView get() = textInputView

    init {
        textInputView.onEditMenuHidden = {
            showMenuOrUpdatePosition = {}
            onEditMenuHidden?.invoke()
        }
    }

    override fun start(request: PlatformTextInputMethodRequest) {
        textInputView.input = this

        super.start(request)

        onViewGeometryUpdated()
    }

    override fun stop() {
        super.stop()

        textInputView.input = inactiveTextEditingDelegate
        textInputView.updateAvailableSystemActions(null, null, null, null, null)
        showMenuOrUpdatePosition = {}
    }

    override fun dispose() {
        super.dispose()

        // Keep answering for the text that was here, without holding the text field alive.
        inactiveTextEditingDelegate = inactiveTextEditingDelegate.detachedCopy()
        textInputView.input = inactiveTextEditingDelegate

        onEditMenuHidden = null
        textInputView.onEditMenuHidden = null
    }

    override fun stateWillChange(textChanged: Boolean, selectionChanged: Boolean) {
        if (textChanged) {
            textInputView.textWillChange()
        }
        if (selectionChanged) {
            textInputView.selectionWillChange()
        }
    }

    override fun stateDidChange(textChanged: Boolean, selectionChanged: Boolean) {
        if (textChanged) {
            textInputView.textDidChange()
        }
        if (selectionChanged) {
            textInputView.selectionDidChange()
        }
    }

    /**
     * Offset of the text layout origin relative to [textInputView], which covers the text field.
     */
    private val textOffsetInView: Offset?
        get() {
            val viewOriginInRoot = textFieldRectInRoot?.topLeft ?: return null
            val textOffsetInRoot = unclippedTextOffsetInRoot ?: return null
            return textOffsetInRoot - viewOriginInRoot
        }

    override fun caretDpRectForPosition(position: Int): DpRect? {
        val offset = textOffsetInView ?: return null
        val text = currentTextFieldValue?.text ?: return null
        val currentTextLayoutResult = transformedTextLayoutResult ?: return null

        if (position < 0 || position > text.length) {
            return null
        }
        val transformedPosition = offsetMapping.mapToTransformed(position)
        if (transformedPosition > currentTextLayoutResult.multiParagraph.intrinsics.annotatedString.length) {
            return null
        }
        val rect = currentTextLayoutResult.getCursorRect(transformedPosition).translate(offset)
        return rect.toDpRect(rootView.density).let {
            val halfWidth = CURSOR_THICKNESS / 2
            val center = (it.left + it.right) / 2
            it.copy(left = center - halfWidth, right = center + halfWidth)
        }
    }

    override fun selectionDpRectsForRange(range: TextRange): List<TextInputSelectionRect> {
        val lineRects = lineSelectionDpRects(range).toList()
        return lineRects.mapIndexed { index, rect ->
            TextInputSelectionRect(
                dpRect = rect,
                writingDirection = TextDirection.Content,
                containsStart = index == 0,
                containsEnd = index == lineRects.lastIndex,
                isVertical = false
            )
        }
    }

    override fun firstSelectionRectForRange(range: TextRange): DpRect? =
        lineSelectionDpRects(range).firstOrNull()

    /**
     * Returns one rectangle per text line with selected text in [range], in the [textInputView]
     * coordinates. The Writing Tools UI, for example, uses them to anchor itself to the selected
     * text. The rectangles are computed lazily, so taking only the first one is cheap.
     */
    private fun lineSelectionDpRects(range: TextRange): Sequence<DpRect> {
        if (range.collapsed || isIncorrect(range)) {
            return emptySequence()
        }
        val transformedRange = mapToTransformedOrdered(range)
        if (transformedRange.collapsed) {
            return emptySequence()
        }
        val offset = textOffsetInView ?: return emptySequence()
        val transformedTextLayoutResult = transformedTextLayoutResult ?: return emptySequence()
        if (transformedRange.end > transformedTextLayoutResult.multiParagraph.intrinsics.annotatedString.length) {
            return emptySequence()
        }

        val firstLine = transformedTextLayoutResult.getLineForOffset(transformedRange.start)
        val lastLine = transformedTextLayoutResult.getLineForOffset(transformedRange.end)
        val startX = transformedTextLayoutResult.getCursorRect(transformedRange.start).left
        val endX = transformedTextLayoutResult.getCursorRect(transformedRange.end).left
        val density = rootView.density

        return (firstLine..lastLine).asSequence().mapNotNull { line ->
            val lineLeft = transformedTextLayoutResult.getLineLeft(line)
            val lineRight = transformedTextLayoutResult.getLineRight(line)
            val isRtl = transformedTextLayoutResult.getParagraphDirection(
                transformedTextLayoutResult.getLineStart(line)
            ) == ResolvedTextDirection.Rtl

            val lineStartX = if (isRtl) lineRight else lineLeft
            val lineEndX = if (isRtl) lineLeft else lineRight
            val from = if (line == firstLine) startX else lineStartX
            val to = if (line == lastLine) endX else lineEndX
            if (from == to) {
                // Nothing is selected on this line, e.g. the selection ends at its start.
                return@mapNotNull null
            }
            Rect(
                left = min(from, to),
                top = transformedTextLayoutResult.getLineTop(line),
                right = max(from, to),
                bottom = transformedTextLayoutResult.getLineBottom(line)
            ).translate(offset).toDpRect(density)
        }
    }

    override fun onViewGeometryUpdated() {
        val rect = textFieldRectInRoot ?: return
        val density = textInputView.window?.density ?: return
        textInputView.setFrame(rect.toDpRect(density).toCGRect())
        showMenuOrUpdatePosition()
    }

    override fun setAvailableEditMenuActions(
        copy: (() -> Unit)?,
        paste: (() -> Unit)?,
        cut: (() -> Unit)?,
        selectAll: (() -> Unit)?,
        customActions: List<NativeTextInputContextMenuCustomAction>?
    ) {
        textInputView.updateAvailableSystemActions(
            copyBlock = copy,
            cut = cut,
            paste = paste,
            select = null,
            selectAll = selectAll
        )
    }

    override val isTextMenuTransitioning: Boolean
        get() = textInputView.isTextMenuTransitioning()

    val toolbarStatus: TextToolbarStatus
        get() = if (textInputView.isTextMenuShown()) {
            TextToolbarStatus.Shown
        } else {
            TextToolbarStatus.Hidden
        }

    fun showToolbarMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
        customActions: List<NativeTextInputContextMenuCustomAction>?,
    ) {
        showMenuOrUpdatePosition = {
            syncTextFieldValueFromRequestSnapshot()
            val density = rootView.density
            val offset = textInputView.frame.useContents { origin.toDpOffset().toOffset(density) }
            val target = rect.translate(-offset).toDpRect(density).toCGRect()
            textInputView.showEditMenuAtRect(
                targetRect = target,
                copy = onCopyRequested,
                cut = onCutRequested,
                paste = onPasteRequested,
                select = null,
                selectAll = onSelectAllRequested,
                customActions = customActions?.map { CMPEditMenuCustomAction(it.title, it.action) },
            )
        }
        showMenuOrUpdatePosition()
    }

    fun hideToolbar() {
        showMenuOrUpdatePosition = {}
        textInputView.hideTextMenu()
    }
}
