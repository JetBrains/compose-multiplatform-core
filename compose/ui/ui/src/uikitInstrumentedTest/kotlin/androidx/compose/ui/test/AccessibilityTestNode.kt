/*
 * Copyright 2024 The Android Open Source Project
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

package androidx.compose.ui.test

import androidx.compose.ui.platform.accessibility.CMPAccessibilityTraitIsEditing
import androidx.compose.ui.platform.accessibility.CMPAccessibilityTraitSecureTextField
import androidx.compose.ui.platform.accessibility.CMPAccessibilityTraitTabButton
import androidx.compose.ui.platform.accessibility.CMPAccessibilityTraitTextView
import androidx.compose.ui.platform.accessibility.CMPAccessibilityTraitToggle
import androidx.compose.test.utils.moveFocusInHeading
import androidx.compose.test.utils.performInitialFocusMovement
import androidx.compose.ui.test.utils.DpRectZero
import androidx.compose.ui.test.utils.objcClassName
import androidx.compose.ui.test.utils.intersect
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.toDpRect
import androidx.compose.ui.unit.width
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.cinterop.ExperimentalForeignApi
import org.jetbrains.skiko.OS
import org.jetbrains.skiko.OSVersion
import org.jetbrains.skiko.available
import platform.Foundation.NSAttributedString
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIAccessibilityContainerType
import platform.UIKit.UIAccessibilityContainerTypeDataTable
import platform.UIKit.UIAccessibilityContainerTypeLandmark
import platform.UIKit.UIAccessibilityContainerTypeList
import platform.UIKit.UIAccessibilityContainerTypeNone
import platform.UIKit.UIAccessibilityContainerTypeSemanticGroup
import platform.UIKit.UIAccessibilityElement
import platform.UIKit.UIAccessibilityElementFocusedNotification
import platform.UIKit.UIAccessibilityFocusedElementKey
import platform.UIKit.UIAccessibilityTraitAdjustable
import platform.UIKit.UIAccessibilityTraitAllowsDirectInteraction
import platform.UIKit.UIAccessibilityTraitButton
import platform.UIKit.UIAccessibilityTraitCausesPageTurn
import platform.UIKit.UIAccessibilityTraitHeader
import platform.UIKit.UIAccessibilityTraitImage
import platform.UIKit.UIAccessibilityTraitKeyboardKey
import platform.UIKit.UIAccessibilityTraitLink
import platform.UIKit.UIAccessibilityTraitNone
import platform.UIKit.UIAccessibilityTraitNotEnabled
import platform.UIKit.UIAccessibilityTraitPlaysSound
import platform.UIKit.UIAccessibilityTraitSearchField
import platform.UIKit.UIAccessibilityTraitSelected
import platform.UIKit.UIAccessibilityTraitStartsMediaSession
import platform.UIKit.UIAccessibilityTraitStaticText
import platform.UIKit.UIAccessibilityTraitSummaryElement
import platform.UIKit.UIAccessibilityTraitSupportsZoom
import platform.UIKit.UIAccessibilityTraitTabBar
import platform.UIKit.UIAccessibilityTraitToggleButton
import platform.UIKit.UIAccessibilityTraitUpdatesFrequently
import platform.UIKit.UIAccessibilityTraits
import platform.UIKit.UIFocusHeading
import platform.UIKit.UIFocusHeadingNext
import platform.UIKit.UIFocusHeadingPrevious
import platform.UIKit.UIFocusSystem
import platform.UIKit.UITraitEnvironmentLayoutDirection
import platform.UIKit.UITraitEnvironmentLayoutDirectionRightToLeft
import platform.UIKit.UIView
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.UIKit.accessibilityAttributedLabel
import platform.UIKit.accessibilityAttributedValue
import platform.UIKit.accessibilityContainerType
import platform.UIKit.accessibilityCustomActions
import platform.UIKit.accessibilityElementAtIndex
import platform.UIKit.accessibilityElementCount
import platform.UIKit.accessibilityElements
import platform.UIKit.accessibilityFrame
import platform.UIKit.accessibilityLabel
import platform.UIKit.accessibilityTraits
import platform.UIKit.accessibilityValue
import platform.UIKit.automationElements
import platform.UIKit.isAccessibilityElement
import platform.darwin.NSIntegerMax
import platform.darwin.NSObject

/**
 * Constructs an accessibility tree representation of the UI hierarchy starting from the window.
 *
 * This function traverses the accessibility elements and their children to build a structured
 * node tree with information about accessibility properties, allowing for analysis and testing
 * of the accessibility features of the UI.
 *
 * @return The root node of the accessibility tree representing the current UI hierarchy,
 * or null if the tree cannot be constructed.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun UIKitInstrumentedTest.getAccessibilityTree(): AccessibilityTestNode {
    fun buildNode(element: NSObject, isAccessibilityElementContent: Boolean): AccessibilityTestNode {
        val children = mutableListOf<AccessibilityTestNode>()
        val accessibilityElementContent = isAccessibilityElementContent || element.isAccessibilityElement

        if (element.accessibilityElements() != null) {
            element.accessibilityElements()?.forEach {
                children.add(buildNode(it as NSObject, accessibilityElementContent))
            }
        } else if (element is UIView) {
            element.subviews.forEach {
                children.add(buildNode(it as UIView, accessibilityElementContent))
            }
        } else if (available(OS.Ios to OSVersion(major = 17)) &&
            (element.automationElements?.isNotEmpty() ?: false)
        ) {
            // iOS Automation uses `automationElements` to build the semantics tree inside the
            // accessibility element.
            // Exceptions are UIKit elements that use private logic to build their semantics tree
            // for automation.
            element.automationElements?.forEach {
                children.add(buildNode(it as NSObject, accessibilityElementContent))
            }
        } else {
            val count = element.accessibilityElementCount()
            if (count == NSIntegerMax) {
                when (element) {
                    is UIView -> {
                        element.subviews.forEach {
                            children.add(buildNode(it as UIView, accessibilityElementContent))
                        }
                    }

                    is UIWindowScene -> {
                        element.windows.filter { !(it as UIWindow).isHidden() }.forEach {
                            children.add(buildNode(it as UIWindow, accessibilityElementContent))
                        }
                    }
                }
            } else if (count > 0) {
                (0 until count).forEach {
                    val child = element.accessibilityElementAtIndex(it) as NSObject
                    children.add(buildNode(child, accessibilityElementContent))
                }
            } else if (element is UIView) {
                element.subviews.forEach {
                    children.add(buildNode(it as UIView, accessibilityElementContent))
                }
            } else if (element is UIWindowScene) {
                element.windows.filter { !(it as UIWindow).isHidden() }.forEach {
                    children.add(buildNode(it as UIWindow, accessibilityElementContent))
                }
            }
        }

        return AccessibilityTestNode(
            isAccessibilityElement = element.isAccessibilityElement,
            identifier = (element as? UIAccessibilityElement)?.accessibilityIdentifier,
            label = element.accessibilityLabel,
            accessibilityLabel = element.accessibilityAttributedLabel,
            value = element.accessibilityValue,
            accessibilityValue = element.accessibilityAttributedValue,
            frame = element.accessibilityFrame.toDpRect(),
            containerType = element.accessibilityContainerType,
            children = children,
            traits = allAccessibilityTraits.keys.filter {
                element.accessibilityTraits and it != 0.toULong()
            },
            element = element
        ).also { node ->
            children.forEach { it.parent = node }
        }
    }

    return buildNode(appDelegate.window!!.windowScene!!, isAccessibilityElementContent = false)
}

private val allAccessibilityTraits = mutableMapOf(
    UIAccessibilityTraitNone to "UIAccessibilityTraitNone",
    UIAccessibilityTraitButton to "UIAccessibilityTraitButton",
    UIAccessibilityTraitLink to "UIAccessibilityTraitLink",
    UIAccessibilityTraitHeader to "UIAccessibilityTraitHeader",
    UIAccessibilityTraitSearchField to "UIAccessibilityTraitSearchField",
    UIAccessibilityTraitImage to "UIAccessibilityTraitImage",
    UIAccessibilityTraitSelected to "UIAccessibilityTraitSelected",
    UIAccessibilityTraitPlaysSound to "UIAccessibilityTraitPlaysSound",
    UIAccessibilityTraitKeyboardKey to "UIAccessibilityTraitKeyboardKey",
    UIAccessibilityTraitStaticText to "UIAccessibilityTraitStaticText",
    UIAccessibilityTraitSummaryElement to "UIAccessibilityTraitSummaryElement",
    UIAccessibilityTraitNotEnabled to "UIAccessibilityTraitNotEnabled",
    UIAccessibilityTraitUpdatesFrequently to "UIAccessibilityTraitUpdatesFrequently",
    UIAccessibilityTraitStartsMediaSession to "UIAccessibilityTraitStartsMediaSession",
    UIAccessibilityTraitAdjustable to "UIAccessibilityTraitAdjustable",
    UIAccessibilityTraitAllowsDirectInteraction to "UIAccessibilityTraitAllowsDirectInteraction",
    UIAccessibilityTraitCausesPageTurn to "UIAccessibilityTraitCausesPageTurn",
    UIAccessibilityTraitTabBar to "UIAccessibilityTraitTabBar",
    CMPAccessibilityTraitTextView to "CMPAccessibilityTraitTextView",
    CMPAccessibilityTraitIsEditing to "CMPAccessibilityTraitIsEditing",
    CMPAccessibilityTraitToggle to "CMPAccessibilityTraitToggle",
    CMPAccessibilityTraitSecureTextField to "CMPAccessibilityTraitSecureTextField",
    CMPAccessibilityTraitTabButton to "CMPAccessibilityTraitTabButton",
).let {
    if (available(OS.Ios to OSVersion(major = 17))) {
        it[UIAccessibilityTraitToggleButton] = "UIAccessibilityTraitToggleButton"
        it[UIAccessibilityTraitSupportsZoom] = "UIAccessibilityTraitSupportsZoom"
    }
    it as Map<UIAccessibilityTraits, String>
}

private val allContainerTypes = mapOf(
    UIAccessibilityContainerTypeNone to "UIAccessibilityContainerTypeNone",
    UIAccessibilityContainerTypeDataTable to "UIAccessibilityContainerTypeDataTable",
    UIAccessibilityContainerTypeList to "UIAccessibilityContainerTypeList",
    UIAccessibilityContainerTypeLandmark to "UIAccessibilityContainerTypeLandmark",
    UIAccessibilityContainerTypeSemanticGroup to "UIAccessibilityContainerTypeSemanticGroup",
)

/**
 * Represents a node in an accessibility tree, which is used for testing accessibility features
 * within a UI hierarchy. This class captures various accessibility properties of UI components
 * and structures them into a tree.
 */
