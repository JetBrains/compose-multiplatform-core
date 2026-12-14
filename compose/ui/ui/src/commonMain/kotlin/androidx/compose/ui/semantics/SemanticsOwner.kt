/*
 * Copyright 2019 The Android Open Source Project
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

package androidx.compose.ui.semantics

import androidx.collection.IntObjectMap
import androidx.collection.MutableIntObjectMap
import androidx.collection.MutableObjectList
import androidx.compose.ui.ComposeUiFlags
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InteractionBarrierNode
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.isUserInteractionDisabled
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.node.HitTestResult
import androidx.compose.ui.node.LayoutNode
import androidx.compose.ui.node.Nodes
import androidx.compose.ui.node.requireLayoutNode
import androidx.compose.ui.semantics.SemanticsProperties.HideFromAccessibility
import androidx.compose.ui.semantics.SemanticsProperties.InvisibleToUser
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.trace

/** Internal delegate backing a `SemanticsTree`-driven [SemanticsOwner]. */
internal interface TreeBackedSemanticsOwnerDelegate {
    val rootSemanticsNode: SemanticsNode
    val unmergedRootSemanticsNode: SemanticsNode
}

/** Owns [SemanticsNode] objects and notifies listeners of changes to the semantics tree */
public class SemanticsOwner
private constructor(
    private val rootNode: LayoutNode?,
    private val outerSemanticsNode: EmptySemanticsModifier?,
    private val nodes: IntObjectMap<LayoutNode>?,
    private val treeBackedDelegate: TreeBackedSemanticsOwnerDelegate?,
) {
    internal constructor(
        rootNode: LayoutNode,
        outerSemanticsNode: EmptySemanticsModifier,
        nodes: IntObjectMap<LayoutNode>,
    ) : this(rootNode, outerSemanticsNode, nodes, treeBackedDelegate = null)

    internal constructor(
        treeBackedDelegate: TreeBackedSemanticsOwnerDelegate
    ) : this(
        rootNode = null,
        outerSemanticsNode = null,
        nodes = null,
        treeBackedDelegate = treeBackedDelegate,
    )

    /**
     * Lazy virtual-ID map used on Android when a [LayoutNode]-backed [SemanticsOwner] traverses
     * embedded `UiHierarchy` subtrees.
     */
    internal var embeddedVirtualIdMap: Any? = null

    /**
     * The root node of the semantics tree. Does not contain any unmerged data. May contain merged
     * data.
     */
    public val rootSemanticsNode: SemanticsNode
        get() {
            treeBackedDelegate?.let {
                return it.rootSemanticsNode
            }
            return SemanticsNode(rootNode!!, mergingEnabled = true)
        }

    /** Root node of the unmerged semantics tree. */
    public val unmergedRootSemanticsNode: SemanticsNode
        get() {
            treeBackedDelegate?.let {
                return it.unmergedRootSemanticsNode
            }
            return SemanticsNode(
                _outerSemanticsNode = outerSemanticsNode!!,
                _layoutNode = rootNode!!,
                mergingEnabled = false,
                // Forcing an empty SemanticsConfiguration here since the root node will always
                // have an empty config, but if we don't pass this in explicitly here it will try
                // to call `rootNode.collapsedSemantics` which will fail because the LayoutNode
                // is not yet attached when this getter is first called.
                unmergedConfig = SemanticsConfiguration(),
            )
        }

    internal val listeners = MutableObjectList<SemanticsListener>(2)

    internal val rootInfo: SemanticsInfo
        get() = checkNotNull(rootNode) { "Tree-backed SemanticsOwner has no LayoutNode rootInfo" }

    internal fun getSemanticsInfo(semanticsId: Int): SemanticsInfo? {
        return nodes?.get(semanticsId)
    }

    /**
     * Performs semantics hit testing at [position] and calls [onHit] for each hit layout that has
     * semantics, top-most first, until [onHit] returns `true`. Each layout is reported once.
     */
    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    internal fun hitTest(
        position: Offset,
        onHit: (layoutInfo: LayoutInfo) -> Boolean,
    ): LayoutInfo? {
        val root = rootNode ?: return null
        val hitSemanticsEntities = HitTestResult()
        root.hitTestSemantics(
            pointerPosition = position,
            hitSemanticsEntities = hitSemanticsEntities,
        )
        var previous: LayoutNode? = null
        for (i in hitSemanticsEntities.lastIndex downTo 0) {
            val layoutNode = hitSemanticsEntities[i].requireLayoutNode()
            // A layout with several semantics modifiers is hit once per modifier; report it once.
            if (layoutNode === previous) continue
            previous = layoutNode
            if (!layoutNode.nodes.has(Nodes.Semantics)) continue
            val config = layoutNode.semanticsConfiguration
            if (config != null && config.contains(SemanticsProperties.LinkTestMarker)) continue
            if (onHit(layoutNode)) return layoutNode
        }
        return null
    }

    internal fun notifySemanticsChange(
        semanticsInfo: SemanticsInfo,
        previousSemanticsConfiguration: SemanticsConfiguration?,
    ) {
        listeners.forEach { it.onSemanticsChanged(semanticsInfo, previousSemanticsConfiguration) }
    }
}

