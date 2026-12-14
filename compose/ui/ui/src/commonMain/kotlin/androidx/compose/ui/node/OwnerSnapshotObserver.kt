/*
 * Copyright 2020 The Android Open Source Project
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

package androidx.compose.ui.node

import androidx.compose.runtime.snapshots.SnapshotStateObserver

/**
 * Performs snapshot observation for blocks like draw and layout which should be re-invoked
 * automatically when the snapshot value has been changed.
 */
@Suppress(
    "CallbackName", // TODO rename this and SnapshotStateObserver. b/173401548
    "NOTHING_TO_INLINE",
)
internal class OwnerSnapshotObserver
private constructor(
    private val observer: SnapshotStateObserver?,
    private val delegate: ObservationDelegate?,
) {
    constructor(
        onChangedExecutor: (callback: () -> Unit) -> Unit
    ) : this(observer = SnapshotStateObserver(onChangedExecutor), delegate = null)

    /**
     * Routes all observation and lifecycle operations through [delegate], which owns the underlying
     * observer.
     */
    constructor(delegate: ObservationDelegate) : this(observer = null, delegate = delegate)

    private val onCommitAffectingLookaheadMeasure: (LayoutNode) -> Unit = { layoutNode ->
        if (layoutNode.isObservationValid) {
            layoutNode.requestLookaheadRemeasure()
        }
    }

    private val onCommitAffectingMeasure: (LayoutNode) -> Unit = { layoutNode ->
        if (layoutNode.isObservationValid) {
            layoutNode.requestRemeasure()
        }
    }

    private val onCommitAffectingSemantics: (LayoutNode) -> Unit = { layoutNode ->
        if (layoutNode.isObservationValid) {
            layoutNode.invalidateSemantics()
        }
    }

    private val onCommitAffectingLayout: (LayoutNode) -> Unit = { layoutNode ->
        if (layoutNode.isObservationValid) {
            layoutNode.requestRelayout()
        }
    }

    private val onCommitAffectingLayoutModifier: (LayoutNode) -> Unit = { layoutNode ->
        if (layoutNode.isObservationValid) {
            layoutNode.requestRelayout()
        }
    }

    private val onCommitAffectingLayoutModifierInLookahead: (LayoutNode) -> Unit = { layoutNode ->
        if (layoutNode.isObservationValid) {
            layoutNode.requestLookaheadRelayout()
        }
    }

    private val onCommitAffectingLookahead: (LayoutNode) -> Unit = { layoutNode ->
        if (layoutNode.isObservationValid) {
            layoutNode.requestLookaheadRelayout()
        }
    }

    /** Observe snapshot reads during layout of [node], executed in [block]. */
    // inlined as used only in one place to not add extra function call overhead
    internal inline fun observeLayoutSnapshotReads(node: LayoutNode, noinline block: () -> Unit) {
        observeReads(node, onCommitAffectingLayout, block)
    }

    /** Observe snapshot reads during layout of [node], executed in [block]. */
    // inlined as used only in one place to not add extra function call overhead
    internal inline fun observeLayoutSnapshotReadsAffectingLookahead(
        node: LayoutNode,
        noinline block: () -> Unit,
    ) {
        observeReads(node, onCommitAffectingLookahead, block)
    }

    /** Observe snapshot reads during layout of [node]'s LayoutModifiers, executed in [block]. */
    // inlined as used only in one place to not add extra function call overhead
    internal inline fun observeLayoutModifierSnapshotReads(
        node: LayoutNode,
        noinline block: () -> Unit,
    ) {
        observeReads(node, onCommitAffectingLayoutModifier, block)
    }

    /** Observe snapshot reads during layout of [node]'s LayoutModifiers, executed in [block]. */
    // inlined as used only in one place to not add extra function call overhead
    internal inline fun observeLayoutModifierSnapshotReadsAffectingLookahead(
        node: LayoutNode,
        noinline block: () -> Unit,
    ) {
        observeReads(node, onCommitAffectingLayoutModifierInLookahead, block)
    }

    /** Observe snapshot reads during measure of [node], executed in [block]. */
    // inlined as used only in one place to not add extra function call overhead
    internal inline fun observeMeasureSnapshotReads(node: LayoutNode, noinline block: () -> Unit) {
        observeReads(node, onCommitAffectingMeasure, block)
    }

    /** Observe snapshot reads during measure of [node], executed in [block]. */
    // inlined as used only in one place to not add extra function call overhead
    internal inline fun observeMeasureSnapshotReadsAffectingLookahead(
        node: LayoutNode,
        noinline block: () -> Unit,
    ) {
        observeReads(node, onCommitAffectingLookaheadMeasure, block)
    }

    // inlined as used only in one place to not add extra function call overhead
    internal inline fun observeSemanticsReads(node: LayoutNode, noinline block: () -> Unit) {
        observeReads(node, onCommitAffectingSemantics, block)
    }

    /**
     * Observe snapshot reads for any target, allowing consumers to determine how to respond to
     * state changes.
     */
    // inlined as used only in one place to not add extra function call overhead
    internal inline fun <T : ObservationTarget> observeReads(
        target: T,
        noinline onChanged: (T) -> Unit,
        noinline block: () -> Unit,
    ) {
        val observer = observer
        if (observer != null) {
            observer.observeReads(target, onChanged, block)
        } else {
            // Non-null whenever observer == null; enforced by private constructors.
            delegate!!.observeReads(target, onChanged, block)
        }
    }

    internal fun clearInvalidObservations() {
        val observer = observer
        if (observer != null) {
            observer.clearIf { !(it as ObservationTarget).isObservationValid }
        } else {
            delegate!!.clearInvalidObservations()
        }
    }

    internal fun clear(target: Any) {
        val observer = observer
        if (observer != null) {
            observer.clear(target)
        } else {
            delegate!!.clear(target)
        }
    }

    internal fun startObserving() {
        val observer = observer
        if (observer != null) {
            observer.start()
        } else {
            delegate!!.startObserving()
        }
    }

    internal fun stopObserving() {
        val observer = observer
        if (observer != null) {
            observer.stop()
            observer.clear()
        } else {
            delegate!!.stopObserving()
        }
    }
}

/** Receives all snapshot read observation and lifecycle calls of an [OwnerSnapshotObserver]. */
internal interface ObservationDelegate {
    /**
     * Executes [block], observing the snapshot state it reads, and calls [onChanged] with [target]
     * when any of that state changes.
     */
    fun <T : ObservationTarget> observeReads(target: T, onChanged: (T) -> Unit, block: () -> Unit)

    fun clear(target: Any)

    fun clearInvalidObservations()

    fun startObserving()

    fun stopObserving()
}