internal class AccessibilityTestNode(
    var isAccessibilityElement: Boolean? = null,
    var identifier: String? = null,
    var label: String? = null,
    var accessibilityLabel: NSAttributedString? = null,
    var value: String? = null,
    var accessibilityValue: NSAttributedString? = null,
    var frame: DpRect? = null,
    var containerType: UIAccessibilityContainerType? = null,
    var children: List<AccessibilityTestNode>? = null,
    var traits: List<UIAccessibilityTraits>? = null,
    var element: NSObject? = null,
    var parent: AccessibilityTestNode? = null,
) {
    fun copyWith(children: List<AccessibilityTestNode>?) = AccessibilityTestNode(
        isAccessibilityElement = isAccessibilityElement,
        identifier = identifier,
        label = label,
        accessibilityLabel = accessibilityLabel,
        value = value,
        accessibilityValue = accessibilityValue,
        frame = frame,
        containerType = containerType,
        children = children,
        traits = traits,
        element = element,
    ).also { copy -> children?.forEach { it.parent = copy } }

    fun node(builder: AccessibilityTestNode.() -> Unit) {
        children = (children ?: emptyList()) + AccessibilityTestNode().apply(builder)
    }

    /** Adds a group of nodes in traversal order for [layoutDirection]. */
    fun node(
        layoutDirection: UITraitEnvironmentLayoutDirection,
        builder: AccessibilityTestNode.() -> Unit
    ) {
        val nodes = AccessibilityTestNode().apply(builder).children.orEmpty()
        children = (children ?: emptyList()) + if (
            layoutDirection == UITraitEnvironmentLayoutDirectionRightToLeft
        ) {
            nodes.reversed()
        } else {
            nodes
        }
    }

    fun traits(vararg trait: UIAccessibilityTraits) {
        traits = (traits ?: emptyList()) + trait
    }

    fun validate(actualNode: AccessibilityTestNode?) {
        isAccessibilityElement?.let {
            assertEquals(it, actualNode?.isAccessibilityElement)
        }
        identifier?.let {
            assertEquals(it, actualNode?.identifier)
        }
        label?.let {
            assertEquals(it, actualNode?.label)
        }
        accessibilityLabel?.let {
            assertNotNull(actualNode?.accessibilityLabel, "Accessibility label should not be null")
            assertTrue(it.isEqual(actualNode.accessibilityLabel), "Accessibility label should be equal")
        }
        value?.let {
            assertEquals(it, actualNode?.value)
        }
        accessibilityValue?.let {
            assertNotNull(actualNode?.accessibilityValue, "Accessibility value should not be null")
            assertTrue(it.isEqual(actualNode.accessibilityValue), "Accessibility value should be equal")
        }
        frame?.let {
            assertEquals(it, actualNode?.frame)
        }
        traits?.let {
            assertEquals(it.toSet(), actualNode?.traits?.toSet())
        }
        containerType?.let {
            assertEquals(it, actualNode?.containerType)
        }
        children?.let {
            assertEquals(it.count(), actualNode?.children?.count())
            it.zip(actualNode?.children ?: emptyList()).forEach { (validator, child) ->
                validator.validate(child)
            }
        }
    }

    val hasAccessibilityComponents: Boolean = identifier != null ||
        isAccessibilityElement == true ||
        label != null ||
        value != null ||
        traits?.isNotEmpty() == true

    fun printTree(): String {
        val builder = StringBuilder()

        fun print(node: AccessibilityTestNode, level: Int) {
            val indent = "    ".repeat(level)
            builder.append(indent)
            builder.append(node.label ?: node.identifier ?: "other")
            builder.append(" - ${node.frame}")
            node.element?.let {
                builder.append(" - <${it::class}>")
            }
            builder.appendLine()

            val fieldIndent = "$indent |"
            if (node.isAccessibilityElement == true) {
                builder.appendLine("$fieldIndent isAccessibilityElement: true")
            }
            node.identifier?.let {
                builder.appendLine("$fieldIndent accessibilityIdentifier: $it")
            }
            node.label?.let { builder.appendLine("$fieldIndent accessibilityLabel: $it") }
            if (node.traits?.isNotEmpty() == true) {
                builder.appendLine("$fieldIndent accessibilityTraits:")
                node.traits?.forEach {
                    builder.appendLine("$fieldIndent  - ${allAccessibilityTraits.getValue(it)}")
                }
            }
            node.containerType?.takeIf { it != UIAccessibilityContainerTypeNone }?.let {
                val typeString = allContainerTypes[it] ?: "Unknown: $it"
                builder.appendLine("$fieldIndent accessibilityContainerType: $typeString")
            }
            node.value?.let { builder.appendLine("$fieldIndent accessibilityValue: $it") }
            node.element?.accessibilityCustomActions?.takeIf { it.isNotEmpty() }?.let {
                builder.appendLine("$fieldIndent accessibilityCustomActions: $it")
            }

            node.children?.forEach { print(it, level + 1) }
        }
        print(this, level = 0)

        return builder.toString()
    }

    override fun toString(): String =
        "AccessibilityTestNode(" +
            "isAccessibilityElement=$isAccessibilityElement, " +
            "identifier=$identifier, " +
            "label=$label, " +
            "accessibilityLabel=$accessibilityLabel, " +
            "value=$value, " +
            "accessibilityValue=$accessibilityValue, " +
            "frame=$frame, " +
            "containerType=$containerType, " +
            "traits=$traits, " +
            "element=$element, " +
            "children=$children, " +
            "parent=${parent?.shallowToString()}" +
            ")"

    private fun shallowToString(): String =
        "AccessibilityTestNode(identifier=$identifier, label=$label, frame=$frame)"
}