/**
 * Finds all [SemanticsNode]s in the tree owned by this [SemanticsOwner]. Return the results in a
 * list.
 *
 * @param mergingEnabled set to true if you want the data to be merged.
 * @param skipDeactivatedNodes set to false if you want to collect the nodes which are deactivated.
 *   For example, the children of [androidx.compose.ui.layout.SubcomposeLayout] which are retained
 *   to be reused in future are considered deactivated.
 */
public fun SemanticsOwner.getAllSemanticsNodes(
    mergingEnabled: Boolean,
    skipDeactivatedNodes: Boolean = true,
): List<SemanticsNode> {
    return getAllSemanticsNodesToMap(
            useUnmergedTree = !mergingEnabled,
            skipDeactivatedNodes = skipDeactivatedNodes,
        )
        .values
        .toList()
}

@Suppress("unused")
@Deprecated(message = "Use a new overload instead", level = DeprecationLevel.HIDDEN)
public fun SemanticsOwner.getAllSemanticsNodes(mergingEnabled: Boolean): List<SemanticsNode> =
    getAllSemanticsNodes(mergingEnabled, true)

/**
 * Finds all [SemanticsNode]s in the tree owned by this [SemanticsOwner]. Return the results in a
 * map.
 */
internal fun SemanticsOwner.getAllSemanticsNodesToMap(
    useUnmergedTree: Boolean = false,
    skipDeactivatedNodes: Boolean = true,
): Map<Int, SemanticsNode> {
    val nodes = mutableMapOf<Int, SemanticsNode>()

    fun findAllSemanticNodesRecursive(currentNode: SemanticsNode) {
        nodes[currentNode.id] = currentNode
        currentNode.getChildren(includeDeactivatedNodes = !skipDeactivatedNodes).fastForEach { child
            ->
            findAllSemanticNodesRecursive(child)
        }
    }

    val root = if (useUnmergedTree) unmergedRootSemanticsNode else rootSemanticsNode
    if (!skipDeactivatedNodes || !root.isDeactivated) {
        findAllSemanticNodesRecursive(root)
    }
    return nodes
}

/**
 * Whether this node is meaningful to accessibility services: it isn't [hidden][isHidden] or an
 * inline text link test marker, and it merges descendants, sets a property that accessibility
 * reads, or has an interaction barrier.
 */
internal val SemanticsNode.isImportantForAccessibility: Boolean
    get() = isImportantForAccessibility(includeInteractionBarriers = true)

