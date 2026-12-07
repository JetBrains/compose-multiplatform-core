/*
 * Copyright 2022 The Android Open Source Project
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

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.scene.ComposeSceneFocusManager
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.IosComposeUiTextFlags
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ComposeTextInputConnection
import androidx.compose.ui.text.input.EditCommand
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.ImeOptions
import androidx.compose.ui.text.input.NativeTextInputConnection
import androidx.compose.ui.text.input.PlatformImeOptions
import androidx.compose.ui.text.input.SelectionContainerConnection
import androidx.compose.ui.text.input.TextEditingScope
import androidx.compose.ui.text.input.TextEditorState
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TextInputConnection
import androidx.compose.ui.text.input.TextInputConnection.Companion.CLEAR_FOCUS_DELAY
import androidx.compose.ui.text.input.stateSnapshot
import androidx.compose.ui.text.input.usingNativeTextInput
import androidx.compose.ui.uikit.density
import androidx.compose.ui.unit.toCGRect
import androidx.compose.ui.unit.toDpRect
import androidx.compose.ui.window.FocusedViewsList
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIView
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

internal class TextInputService(
    private var updateView: () -> Unit,
    private val view: UIView,
    private val viewConfiguration: ViewConfiguration,
    private val focusedViewsList: FocusedViewsList?,
    private var listener: Listener,
    private var focusManager: () -> ComposeSceneFocusManager?,
    coroutineContext: CoroutineContext
) {

    interface Listener {
        fun onInputWillStart() = Unit
        fun onInputDidStart() = Unit
        fun onInputDidStop() = Unit
    }

    private object EmptyListener : Listener

    private val coroutineScope = CoroutineScope(coroutineContext)

    private var currentInputConnection: TextInputConnection? by mutableStateOf(null)

    private var selectionContainerConnection: SelectionContainerConnection? = null

    private val toolbarConnection: ComposeTextInputConnection?
        get() = currentInputConnection as? ComposeTextInputConnection
            ?: holders.firstOrNull { it.delegate.isFocused }?.connection as? ComposeTextInputConnection
            ?: selectionContainerConnection

    val hasInvalidations: Boolean
        get() = currentInputConnection?.hasInvalidations == true ||
            selectionContainerConnection?.hasInvalidations == true ||
            holders.any { it.connection.hasInvalidations }

    private val holders = mutableSetOf<TextInputHolder>()

    private fun holderForConnection(connection: TextInputConnection?): TextInputHolder? =
        holders.firstOrNull { it.connection === connection }

    suspend fun startInputMethod(request: PlatformTextInputMethodRequest): Nothing {
        coroutineScope {
            launch {
                snapshotFlow { request.stateSnapshot() }.collect {
                    currentInputConnection?.onTextFieldValueUpdated(it)
                }
            }
            launch {
                snapshotFlow {
                    Triple(
                        request.textFieldRectInRoot(),
                        request.textClippingRectInRoot(),
                        request.unclippedTextOffsetInRoot(),
                    )
                }.collect {
                    currentInputConnection?.onViewGeometryUpdated()
                }
            }
            suspendCancellableCoroutine<Nothing> { continuation ->
                startInput(request)

                continuation.invokeOnCancellation {
                    stopInput()
                }
            }
        }
    }

    private fun startInput(request: PlatformTextInputMethodRequest) {
        stopInput()
        stopSelectionContainerConnection()
        listener.onInputWillStart()

        currentInputConnection = holderFor(request)?.connection
        currentInputConnection?.start(request)
        listener.onInputDidStart()
    }

    private fun holderFor(request: PlatformTextInputMethodRequest): TextInputHolder? {
        val editorToken = request.editorToken
        return holders.firstOrNull { it.delegate.editorToken === editorToken }
    }

    private fun stopInput() {
        val connection = currentInputConnection ?: return
        connection.stop()
        holderForConnection(connection)?.resetTextToolbarHidden()
        currentInputConnection = null
        listener.onInputDidStop()
    }

    private fun stopSelectionContainerConnection() {
        val connection = selectionContainerConnection ?: return
        connection.stop()
        connection.rootView.removeFromSuperview()
        connection.dispose()
        holderForConnection(connection)?.resetTextToolbarHidden()
        selectionContainerConnection = null
    }
    fun showSoftwareKeyboard() {
        currentInputConnection?.showKeyboard()
    }

    fun hideSoftwareKeyboard() {
        currentInputConnection?.dismissKeyboard()
    }

    fun onPreviewKeyEvent(event: KeyEvent): Boolean =
        currentInputConnection?.onPreviewKeyEvent(event) ?: false

    val textToolbar: TextToolbar by lazy(LazyThreadSafetyMode.NONE) {
        object : TextToolbar {
            override val status: TextToolbarStatus
                get() = toolbarConnection?.toolbarStatus ?: TextToolbarStatus.Hidden

            override fun showMenu(
                rect: Rect,
                onCopyRequested: (() -> Unit)?,
                onPasteRequested: (() -> Unit)?,
                onCutRequested: (() -> Unit)?,
                onSelectAllRequested: (() -> Unit)?
            ) {
                if (currentInputConnection == null && selectionContainerConnection == null) {
                    // Entry point for showing the context menu in SelectionContainer scenarios, where
                    // there is no active text input session. iOS requires a UIView that can become first
                    // responder in order to host the context menu, so we create a dedicated connection
                    // backed by a hidden view for this purpose.
                    // Note: start() is intentionally not called here — it establishes a text editing
                    // session (requiring a PlatformTextInputMethodRequest) which is not applicable for
                    // SelectionContainer.
                    startSelectionContainerConnection()
                }
                val connection = toolbarConnection
                connection?.showToolbarMenu(
                    rect = rect,
                    onCopyRequested = onCopyRequested,
                    onPasteRequested = onPasteRequested,
                    onCutRequested = onCutRequested,
                    onSelectAllRequested = onSelectAllRequested,
                    customActions = null,
                )
                holderForConnection(connection)?.resetTextToolbarHidden()
            }

            override fun hide() {
                val connection = toolbarConnection
                connection?.hideToolbar()
                holderForConnection(connection)?.resetTextToolbarHidden()
                stopSelectionContainerConnection()
            }

            private fun startSelectionContainerConnection() {
                val connection = SelectionContainerConnection(
                    coroutineScope = coroutineScope,
                    viewConfiguration = viewConfiguration,
                    focusManager = focusManager,
                    onEditMenuHidden = {}
                ).also {
                    it.rootView.setFrame(view.bounds)
                    view.addSubview(it.rootView)
                }
                selectionContainerConnection = connection
                connection.start(
                    object : PlatformTextInputMethodRequest {
                        override val value: () -> TextFieldValue get() = { TextFieldValue() }
                        override val state: TextEditorState = object : TextEditorState {
                            override val selection: TextRange get() = TextRange(0, 0)
                            override val composition: TextRange? get() = null
                            override val length: Int get() = 0
                            override fun get(index: Int): Char = ' '
                            override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = ""
                            override val text: String get() = ""
                        }
                        override val imeOptions: ImeOptions get() = ImeOptions.Default
                        override val onEditCommand: (List<EditCommand>) -> Unit get() = { _ -> }
                        override val onImeAction: ((ImeAction) -> Unit)? get() = null
                        override val textLayoutResult: () -> TextLayoutResult? get() = { null }
                        override val focusedRectInRoot: () -> Rect? get() = { null }
                        override val textFieldRectInRoot: () -> Rect? get() = { null }
                        override val textClippingRectInRoot: () -> Rect? get() = { null }
                        override val unclippedTextOffsetInRoot: () -> Offset? get() = { null }
                        override val editText: (block: TextEditingScope.() -> Unit) -> Unit get() = { _ -> }
                    }
                )
            }
        }
    }

    val textInputContainer by lazy(LazyThreadSafetyMode.NONE) {
        object : TextInputContainer {
            override fun createTextInput(
                delegate: TextInputContainer.Delegate
            ): TextInputContainer.Holder {
                var textHolder: TextInputHolder? = null
                val usingNativeTextInput = delegate.imeOptions.platformImeOptions.usingNativeTextInputOrDefault
                val connection = if (usingNativeTextInput) {
                    NativeTextInputConnection(
                        inactiveTextInputDelegate = InactiveTextInputAdapter(delegate),
                        updateView = updateView,
                        coroutineScope = coroutineScope,
                        focusedViewsList = focusedViewsList,
                        focusManager = focusManager,
                    )
                } else {
                    ComposeTextInputConnection(
                        inactiveTextEditingDelegate = InactiveTextInputAdapter(delegate),
                        updateView = updateView,
                        coroutineScope = coroutineScope,
                        viewConfiguration = viewConfiguration,
                        focusedViewsList = focusedViewsList,
                        focusManager = focusManager,
                        onEditMenuHidden = { textHolder?.markTextToolbarHidden() }
                    )
                }

                this@TextInputService.view.addSubview(connection.rootView)

                val holder = TextInputHolder(
                    delegate = delegate,
                    connection = connection,
                    onRemove = { holders.remove(it) },
                )

                holders.add(holder)
                textHolder = holder

                return holder
            }

            override fun createSelectionContainer(delegate: TextInputContainer.Delegate): TextInputContainer.Holder {
                var textHolder: TextInputHolder? = null
                val connection = SelectionContainerConnection(
                    coroutineScope = coroutineScope,
                    viewConfiguration = viewConfiguration,
                    focusManager = focusManager,
                    onEditMenuHidden = { textHolder?.markTextToolbarHidden() }
                )
                view.addSubview(connection.rootView)
                val selectionHolder = TextInputHolder(
                    delegate = delegate,
                    connection = connection,
                    onRemove = { holders.remove(it) },
                )
                holders.add(selectionHolder)
                textHolder = selectionHolder

                return selectionHolder
            }

            override fun activeSessionUsesNativeTextInput(): Boolean =
                currentInputConnection is NativeTextInputConnection
        }
    }

    fun dispose() {
        stopInput()

        holders.toList().forEach { it.remove() }

        listener = EmptyListener
        updateView = {}
        focusManager = { null }
    }
}

private class TextInputHolder(
    val delegate: TextInputContainer.Delegate,
    val connection: TextInputConnection,
    val onRemove: (TextInputHolder) -> Unit,
): TextInputContainer.Holder {
    private val textToolbarHiddenState = mutableStateOf(false)

    override val textToolbarHidden: Boolean
        get() = textToolbarHiddenState.value

    fun markTextToolbarHidden() {
        textToolbarHiddenState.value = true
    }

    override fun resetTextToolbarHidden() {
        textToolbarHiddenState.value = false
    }

    override fun setRect(rect: Rect) {
        connection.rootView.setFrame(rect.toDpRect(connection.rootView.density).toCGRect())
    }

    override fun remove() {
        connection.stop()

        onRemove(this)

        connection.rootView.resignFirstResponder()
        connection.dispose()
        resetTextToolbarHidden()

        removeView()
    }

    private fun removeView() {
        // Out-of-bounds non-empty frame is required to hide text keyboard focus frame
        val outOfBoundsFrame = CGRectMake(-100000.0, 0.0, 1.0, 1.0)

        val rootView = connection.rootView
        rootView.setFrame(outOfBoundsFrame)
        dispatch_after(
            dispatch_time(DISPATCH_TIME_NOW, CLEAR_FOCUS_DELAY.inWholeMilliseconds * NSEC_PER_MSEC.toLong()),
            dispatch_get_main_queue()
        ) {
            rootView.removeFromSuperview()
        }
    }

    override fun showEditMenuAtRect(
        targetRect: Rect,
        copy: (() -> Unit)?,
        cut: (() -> Unit)?,
        paste: (() -> Unit)?,
        selectAll: (() -> Unit)?,
        customActions: List<NativeTextInputContextMenuCustomAction>?
    ) {
        val connection = connection as? ComposeTextInputConnection ?: return
        connection.showToolbarMenu(
            rect = targetRect,
            onCopyRequested = copy,
            onPasteRequested = paste,
            onCutRequested = cut,
            onSelectAllRequested = selectAll,
            customActions = customActions,
        )
    }

    override fun hideEditMenu() {
        val connection = connection as? ComposeTextInputConnection ?: return
        connection.hideToolbar()
    }

    override fun updateNativeTextInputEditMenuState(
        copy: (() -> Unit)?,
        cut: (() -> Unit)?,
        paste: (() -> Unit)?,
        selectAll: (() -> Unit)?,
        customActions: List<NativeTextInputContextMenuCustomAction>?
    ) {
        connection.setAvailableEditMenuActions(
            copy = copy,
            cut = cut,
            paste = paste,
            selectAll = selectAll,
            customActions = customActions,
        )
    }

    override fun updateNativeTextInputTintColor(color: Color?) {
        val connection = connection as? NativeTextInputConnection ?: return
        connection.updateNativeTextInputTintColor(color)
    }

    override fun setNativeGesturesEnabled(enabled: Boolean) {
        val connection = connection as? NativeTextInputConnection ?: return
        connection.setNativeGesturesEnabled(enabled)
    }

    override fun usingNativeTextInput(): Boolean {
        return connection is NativeTextInputConnection
    }
}

@OptIn(ExperimentalTextApi::class)
private val PlatformImeOptions?.usingNativeTextInputOrDefault: Boolean get() =
    this?.usingNativeTextInput ?: IosComposeUiTextFlags.isNativeTextInputEnabled