/**
 * Normalizes the accessibility nodes tree by analyzing its properties and children.
 * Removes all element that are not accessibility elements or does not work as elements containers.
 */
internal fun AccessibilityTestNode.normalized(): AccessibilityTestNode? {
    val normalizedChildren = children?.flatMap { child ->
        child.normalized()?.let {
            if (it.hasAccessibilityComponents || (it.children?.count() ?: 0) > 1) {
                listOf(it)
            } else {
                it.children
            }
        } ?: emptyList()
    } ?: emptyList()

    return if (hasAccessibilityComponents || normalizedChildren.count() > 1) {
        this.copyWith(children = normalizedChildren)
    } else if (normalizedChildren.count() == 1) {
        normalizedChildren.single()
    } else {
        null
    }
}

internal val AccessibilityTestNode.isVisibleInContainer: Boolean get() {
    var frame = this.frame ?: DpRectZero()
    var iterator = parent
    while (iterator != null && iterator.element !is UIWindow) {
        frame = frame.intersect(iterator.frame ?: DpRectZero())
        iterator = iterator.parent
    }

    return frame.width >= 1.dp && frame.height >= 1.dp
}

internal fun AccessibilityTestNode.assertVisibleInContainer() {
    assertTrue(
        isVisibleInContainer,
        "Element with frame ${this.frame} ($frame) is not visible or has very small size"
    )
}