private fun SemanticsNode.isImportantForAccessibility(
    includeInteractionBarriers: Boolean
): Boolean {
    treeBacking?.let { backing ->
        if (!backing.isImportantForAccessibility) return false
        return if (includeInteractionBarriers) {
            true
        } else {
            _unmergedConfig.isMergingSemanticsOfDescendants ||
                _unmergedConfig.containsImportantForAccessibility()
        }
    }
    return when {
        isHidden -> false
        _unmergedConfig.contains(SemanticsProperties.LinkTestMarker) -> false
        _unmergedConfig.isMergingSemanticsOfDescendants -> true
        _unmergedConfig.containsImportantForAccessibility() -> true
        includeInteractionBarriers && layoutNodeOrNull?.hasInteractionBarrierNode() == true -> true
        else -> false
    }
}

/** Returns whether this node is hidden from accessibility services. */
@Suppress("DEPRECATION")
internal val SemanticsNode.isHidden: Boolean
    // A node is considered hidden if it is transparent, or explicitly is hidden from accessibility.
    // This also checks if the node has been marked as `invisibleToUser`, which is what the
    // `hiddenFromAccessibility` API used to  be named.
    get() =
        when {
            isTransparent -> true
            unmergedConfig.contains(HideFromAccessibility) -> true
            unmergedConfig.contains(InvisibleToUser) -> true
            else -> false
        }

private val DefaultFakeNodeBounds = Rect(0f, 0f, 10f, 10f)

/** Semantics node with adjusted bounds for the uncovered (by siblings) part. */
internal class AdjustedSemanticsNode(
    val semanticsNode: SemanticsNode,
    val adjustedBounds: IntRect,
    val isInMergingHiddenSubtree: Boolean = false,
)

private fun interface UncoveredSemanticsNodeCallback {
    fun visit(
        node: SemanticsNode,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        isInMergingHiddenSubtree: Boolean,
    )
}