/**
 * Asserts that the current accessibility tree matches the expected structure defined in the
 * provided lambda. The expected structure is defined by configuring an `AccessibilityTestNode`,
 * which is then validated against the actual normalized accessibility tree. This function waits
 * for the UI to be idle before performing the validation.
 *
 * @param expected A lambda that allows the caller to specify the expected structure and properties
 * of the accessibility tree.
 */
internal fun UIKitInstrumentedTest.assertAccessibilityTree(
    expected: AccessibilityTestNode.() -> Unit
) {
    val validator = AccessibilityTestNode()
    with(validator, expected)
    assertAccessibilityTree(validator)
}

internal fun UIKitInstrumentedTest.findNodeWithTag(tag: String) = findNodeWithTagOrNull(tag)
    ?: run {
        println("Actual accessibility tree:")
        println(getAccessibilityTree().printTree())
        fail("Unable to find node with identifier: $tag")
    }

internal fun UIKitInstrumentedTest.findNodeWithTagOrNull(tag: String) = firstNodeOrNull {
    it.identifier == tag
}

internal fun UIKitInstrumentedTest.findNodeWithLabel(label: String) = findNodeWithLabelOrNull(label)
    ?: run {
        println("Actual accessibility tree:")
        println(getAccessibilityTree().printTree())
        fail("Unable to find node with label: $label")
    }