@OptIn(ExperimentalComposeUiApi::class)
private class UncoveredSemanticsNodeTraversal(
    private val root: SemanticsNode,
    private val visitor: UncoveredSemanticsNodeCallback,
    private val skipDisabledUserInteraction: Boolean = true,
    private val applyInteractionBarriers: Boolean = true,
) {
    /** Children of every node on the current path. Each level uses its own index range. */
    private val children = ArrayList<SemanticsNode>()
    private val addChild: (SemanticsNode) -> Unit = { child -> children.add(child) }

    fun traverse() {
        val unaccountedSpace = SemanticsRegion()
        unaccountedSpace.setRounded(root.boundsInRoot)
        findAllSemanticNodesRecursive(
            currentNode = root,
            region = SemanticsRegion(),
            unaccountedSpace = unaccountedSpace,
            isInMergingHiddenSubtree = false,
            isInDisabledSubtree = false,
        )
    }

    /** Appends the children of [node] to [children] and returns the index of the first one. */
    private fun collectChildren(node: SemanticsNode): Int {
        val start = children.size
        node.forEachAccessibilityChild(addChild)
        return start
    }

    private fun removeChildren(start: Int) {
        while (children.size > start) children.removeAt(children.lastIndex)
    }

    private fun visitRegion(node: SemanticsNode, region: SemanticsRegion, isHidden: Boolean) {
        region.updateBounds()
        visitor.visit(
            node,
            region.boundsLeft,
            region.boundsTop,
            region.boundsRight,
            region.boundsBottom,
            isHidden,
        )
    }

    private fun addFakeNode(node: SemanticsNode, isInMergingHiddenSubtree: Boolean) {
        val parentNode = node.parent
        // use parent bounds for fake node
        val boundsForFakeNode =
            if (parentNode?.layoutInfo?.isPlaced == true) {
                parentNode.boundsInRoot
            } else {
                DefaultFakeNodeBounds
            }
        visitor.visit(
            node,
            boundsForFakeNode.left.fastRoundToInt(),
            boundsForFakeNode.top.fastRoundToInt(),
            boundsForFakeNode.right.fastRoundToInt(),
            boundsForFakeNode.bottom.fastRoundToInt(),
            isInMergingHiddenSubtree,
        )
    }

    /**
     * Helper to add descendants of a merging node that is partially visible in its scrolling
     * container. This method is similar to [findAllSemanticNodesRecursive] but handles both clipped
     * and unclipped bounds and uses a merging parent (not a root) for unaccounted space.
     */
    private fun addDescendantsOfMergingNodePartiallyVisibleInScrollParent(
        currentNode: SemanticsNode,
        region: SemanticsRegion,
        unaccountedSpace: SemanticsRegion,
        isInMergingHiddenSubtree: Boolean,
        isInDisabledSubtree: Boolean,
    ) {
        val isCurrentDisabled =
            isInDisabledSubtree ||
                (currentNode.treeBacking?.isInUserInteractionDisabledSubtree
                    ?: (currentNode.layoutNodeOrNull?.isUserInteractionDisabled() == true))
        if (skipDisabledUserInteraction && isCurrentDisabled) {
            return
        }
        if (!currentNode.isPlaced || !currentNode.isAttached || unaccountedSpace.isEmpty) {
            // The node not attached because this could be a fake node, so we should add it
            if (currentNode.isFake) addFakeNode(currentNode, isInMergingHiddenSubtree)
            return
        }

        // Use unclipped bounds for intersection and reporting within this context only if the
        // node is fully off-screen. Otherwise, continue using the clipped bounds.
        val currentBounds =
            currentNode.touchBoundsInRoot.run {
                if (isEmpty) currentNode.unclippedBoundsInRoot else this
            }
        val left = currentBounds.left.fastRoundToInt()
        val top = currentBounds.top.fastRoundToInt()
        val right = currentBounds.right.fastRoundToInt()
        val bottom = currentBounds.bottom.fastRoundToInt()
        region.set(left, top, right, bottom)
        val isCurrentHidden =
            isInMergingHiddenSubtree ||
                (currentNode._unmergedConfig.isMergingSemanticsOfDescendants &&
                    currentNode._unmergedConfig.contains(HideFromAccessibility))
        if (region.intersect(unaccountedSpace)) {
            // For nodes that are partially visible in the root, we will continue reporting
            // their clipped bounds. However, if the node is *fully* off-screen, we will add
            // them with their unclipped bounds. But to send the correct signal to
            // the accessibility services, we will mark them as invisible to user
            visitRegion(currentNode, region, isCurrentHidden)

            val start = collectChildren(currentNode)
            for (i in children.lastIndex downTo start) {
                addDescendantsOfMergingNodePartiallyVisibleInScrollParent(
                    children[i],
                    region,
                    unaccountedSpace,
                    isCurrentHidden,
                    isCurrentDisabled,
                )
            }
            removeChildren(start)
            if (!isCurrentDisabled && currentNode.shouldSubtractFromUnaccountedSpace()) {
                unaccountedSpace.difference(left, top, right, bottom)
            }
        }
    }

    fun findAllSemanticNodesRecursive(
        currentNode: SemanticsNode,
        region: SemanticsRegion,
        unaccountedSpace: SemanticsRegion,
        isInMergingHiddenSubtree: Boolean,
        isInDisabledSubtree: Boolean,
    ) {
        val isRoot = currentNode.id == root.id
        val isCurrentDisabled =
            isInDisabledSubtree ||
                (!isRoot &&
                    (currentNode.treeBacking?.isInUserInteractionDisabledSubtree
                        ?: (currentNode.layoutNodeOrNull?.isUserInteractionDisabled() == true)))
        if (!isRoot && skipDisabledUserInteraction && isCurrentDisabled) {
            return
        }
        val notAttachedOrPlaced = !currentNode.isPlaced || !currentNode.isAttached
        if ((unaccountedSpace.isEmpty && !isRoot) || (notAttachedOrPlaced && !currentNode.isFake)) {
            return
        }
        if (currentNode.isFake) {
            addFakeNode(currentNode, isInMergingHiddenSubtree)
            return
        }
        val touchBoundsInRoot = currentNode.touchBoundsInRoot
        val touchLeft = touchBoundsInRoot.left.fastRoundToInt()
        val touchTop = touchBoundsInRoot.top.fastRoundToInt()
        val touchRight = touchBoundsInRoot.right.fastRoundToInt()
        val touchBottom = touchBoundsInRoot.bottom.fastRoundToInt()
        val clippedTouchBoundsInRoot = currentNode.clippedTouchBoundsInRoot
        val clippedLeft = clippedTouchBoundsInRoot.left.fastRoundToInt()
        val clippedTop = clippedTouchBoundsInRoot.top.fastRoundToInt()
        val clippedRight = clippedTouchBoundsInRoot.right.fastRoundToInt()
        val clippedBottom = clippedTouchBoundsInRoot.bottom.fastRoundToInt()

        val isCurrentHidden =
            isInMergingHiddenSubtree ||
                (currentNode._unmergedConfig.isMergingSemanticsOfDescendants &&
                    currentNode._unmergedConfig.contains(HideFromAccessibility))

        // Test the actual uncovered Region inside the clipping container (not region.bounds,
        // whose rectangular bounding box would include L-shaped corner overhang).
        region.set(clippedLeft, clippedTop, clippedRight, clippedBottom)

        // Note that the `intersect` call updates the region
        val isUncovered = region.intersect(unaccountedSpace)
        if (
            isUncovered &&
                (clippedLeft != touchLeft ||
                    clippedTop != touchTop ||
                    clippedRight != touchRight ||
                    clippedBottom != touchBottom)
        ) {
            region.set(touchLeft, touchTop, touchRight, touchBottom)
            region.intersect(unaccountedSpace)
        }
        if (isUncovered) {
            visitRegion(currentNode, region, isCurrentHidden)

            // Children could be drawn outside of parent, but we are using clipped bounds for
            // accessibility now, so let's put the children recursion inside of this if. If
            // later we decide to support children drawn outside of parent, we can move it out
            // of the `if` block.
            val start = collectChildren(currentNode)

            val shouldIncludeOffscreenChildren =
                ComposeUiFlags.isAccessibilityShouldIncludeOffscreenChildrenEnabled &&
                    currentNode._unmergedConfig.isMergingSemanticsOfDescendants &&
                    currentNode.isPartiallyOffscreenInScrollParent
            if (shouldIncludeOffscreenChildren) {
                // If this is a partially offscreen node inside the scrolling container,
                // and it merges its children, we want to include its children even if they are
                // completely offscreen (for screen-readers experience).
                val childrenUnaccountedRegion = SemanticsRegion()
                childrenUnaccountedRegion.setRounded(currentNode.unclippedBoundsInRoot)
                for (i in children.lastIndex downTo start) {
                    addDescendantsOfMergingNodePartiallyVisibleInScrollParent(
                        children[i],
                        SemanticsRegion(),
                        childrenUnaccountedRegion,
                        isCurrentHidden,
                        isCurrentDisabled,
                    )
                }
            } else {
                for (i in children.lastIndex downTo start) {
                    findAllSemanticNodesRecursive(
                        currentNode = children[i],
                        region = region,
                        unaccountedSpace = unaccountedSpace,
                        isInMergingHiddenSubtree = isCurrentHidden,
                        isInDisabledSubtree = isCurrentDisabled,
                    )
                }
            }
            removeChildren(start)
            if (!isCurrentDisabled && currentNode.shouldSubtractFromUnaccountedSpace()) {
                unaccountedSpace.difference(clippedLeft, clippedTop, clippedRight, clippedBottom)
            }
        } else if (isRoot) {
            // Root view might have WRAP_CONTENT layout params in which case it will have zero
            // bounds if there is no other content with semantics. But we need to always send the
            // root view info as there are some other apps (e.g. Google Assistant) that depend on
            // accessibility info
            visitRegion(currentNode, region, isCurrentHidden)
        }
    }

    private fun SemanticsNode.shouldSubtractFromUnaccountedSpace(): Boolean =
        isImportantForAccessibility(includeInteractionBarriers = applyInteractionBarriers)
}

private fun SemanticsRegion.setRounded(rect: Rect) {
    set(
        rect.left.fastRoundToInt(),
        rect.top.fastRoundToInt(),
        rect.right.fastRoundToInt(),
        rect.bottom.fastRoundToInt(),
    )
}

/**
 * Finds pruned [SemanticsNode]s in the tree owned by this [SemanticsOwner]. A semantics node
 * completely covered by siblings drawn on top of it will be pruned. Return the results in a map.
 */
internal fun SemanticsOwner.getAllUncoveredSemanticsNodesToIntObjectMap(
    customRootNodeId: Int,
    skipDisabledUserInteraction: Boolean = true,
    applyInteractionBarriers: Boolean = true,
    shouldIgnoreNode: (SemanticsNode) -> Boolean,
): IntObjectMap<AdjustedSemanticsNode> {
    // Default capacity chosen to accommodate common scenarios
    val nodes = MutableIntObjectMap<AdjustedSemanticsNode>(48)
    val root = unmergedRootSemanticsNode
    val rootId = root.id
    if (!root.isPlaced || !root.isAttached) {
        return nodes
    }
    trace("forEachUncoveredSemanticsNode") {
        UncoveredSemanticsNodeTraversal(
                root = root,
                visitor = { node, left, top, right, bottom, isHidden ->
                    if (!shouldIgnoreNode(node)) {
                        val virtualViewId = if (node.id == rootId) customRootNodeId else node.id
                        nodes[virtualViewId] =
                            AdjustedSemanticsNode(node, IntRect(left, top, right, bottom), isHidden)
                    }
                },
                skipDisabledUserInteraction = skipDisabledUserInteraction,
                applyInteractionBarriers = applyInteractionBarriers,
            )
            .traverse()
    }
    return nodes
}