internal fun UIKitInstrumentedTest.findNodeWithLabelOrNull(label: String) = firstNodeOrNull {
    it.label == label
}

internal fun UIKitInstrumentedTest.firstNodeOrNull(
    isValid: (AccessibilityTestNode) -> Boolean
): AccessibilityTestNode? = findAllNodes(isValid).firstOrNull()

internal fun UIKitInstrumentedTest.findAllNodes(
    isValid: (AccessibilityTestNode) -> Boolean
): Sequence<AccessibilityTestNode> {
    waitForIdle()

    val actualTreeRoot = getAccessibilityTree()
    fun getAllNodes(node: AccessibilityTestNode): Sequence<AccessibilityTestNode> = sequence {
        if (isValid(node)) {
            yield(node)
        }
        node.children?.forEach { child ->
            yieldAll(getAllNodes(child))
        }
    }
    return getAllNodes(actualTreeRoot)
}

/**
 * Asserts that the current accessibility tree matches the expected structure defined in the
 * provided lambda. The expected structure is defined by configuring an `AccessibilityTestNode`,
 * which is then validated against the actual normalized accessibility tree. This function waits
 * for the UI to be idle before performing the validation.
 *
 * @param expected The expected accessibility tree structure represented by an instance of
 * `AccessibilityTestNode`.
 */
internal fun UIKitInstrumentedTest.assertAccessibilityTree(expected: AccessibilityTestNode) {
    waitForIdle()

    val actualTreeRoot = getAccessibilityTree()
    val normalizedTree = actualTreeRoot.normalized()

    try {
        expected.validate(normalizedTree)
    } catch (e: Throwable) {
        val message = "Unable to validate accessibility tree. Expected normalized tree:\n\n" +
            "${expected.printTree()}\n" +
            "Normalized tree:\n\n${normalizedTree?.printTree()}\n" +
            "Actual tree:\n\n${actualTreeRoot.printTree()}\n"
        println(message)

        throw e
    }
}