/** This is true if the node is partially within the bounds of the scrolling container. */
private val SemanticsNode.isPartiallyOffscreenInScrollParent: Boolean
    get() {
        treeBacking?.let {
            return it.isPartiallyOffscreenInScrollParent
        }
        getScrollableParent()?.let { scrollParent ->
            val nodeCoordinates =
                findCoordinatorToGetBounds()?.takeIf { it.isAttached }?.coordinates
            val parentCoordinatorForBounds =
                scrollParent.findCoordinatorToGetBounds()?.takeIf { it.isAttached }?.coordinates
            if (nodeCoordinates == null || parentCoordinatorForBounds == null) return false
            val unclippedBounds =
                parentCoordinatorForBounds.localBoundingBoxOf(nodeCoordinates, false)
            val parentBounds = Rect(Offset.Zero, parentCoordinatorForBounds.size.toSize())
            val visibleBounds = unclippedBounds.intersect(parentBounds)
            return unclippedBounds != visibleBounds
        }
        return false
    }

private fun SemanticsNode.getScrollableParent(): SemanticsNode? {
    var parent: SemanticsNode? = this.parent
    while (parent != null) {
        if (parent.isScrollNode) return parent
        parent = parent.parent
    }
    return null
}

private val SemanticsNode.isScrollNode: Boolean
    get() {
        return unmergedConfig.contains(SemanticsProperties.VerticalScrollAxisRange) ||
            unmergedConfig.contains(SemanticsProperties.HorizontalScrollAxisRange)
    }

internal fun LayoutNode.hasInteractionBarrierNode(): Boolean {
    val activeBarriers = owner?.focusOwner?.activeInteractionBarriers
    if (activeBarriers != null && activeBarriers.isEmpty()) return false
    val head = nodes.head(Nodes.Semantics) ?: return false
    var curr: Modifier.Node? = head.node
    while (curr != null) {
        if (curr is InteractionBarrierNode) return true
        if (curr.aggregateChildKindSet and Nodes.Semantics.mask == 0) break
        curr = curr.child
    }
    return false
}