/**
 * Posts `UIAccessibilityElementFocusedNotification` for the [element], as iOS does when an
 * assistive technology such as VoiceOver moves its focus to it.
 */
internal fun postAccessibilityElementFocused(element: NSObject?) {
    NSNotificationCenter.defaultCenter.postNotificationName(
        aName = UIAccessibilityElementFocusedNotification,
        `object` = null,
        userInfo = mapOf(UIAccessibilityFocusedElementKey to element)
    )
}

/**
 * Returns the element that currently holds the keyboard focus of the focus system: an
 * accessibility element ([UIAccessibilityElement]) of the Compose scene, or the UIKit element
 * that took the focus. `null` when nothing is focused.
 */
internal fun UIFocusSystem.focusedElement(): NSObject? = focusedItem as? NSObject

/**
 * Returns the test tag of the [focusedElement]: the identifier of an accessibility element of
 * the Compose scene, or the class name of any other UIKit element that took the focus.
 */
internal fun UIFocusSystem.focusedTag(): String {
    val item = focusedElement() ?: return "nothing"
    return (item as? UIAccessibilityElement)?.accessibilityIdentifier
        ?: objcClassName(item)
        ?: item.toString()
}

/**
 * Returns the focus system of the window once its focus is on the element tagged [tag]. Fails
 * when the simulator has no focus system, which means Full Keyboard Access is off: the test
 * cannot verify anything without it, and a green run must mean a verified run.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun UIKitInstrumentedTest.startKeyboardFocusAt(tag: String): UIFocusSystem {
    // Loads the accessibility elements, which are the focus items of the Compose scene.
    getAccessibilityTree()
    waitForIdle()

    val focusSystem = UIFocusSystem.focusSystemForEnvironment(appDelegate.window!!)
    assertNotNull(
        focusSystem,
        "No UIFocusSystem: enable Full Keyboard Access on the simulator " +
            "(FullKeyboardAccessEnabled=1 in com.apple.Accessibility); the test cannot run without it"
    )
    // iOS versions like 18 activate Full Keyboard Access without moving the initial focus
    // anywhere, unlike iOS 26 which puts it on the first focusable element itself. Wait for
    // the focus to land; if it does not, perform the initial focus movement that Full Keyboard
    // Access performs itself, and wait again. Timeouts do not fail here: the assertion below
    // reports the actual focus instead of a bare timeout.
    waitFor { focusSystem.focusedTag() == tag }
    if (focusSystem.focusedTag() != tag) {
        focusSystem.performInitialFocusMovement()
        waitForIdle()
        waitFor { focusSystem.focusedTag() == tag }
    }
    assertEquals(
        expected = tag,
        actual = focusSystem.focusedTag(),
        message = "Full Keyboard Access did not put the initial keyboard focus on the first " +
            "element; it focuses the element itself, and no automatic initial focus means " +
            "the simulator runs an iOS version where Full Keyboard Access works differently"
    )
    return focusSystem
}

/**
 * Moves the keyboard focus one step in [heading], as Tab or Shift-Tab do.
 */
@OptIn(ExperimentalForeignApi::class)
private fun UIKitInstrumentedTest.moveKeyboardFocus(focusSystem: UIFocusSystem, heading: UIFocusHeading) {
    assertTrue(
        focusSystem.moveFocusInHeading(heading),
        "UIKit focus movement API is unavailable"
    )
    waitForIdle()
}

/**
 * Moves the keyboard focus one step forward, as Tab does.
 */
internal fun UIKitInstrumentedTest.moveKeyboardFocusForward(focusSystem: UIFocusSystem) {
    moveKeyboardFocus(focusSystem, UIFocusHeadingNext)
}

/**
 * Moves the keyboard focus one step backward, as Shift-Tab does.
 */
internal fun UIKitInstrumentedTest.moveKeyboardFocusBackward(focusSystem: UIFocusSystem) {
    moveKeyboardFocus(focusSystem, UIFocusHeadingPrevious)
}
