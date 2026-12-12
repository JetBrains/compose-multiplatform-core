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

package androidx.compose.ui.accessibility

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.Button
import androidx.compose.material.Checkbox
import androidx.compose.material.CircularProgressIndicator
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.LinearProgressIndicator
import androidx.compose.material.RadioButton
import androidx.compose.material.RangeSlider
import androidx.compose.material.Scaffold
import androidx.compose.material.Slider
import androidx.compose.material.Switch
import androidx.compose.material.Text
import androidx.compose.material.TextField
import androidx.compose.material.TopAppBar
import androidx.compose.material.TriStateCheckbox
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.interop.runUIKitInstrumentedTestWithInterop
import androidx.compose.ui.platform.accessibility.CMPAccessibilityTraitSecureTextField
import androidx.compose.ui.platform.accessibility.CMPAccessibilityTraitTabButton
import androidx.compose.ui.platform.accessibility.CMPAccessibilityTraitTextView
import androidx.compose.ui.platform.accessibility.CMPAccessibilityTraitToggle
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.text
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.UIKitInstrumentedTest
import androidx.compose.ui.test.assertAccessibilityTree
import androidx.compose.ui.test.findNodeWithLabel
import androidx.compose.ui.test.findNodeWithTag
import androidx.compose.ui.test.firstNodeOrNull
import androidx.compose.ui.test.runUIKitInstrumentedTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.VerbatimTtsAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.withAnnotation
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import org.jetbrains.skiko.OS
import org.jetbrains.skiko.OSVersion
import org.jetbrains.skiko.available
import platform.Foundation.NSAttributedString
import platform.Foundation.NSNumber
import platform.UIKit.UIAccessibilityAnnouncementNotification
import platform.UIKit.UIAccessibilityContainerTypeNone
import platform.UIKit.UIAccessibilityContainerTypeSemanticGroup
import platform.UIKit.UIAccessibilityLayoutChangedNotification
import platform.UIKit.UIAccessibilitySpeechAttributeLanguage
import platform.UIKit.UIAccessibilitySpeechAttributeSpellOut
import platform.UIKit.UIAccessibilityTraitAdjustable
import platform.UIKit.UIAccessibilityTraitButton
import platform.UIKit.UIAccessibilityTraitHeader
import platform.UIKit.UIAccessibilityTraitImage
import platform.UIKit.UIAccessibilityTraitNotEnabled
import platform.UIKit.UIAccessibilityTraitSelected
import platform.UIKit.UIAccessibilityTraitStaticText
import platform.UIKit.UIAccessibilityTraitToggleButton
import platform.UIKit.UITraitEnvironmentLayoutDirection
import platform.UIKit.UITraitEnvironmentLayoutDirectionLeftToRight
import platform.UIKit.UITraitEnvironmentLayoutDirectionRightToLeft
import platform.UIKit.UIView
import platform.UIKit.accessibilityActivate
import platform.UIKit.accessibilityDecrement
import platform.UIKit.accessibilityHint
import platform.UIKit.accessibilityIncrement
import platform.UIKit.accessibilityTraits
import platform.UIKit.accessibilityValue
import platform.UIKit.setAccessibilityLabel
import platform.UIKit.setIsAccessibilityElement

class ComponentsAccessibilitySemanticTest {
    private val layoutDirections = listOf(
        UITraitEnvironmentLayoutDirectionLeftToRight,
        UITraitEnvironmentLayoutDirectionRightToLeft
    )

    private fun runUIKitInstrumentedTestInBothLayoutDirections(
        testBlock: UIKitInstrumentedTest.(UITraitEnvironmentLayoutDirection) -> Unit
    ) = runUIKitInstrumentedTest(params = layoutDirections, testBlock = testBlock)

    @OptIn(ExperimentalMaterialApi::class)
    @Test
    fun testProgressNodesSemantic() = runUIKitInstrumentedTestInBothLayoutDirections { layoutDirection ->
        var sliderValue = 0.4f
        setContent(layoutDirection = layoutDirection) {
            Column {
                Slider(
                    value = sliderValue,
                    onValueChange = { sliderValue = it }
                )
                LinearProgressIndicator(progress = 0.7f)
                RangeSlider(
                    value = 30f..70f,
                    onValueChange = {},
                    valueRange = 0f..100f
                )
            }
        }

        assertAccessibilityTree {
            // Slider
            node {
                isAccessibilityElement = true
                traits(UIAccessibilityTraitAdjustable)
                value = "40%"
            }

            // LinearProgressIndicator
            node {
                isAccessibilityElement = true
                value = "70%"
                traits()
            }

            // Range Slider
            node {
                isAccessibilityElement = true
                traits(UIAccessibilityTraitAdjustable)
                value = "43%"
            }
            node {
                isAccessibilityElement = true
                traits(UIAccessibilityTraitAdjustable)
                value = "57%"
            }
        }
    }

    @Test
    fun testSliderAction() = runUIKitInstrumentedTest {
        var sliderValue = 0.4f
        setContent {
            Slider(
                value = sliderValue,
                onValueChange = { sliderValue = it },
                modifier = Modifier.testTag("Slider")
            )
        }

        var oldValue = sliderValue
        val sliderNode = findNodeWithTag("Slider")
        sliderNode.element?.accessibilityIncrement()
        assertTrue(oldValue < sliderValue)

        oldValue = sliderValue
        sliderNode.element?.accessibilityDecrement()
        assertTrue(oldValue > sliderValue)
    }

    @Test
    fun testToggleAndCheckboxSemantic() = runUIKitInstrumentedTest {
        setContent {
            Column {
                Switch(false, {})
                Checkbox(false, {})
                TriStateCheckbox(ToggleableState.On, {})
                TriStateCheckbox(ToggleableState.Off, {})
                TriStateCheckbox(ToggleableState.Indeterminate, {})
            }
        }

        assertAccessibilityTree {
            // Switch
            node {
                isAccessibilityElement = true
                traits(
                    UIAccessibilityTraitButton,
                    CMPAccessibilityTraitToggle
                )
                if (available(OS.Ios to OSVersion(major = 17))) {
                    traits(UIAccessibilityTraitToggleButton)
                }
                value = "0"
            }
            // Checkbox
            node {
                isAccessibilityElement = true
                traits(
                    UIAccessibilityTraitButton,
                    CMPAccessibilityTraitToggle
                )
                value = "0"
            }
            // ToggleableState.On
            node {
                isAccessibilityElement = true
                traits(
                    UIAccessibilityTraitButton,
                    CMPAccessibilityTraitToggle
                )
                value = "1"
            }
            // ToggleableState.Off
            node {
                isAccessibilityElement = true
                traits(
                    UIAccessibilityTraitButton,
                    CMPAccessibilityTraitToggle
                )
                value = "0"
            }
            // ToggleableState.Indeterminate
            node {
                isAccessibilityElement = true
                traits(
                    UIAccessibilityTraitButton,
                    CMPAccessibilityTraitToggle
                )
            }
        }
    }

    @Test
    fun testToggleableRowSemantic() = runUIKitInstrumentedTest {
        setContent {
            Column {
                Row(
                    modifier = Modifier.toggleable(
                        value = true,
                        role = Role.Switch,
                        onValueChange = {}
                    )
                ) {
                    Text("Setting A")
                    Switch(checked = true, onCheckedChange = null)
                }
                Row(
                    modifier = Modifier.toggleable(
                        value = false,
                        role = Role.Switch,
                        onValueChange = {}
                    )
                ) {
                    Text("Setting B")
                    Switch(checked = false, onCheckedChange = null)
                }
            }
        }

        assertAccessibilityTree {
            node {
                isAccessibilityElement = true
                label = "Setting A"
                traits(
                    UIAccessibilityTraitButton,
                    CMPAccessibilityTraitToggle
                )
                if (available(OS.Ios to OSVersion(major = 17))) {
                    traits(UIAccessibilityTraitToggleButton)
                }
                value = "1"
            }
            node {
                isAccessibilityElement = true
                label = "Setting B"
                traits(
                    UIAccessibilityTraitButton,
                    CMPAccessibilityTraitToggle
                )
                if (available(OS.Ios to OSVersion(major = 17))) {
                    traits(UIAccessibilityTraitToggleButton)
                }
                value = "0"
            }
        }
    }

    @Test
    fun testTabRowSemantic() = runUIKitInstrumentedTest(
        params = listOf("PrimaryTabRow", "SecondaryTabRow")
    ) { tabRowType ->
        var selectedTabIndex by mutableStateOf(0)
        setContent {
            Column {
                val tabs = @Composable {
                    Tab(selected = selectedTabIndex == 0, onClick = { selectedTabIndex = 0 }) {
                        Text("Left")
                    }
                    Tab(selected = selectedTabIndex == 1, onClick = { selectedTabIndex = 1 }) {
                        Text("Right")
                    }
                }
                when (tabRowType) {
                    "PrimaryTabRow" -> PrimaryTabRow(
                        selectedTabIndex = selectedTabIndex,
                        modifier = Modifier.testTag("TabRow"),
                        tabs = tabs
                    )
                    else -> SecondaryTabRow(
                        selectedTabIndex = selectedTabIndex,
                        modifier = Modifier.testTag("TabRow"),
                        tabs = tabs
                    )
                }
                Text("Content")
            }
        }

        // Like the tab buttons of a native UITabBar, the tabs carry the tab button trait next to
        // the button trait, and are kept together in the container of their tab row.
        assertAccessibilityTree {
            node {
                identifier = "TabRow"
                isAccessibilityElement = false
                containerType = UIAccessibilityContainerTypeSemanticGroup
                node {
                    isAccessibilityElement = true
                    label = "Left"
                    traits(
                        UIAccessibilityTraitButton,
                        CMPAccessibilityTraitTabButton,
                        UIAccessibilityTraitSelected
                    )
                }
                node {
                    isAccessibilityElement = true
                    label = "Right"
                    traits(UIAccessibilityTraitButton, CMPAccessibilityTraitTabButton)
                }
            }
            node {
                isAccessibilityElement = true
                label = "Content"
            }
        }
    }

    @Test
    fun testToggleableStateDescriptionTakesPrecedenceOverValue() = runUIKitInstrumentedTest {
        setContent {
            Column {
                Switch(
                    checked = true,
                    onCheckedChange = {},
                    modifier = Modifier.semantics { stateDescription = "Enabled" }
                )
                Switch(checked = false, onCheckedChange = {})
            }
        }

        assertAccessibilityTree {
            node {
                isAccessibilityElement = true
                traits(
                    UIAccessibilityTraitButton,
                    CMPAccessibilityTraitToggle
                )
                if (available(OS.Ios to OSVersion(major = 17))) {
                    traits(UIAccessibilityTraitToggleButton)
                }
                value = "Enabled"
            }
            node {
                isAccessibilityElement = true
                traits(
                    UIAccessibilityTraitButton,
                    CMPAccessibilityTraitToggle
                )
                if (available(OS.Ios to OSVersion(major = 17))) {
                    traits(UIAccessibilityTraitToggleButton)
                }
                value = "0"
            }
        }
    }

    @Test
    fun testSelectedIsNotReportedAsToggle() = runUIKitInstrumentedTest {
        setContent {
            Column {
                RadioButton(
                    selected = true,
                    onClick = {},
                    modifier = Modifier.testTag("SelectedRadio")
                )
                RadioButton(
                    selected = false,
                    onClick = {},
                    modifier = Modifier.testTag("UnselectedRadio")
                )
            }
        }

        // `Selected` is a distinct semantics property from `ToggleableState`: it must keep mapping
        // to the selected trait and must not produce a toggle trait or a toggle value.
        assertAccessibilityTree {
            node {
                isAccessibilityElement = true
                traits(
                    UIAccessibilityTraitButton,
                    UIAccessibilityTraitSelected
                )
            }
            node {
                isAccessibilityElement = true
                traits(UIAccessibilityTraitButton)
            }
        }
        assertNull(findNodeWithTag("SelectedRadio").value)
        assertNull(findNodeWithTag("UnselectedRadio").value)
    }

    @Test
    fun testToggleAndCheckboxAction() = runUIKitInstrumentedTest {
        var switch by mutableStateOf(false)
        var checkbox by mutableStateOf(false)
        var triStateCheckbox by mutableStateOf(ToggleableState.Off)

        setContent {
            Column {
                Switch(
                    checked = switch,
                    onCheckedChange = { switch = it },
                    modifier = Modifier.testTag("Switch")
                )
                Checkbox(
                    checked = checkbox,
                    onCheckedChange = { checkbox = it },
                    modifier = Modifier.testTag("Checkbox")
                )
                TriStateCheckbox(
                    state = triStateCheckbox,
                    onClick = { triStateCheckbox = ToggleableState.On },
                    modifier = Modifier.testTag("TriStateCheckbox")
                )
            }
        }

        findNodeWithTag("Switch").element?.accessibilityActivate()
        assertTrue(switch)
        waitForIdle()
        findNodeWithTag("Switch").element?.accessibilityActivate()
        assertFalse(switch)

        findNodeWithTag("Checkbox").element?.accessibilityActivate()
        assertTrue(checkbox)
        waitForIdle()
        findNodeWithTag("Checkbox").element?.accessibilityActivate()
        assertFalse(checkbox)

        findNodeWithTag("TriStateCheckbox").element?.accessibilityActivate()
        assertEquals(ToggleableState.On, triStateCheckbox)
    }

    @Test
    fun testRadioButtonStateIsUpdatedOnActivation() = runUIKitInstrumentedTest {
        var selected by mutableStateOf(false)
        setContent {
            RadioButton(
                selected = selected,
                onClick = { selected = !selected },
                modifier = Modifier.semantics {
                    stateDescription = selected.toString()
                    testTag = "RadioButton"
                }
            )
        }

        // VoiceOver reads the new state of the element right after activating it, so the state
        // changed by the action must already be reflected when the activation returns.
        val element = findNodeWithTag("RadioButton").element!!
        fun assertState(isSelected: Boolean) {
            assertEquals(
                isSelected,
                element.accessibilityTraits and UIAccessibilityTraitSelected != 0UL,
                "Selected trait"
            )
            assertEquals(isSelected.toString(), element.accessibilityValue, "Value")
        }

        element.accessibilityActivate()
        assertState(isSelected = true)

        waitForIdle()
        element.accessibilityActivate()
        assertState(isSelected = false)
    }

    @Test
    fun testSelectionAndToggleableStateIsUpdatedOnActivation() = runUIKitInstrumentedTest {
        var radioButton by mutableStateOf(false)
        var checkbox by mutableStateOf(false)
        var switch by mutableStateOf(false)
        setContent {
            Column {
                RadioButton(
                    selected = radioButton,
                    onClick = { radioButton = !radioButton },
                    modifier = Modifier.testTag("RadioButton")
                )
                Checkbox(
                    checked = checkbox,
                    onCheckedChange = { checkbox = it },
                    modifier = Modifier.testTag("Checkbox")
                )
                Switch(
                    checked = switch,
                    onCheckedChange = { switch = it },
                    modifier = Modifier.testTag("Switch")
                )
            }
        }

        val radioButtonElement = findNodeWithTag("RadioButton").element!!
        radioButtonElement.accessibilityActivate()
        assertTrue(radioButtonElement.accessibilityTraits and UIAccessibilityTraitSelected != 0UL)

        for (tag in listOf("Checkbox", "Switch")) {
            val element = findNodeWithTag(tag).element!!
            element.accessibilityActivate()
            assertEquals("1", element.accessibilityValue, tag)
        }
    }

    @Test
    fun testActivationPostsNotificationsOnceAfterReturning() = runUIKitInstrumentedTest {
        var count by mutableStateOf(0)
        setContent {
            Column {
                Button(onClick = { count++ }, modifier = Modifier.testTag("Button")) {
                    Text("Add")
                }
                Text(
                    "Count: $count",
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }

        val element = findNodeWithTag("Button").element!!
        waitForIdle()
        accessibilityNotifications.clear()

        element.accessibilityActivate()
        assertTrue(accessibilityNotifications.isEmpty(), "Notifications posted during activation")

        UIKitInstrumentedTest.waitUntil {
            accessibilityNotifications.any {
                it.notification == UIAccessibilityAnnouncementNotification
            }
        }
        // Waits for the main loop to process the invalidations, so a redundant sync would be posted.
        waitForIdle()

        assertEquals(
            listOf(UIAccessibilityLayoutChangedNotification, UIAccessibilityAnnouncementNotification),
            accessibilityNotifications.map { it.notification }
        )
        assertEquals("Count: 1", accessibilityNotifications.last().message)
    }

    @Test
    fun testActivationWithQueuedInvalidationPostsOneLayoutChange() = runUIKitInstrumentedTest {
        var label by mutableStateOf("A")
        setContent {
            Column {
                Button(onClick = {}, modifier = Modifier.testTag("Button")) {
                    Text("Button")
                }
                Text("Label", modifier = Modifier.semantics { contentDescription = label })
            }
        }

        val element = findNodeWithTag("Button").element!!
        waitForIdle()
        accessibilityNotifications.clear()

        // Queues an invalidation that the main loop hasn't processed before the activation.
        label = "B"
        Snapshot.sendApplyNotifications()
        element.accessibilityActivate()

        UIKitInstrumentedTest.waitUntil { accessibilityNotifications.isNotEmpty() }
        waitForIdle()

        assertEquals(
            listOf(UIAccessibilityLayoutChangedNotification),
            accessibilityNotifications.map { it.notification }
        )
    }

    @Test
    fun testRadioButtonSelection() = runUIKitInstrumentedTest {
        var selectedIndex by mutableStateOf(0)

        setContent {
            Column {
                RadioButton(selected = selectedIndex == 0, onClick = { selectedIndex = 0 })
                RadioButton(selected = selectedIndex == 1, onClick = { selectedIndex = 1 })
                RadioButton(
                    selected = selectedIndex == 2,
                    onClick = { selectedIndex = 2 },
                    Modifier.testTag("RadioButton")
                )
            }
        }

        assertAccessibilityTree {
            node {
                isAccessibilityElement = true
                traits(
                    UIAccessibilityTraitButton,
                    UIAccessibilityTraitSelected
                )
            }
            node {
                isAccessibilityElement = true
                traits(UIAccessibilityTraitButton)
            }
            node {
                isAccessibilityElement = true
                traits(UIAccessibilityTraitButton)
            }
        }

        findNodeWithTag("RadioButton").element?.accessibilityActivate()
        assertAccessibilityTree {
            node {
                isAccessibilityElement = true
                traits(UIAccessibilityTraitButton)
            }
            node {
                isAccessibilityElement = true
                traits(UIAccessibilityTraitButton)
            }
            node {
                isAccessibilityElement = true
                traits(
                    UIAccessibilityTraitButton,
                    UIAccessibilityTraitSelected
                )
            }
        }

        selectedIndex = 0
        assertAccessibilityTree {
            node {
                isAccessibilityElement = true
                traits(
                    UIAccessibilityTraitButton,
                    UIAccessibilityTraitSelected
                )
            }
            node {
                isAccessibilityElement = true
                traits(UIAccessibilityTraitButton)
            }
            node {
                isAccessibilityElement = true
                traits(UIAccessibilityTraitButton)
            }
        }
    }

    @Test
    fun testImageSemantics() = runUIKitInstrumentedTest {
        setContent {
            Column {
                Image(
                    ImageBitmap(10, 10),
                    contentDescription = null,
                    modifier = Modifier.testTag("Image 1")
                )
                Image(
                    ImageBitmap(10, 10),
                    contentDescription = null,
                    modifier = Modifier.testTag("Image 2").semantics { role = Role.Image }
                )
                Image(
                    ImageBitmap(10, 10),
                    contentDescription = "Abstract Picture",
                    modifier = Modifier.testTag("Image 3")
                )
            }
        }

        assertAccessibilityTree {
            node {
                isAccessibilityElement = false
                identifier = "Image 1"
                traits()
            }
            node {
                isAccessibilityElement = false
                identifier = "Image 2"
                traits(UIAccessibilityTraitImage)
            }
            node {
                isAccessibilityElement = true
                identifier = "Image 3"
                label = "Abstract Picture"
                traits(UIAccessibilityTraitImage)
            }
        }
    }

    @Test
    fun testTextSemantics() = runUIKitInstrumentedTest {
        setContent {
            Column {
                Text("Static Text", modifier = Modifier.testTag("Text 1"))
                Text("Custom Button", modifier = Modifier.testTag("Text 2").clickable { })
            }
        }

        assertAccessibilityTree {
            node {
                isAccessibilityElement = true
                identifier = "Text 1"
                label = "Static Text"
                traits(UIAccessibilityTraitStaticText)
            }
            node {
                isAccessibilityElement = true
                identifier = "Text 2"
                label = "Custom Button"
                traits(UIAccessibilityTraitButton)
            }
        }
    }

    @Test
    fun testDisabledSemantics() = runUIKitInstrumentedTest {
        setContent {
            Column {
                Button({}, enabled = false) {}
                @Suppress("DEPRECATION")
                TextField("", {}, enabled = false)
                Slider(value = 0f, onValueChange = {}, enabled = false)
                Switch(checked = false, onCheckedChange = {}, enabled = false)
                Checkbox(checked = false, onCheckedChange = {}, enabled = false)
                TriStateCheckbox(state = ToggleableState.Off, onClick = {}, enabled = false)
            }
        }

        assertAccessibilityTree {
            node {
                isAccessibilityElement = true
                traits(
                    UIAccessibilityTraitButton,
                    UIAccessibilityTraitNotEnabled
                )
            }
            node {
                isAccessibilityElement = true
                traits(
                    CMPAccessibilityTraitTextView,
                    UIAccessibilityTraitNotEnabled
                )
            }
            node {
                isAccessibilityElement = true
                traits(
                    UIAccessibilityTraitAdjustable,
                    UIAccessibilityTraitNotEnabled
                )
            }
            // Switch
            node {
                isAccessibilityElement = true
                if (available(OS.Ios to OSVersion(major = 17))) {
                    traits(
                        UIAccessibilityTraitButton,
                        UIAccessibilityTraitToggleButton,
                        UIAccessibilityTraitNotEnabled,
                        CMPAccessibilityTraitToggle
                    )
                } else {
                    traits(
                        UIAccessibilityTraitButton,
                        UIAccessibilityTraitNotEnabled,
                        CMPAccessibilityTraitToggle
                    )
                }
                value = "0"
            }
            // Checkbox
            node {
                isAccessibilityElement = true
                traits(
                    UIAccessibilityTraitButton,
                    UIAccessibilityTraitNotEnabled,
                    CMPAccessibilityTraitToggle
                )
                value = "0"
            }
            // TriStateCheckbox
            node {
                isAccessibilityElement = true
                traits(
                    UIAccessibilityTraitButton,
                    UIAccessibilityTraitNotEnabled,
                    CMPAccessibilityTraitToggle
                )
                value = "0"
            }
        }
    }

    @Test
    fun testHeadingSemantics() = runUIKitInstrumentedTest {
        setContent {
            Scaffold(topBar = {
                TopAppBar {
                    Text("Header", modifier = Modifier.semantics { heading() })
                }
            }) {
                Column {
                    Text("Content")
                }
            }
        }

        assertAccessibilityTree {
            node {
                label = "Header"
                isAccessibilityElement = true
                traits(UIAccessibilityTraitHeader)
            }
            node {
                label = "Content"
                isAccessibilityElement = true
                traits(UIAccessibilityTraitStaticText)
            }
        }
    }

    @Test
    fun testSelectionContainer() = runUIKitInstrumentedTest {
        @Composable
        fun LabeledInfo(label: String, data: String) {
            Text(
                buildAnnotatedString {
                    append("$label: ")
                    append(data)
                }
            )
        }

        setContent {
            SelectionContainer {
                Column {
                    Text("Title")
                    LabeledInfo("Subtitle", "subtitle")
                    LabeledInfo("Details", "details")
                }
            }
        }

        assertAccessibilityTree {
            node {
                label = "Title"
                isAccessibilityElement = true
                traits(UIAccessibilityTraitStaticText)
            }
            node {
                label = "Subtitle: subtitle"
                isAccessibilityElement = true
                traits(UIAccessibilityTraitStaticText)
            }
            node {
                label = "Details: details"
                isAccessibilityElement = true
                traits(UIAccessibilityTraitStaticText)
            }
        }
    }

    @Test
    fun testVisibleNodes() = runUIKitInstrumentedTest {
        var alpha by mutableStateOf(0f)

        setContent {
            Text("Hidden", modifier = Modifier.graphicsLayer {
                this.alpha = alpha
            })
        }

        assertAccessibilityTree {
            label = "Hidden"
            isAccessibilityElement = false
        }

        alpha = 1f
        assertAccessibilityTree {
            label = "Hidden"
            isAccessibilityElement = true
        }
    }

    @Test
    fun testVisibleNodeContainers() = runUIKitInstrumentedTestInBothLayoutDirections { layoutDirection ->
        var alpha by mutableStateOf(0f)

        setContent(layoutDirection = layoutDirection) {
            Column {
                Text("Text 1")
                Row(modifier = Modifier.graphicsLayer {
                    this.alpha = alpha
                }) {
                    Text("Text 2")
                    Text("Text 3")
                }
            }
        }

        assertAccessibilityTree {
            node {
                label = "Text 1"
                isAccessibilityElement = true
            }
            node {
                label = "Text 2"
                isAccessibilityElement = false
            }
            node {
                label = "Text 3"
                isAccessibilityElement = false
            }
        }

        alpha = 1f
        assertAccessibilityTree {
            node {
                label = "Text 1"
                isAccessibilityElement = true
            }
            node {
                label = "Text 2"
                isAccessibilityElement = true
            }
            node {
                label = "Text 3"
                isAccessibilityElement = true
            }
        }
    }

    @Test
    fun testAccessibilityTraversalGrouping() = runUIKitInstrumentedTest {
        setContent {
            Column {
                Column(modifier = Modifier.semantics {
                    isTraversalGroup = true
                    testTag = "Container"
                }) {
                    Text("Text 1")
                    Text("Text 2")
                }
                Text("Text 3")
                Text("Text 4")
            }
        }

        assertAccessibilityTree {
            node {
                identifier = "Container"
                isAccessibilityElement = false
                node {
                    label = "Text 1"
                    isAccessibilityElement = true
                }
                node {
                    label = "Text 2"
                    isAccessibilityElement = true
                }
            }
            node {
                label = "Text 3"
                isAccessibilityElement = true
            }
            node {
                label = "Text 4"
                isAccessibilityElement = true
            }
        }
    }

    @Test
    fun testAccessibilityInterop() = runUIKitInstrumentedTestWithInterop { overlay ->
        setContent {
            Column(modifier = Modifier.testTag("Container")) {
                UIKitView(
                    factory = {
                        val view = UIView()
                        view.setIsAccessibilityElement(true)
                        view.setAccessibilityLabel("Disabled")
                        view
                    },
                    properties = UIKitInteropProperties(
                        isNativeAccessibilityEnabled = false,
                        placedAsOverlay = overlay
                    ),
                    modifier = Modifier.size(10.dp)
                )
                UIKitView(
                    factory = {
                        val view = UIView()
                        view.setIsAccessibilityElement(true)
                        view.setAccessibilityLabel("Enabled")
                        view
                    },
                    properties = UIKitInteropProperties(
                        isNativeAccessibilityEnabled = true,
                        placedAsOverlay = overlay
                    ),
                    modifier = Modifier.size(10.dp)
                )
                UIKitView(
                    factory = {
                        val view = UIView()
                        view.setIsAccessibilityElement(true)
                        view.setAccessibilityLabel("Enabled With Tag")
                        view
                    },
                    properties = UIKitInteropProperties(
                        isNativeAccessibilityEnabled = true,
                        placedAsOverlay = overlay
                    ),
                    modifier = Modifier.testTag("Container Tag").size(10.dp),
                )
                UIKitView(
                    factory = {
                        val view = UIView()
                        view.setIsAccessibilityElement(true)
                        view.setAccessibilityLabel("Non-interactive")
                        view
                    },
                    properties = UIKitInteropProperties(
                        interactionMode = null,
                        isNativeAccessibilityEnabled = true,
                        placedAsOverlay = overlay
                    ),
                    modifier = Modifier.size(10.dp)
                )
            }
        }

        assertAccessibilityTree {
            node {
                identifier = "Container"
                isAccessibilityElement = false
            }
            node {
                label = "Enabled"
                isAccessibilityElement = true
            }
            node {
                identifier = "Container Tag"
                isAccessibilityElement = false
                node {
                    label = "Enabled With Tag"
                    isAccessibilityElement = true
                }
            }
        }
    }

    @Test
    fun testChildrenOfCollapsedNode() = runUIKitInstrumentedTestInBothLayoutDirections { layoutDirection ->
        setContent(layoutDirection = layoutDirection) {
            Column {
                Row(modifier = Modifier.testTag("row").clickable {}) {
                    Text("Foo", modifier = Modifier.testTag("row_title"))
                    Text("Bar", modifier = Modifier.testTag("row_subtitle"))
                }
            }
        }

        assertAccessibilityTree {
            label = "Foo, Bar"
            identifier = "row"
            isAccessibilityElement = true
            traits(UIAccessibilityTraitButton)
            node {
                label = "Foo"
                identifier = "row_title"
                isAccessibilityElement = false
                traits(UIAccessibilityTraitStaticText)
            }
            node {
                label = "Bar"
                identifier = "row_subtitle"
                isAccessibilityElement = false
                traits(UIAccessibilityTraitStaticText)
            }
        }
    }

    @Test
    fun testTextFieldLabelSemantics() = runUIKitInstrumentedTest {
        setContent {
            @Suppress("DEPRECATION")
            TextField(
                value = "",
                onValueChange = {},
                label = { Text("Label") },
                placeholder = { Text("Placeholder") }
            )
        }

        assertAccessibilityTree {
            label = "Label"
            isAccessibilityElement = true
            traits(CMPAccessibilityTraitTextView)
        }
    }

    @Test
    fun testTextPlaceholderSemantics() = runUIKitInstrumentedTest {
        setContent {
            @Suppress("DEPRECATION")
            TextField(
                value = "",
                onValueChange = {},
                placeholder = { Text("Placeholder") }
            )
        }

        assertAccessibilityTree {
            label = "Placeholder"
            isAccessibilityElement = true
            traits(CMPAccessibilityTraitTextView)
        }
    }

    @Test
    fun testTextFieldWithValueSemantics() = runUIKitInstrumentedTest {
        setContent {
            @Suppress("DEPRECATION")
            TextField(
                value = "Text",
                onValueChange = {},
                label = { Text("Label") },
                placeholder = { Text("Placeholder") }
            )
        }

        assertAccessibilityTree {
            value = "Text"
            isAccessibilityElement = true
            traits(CMPAccessibilityTraitTextView)
        }
    }

    @Test
    fun testTextFieldErrorSemantics() = runUIKitInstrumentedTest {
        setContent {
            Column {
                BasicTextField(
                    value = "test",
                    onValueChange = {},
                    modifier = Modifier.semantics {
                        testTag = "WithError"
                        contentDescription = "Email address"
                        error("Email address is required")
                    }
                )
                BasicTextField(
                    value = "test",
                    onValueChange = {},
                    modifier = Modifier.semantics {
                        testTag = "WithoutError"
                        contentDescription = "Name"
                    }
                )
                Box(
                    modifier = Modifier
                        .testTag("WithErrorAndOnClickLabel")
                        .size(40.dp)
                        .clickable(onClickLabel = "Open the details") { }
                        .semantics { error("Email address is required") }
                )
            }
        }

        // The error is exposed to VoiceOver on focus, keeping the label, the value and the role.
        val withError = findNodeWithTag("WithError")
        assertEquals("Email address", withError.label)
        assertEquals("test", withError.value)
        assertTrue(withError.traits.orEmpty().contains(CMPAccessibilityTraitTextView))
        assertEquals("Email address is required", withError.element?.accessibilityHint)

        val withoutError = findNodeWithTag("WithoutError")
        assertEquals("Name", withoutError.label)
        assertEquals("test", withoutError.value)
        assertNull(withoutError.element?.accessibilityHint)

        // When the element is also clickable, the OnClick label follows the error in the hint.
        val withErrorAndOnClickLabel = findNodeWithTag("WithErrorAndOnClickLabel")
        assertEquals(
            "Email address is required, Open the details",
            withErrorAndOnClickLabel.element?.accessibilityHint
        )
    }

    @Test
    fun testSecureTextFieldSemantics() = runUIKitInstrumentedTest {
        setContent {
            BasicSecureTextField(
                state = TextFieldState("Qwerty@1234"),
                textObfuscationMode = TextObfuscationMode.Hidden
            )
        }

        assertAccessibilityTree {
            value = "\u2022".repeat(11)
            isAccessibilityElement = true
            traits(CMPAccessibilityTraitTextView, CMPAccessibilityTraitSecureTextField)
        }

        // Native secure UITextField marks its value with this attribute, so VoiceOver announces
        // the number of characters instead of reading the obfuscation characters.
        val value = assertNotNull(
            firstNodeOrNull { it.isAccessibilityElement == true }?.accessibilityValue
        )
        assertEquals(
            true,
            (value.attributeForSubstring("UIAccessibilityTokenSecure", "\u2022") as? NSNumber)
                ?.boolValue
        )
    }

    @Test
    fun testSecureTextFieldVisibleSemantics() = runUIKitInstrumentedTest {
        setContent {
            BasicSecureTextField(
                state = TextFieldState("Qwerty@1234"),
                textObfuscationMode = TextObfuscationMode.Visible
            )
        }

        assertAccessibilityTree {
            value = "Qwerty@1234"
            isAccessibilityElement = true
            traits(CMPAccessibilityTraitTextView)
        }
    }

    @Test
    fun testTextFieldWithPasswordVisualTransformationSemantics() = runUIKitInstrumentedTest {
        setContent {
            @Suppress("DEPRECATION")
            TextField(
                value = "Qwerty@1234",
                onValueChange = {},
                visualTransformation = PasswordVisualTransformation()
            )
        }

        assertAccessibilityTree {
            value = "\u2022".repeat(11)
            isAccessibilityElement = true
            traits(CMPAccessibilityTraitTextView, CMPAccessibilityTraitSecureTextField)
        }
    }

    @Test
    fun testNodeHierarchyInsideAccessibilityElementShouldNotFlatten() = runUIKitInstrumentedTestInBothLayoutDirections { layoutDirection ->
        setContent(layoutDirection = layoutDirection) {
            Column(modifier = Modifier.clickable {}) {
                Text("Title 1")
                Row(modifier = Modifier.testTag("Tag 1")) {
                    Text("Description 1")
                    Text("Details 1")
                }
            }
        }

        assertAccessibilityTree {
            isAccessibilityElement = true
            label = "Title 1, Description 1, Details 1"
            node {
                label = "Title 1"
                isAccessibilityElement = false
            }
            node {
                identifier = "Tag 1"
                isAccessibilityElement = false
                node {
                    label = "Description 1"
                    isAccessibilityElement = false
                }
                node {
                    label = "Details 1"
                    isAccessibilityElement = false
                }
            }
        }
    }

    @Test
    fun testNodeHierarchyInsideTraversalGroupShouldFlatten() = runUIKitInstrumentedTestInBothLayoutDirections { layoutDirection ->
        setContent(layoutDirection = layoutDirection) {
            Column {
                Column(modifier = Modifier.semantics { isTraversalGroup = true }) {
                    Text("Title 1")
                    Row(modifier = Modifier.testTag("Tag 1")) {
                        Text("Description 1")
                        Text("Details 1")
                    }
                }
                Column(modifier = Modifier.semantics { isTraversalGroup = true }) {
                    Text("Title 2")
                }
            }
        }

        assertAccessibilityTree {
            node {
                node {
                    label = "Title 1"
                    isAccessibilityElement = true
                }
                node {
                    identifier = "Tag 1"
                    isAccessibilityElement = false
                }
                node {
                    label = "Description 1"
                    isAccessibilityElement = true
                }
                node {
                    label = "Details 1"
                    isAccessibilityElement = true
                }
            }
            node {
                label = "Title 2"
                isAccessibilityElement = true
            }
        }
    }

    @Test
    fun testReplacedTextContent() = runUIKitInstrumentedTest {
        setContent {
            Text("Text", modifier = Modifier.semantics {
                text = AnnotatedString("Replaced")
            })
        }

        assertAccessibilityTree {
            label = "Replaced"
        }
    }

    @Test
    fun testReplacedContentWithMergedSemantics() = runUIKitInstrumentedTest {
        setContent {
            Box(modifier = Modifier.size(50.dp).semantics(mergeDescendants = true) {
                text = AnnotatedString("Text")
                contentDescription = "Description"
            }) {
                Text("Text")
            }
        }

        assertAccessibilityTree {
            label = "Description, Text"
            isAccessibilityElement = true
            node {
                label = "Text"
                isAccessibilityElement = false
            }
        }
    }

    @Test
    fun testReplacedContentWithoutMergedSemantics() = runUIKitInstrumentedTest {
        setContent {
            Box(modifier = Modifier.size(50.dp).semantics {
                contentDescription = "Description"
            }) {
                Text("Text")
            }
        }

        assertAccessibilityTree {
            node {
                label = "Description"
                isAccessibilityElement = true
            }
            node {
                label = "Text"
                isAccessibilityElement = true
            }
        }
    }

    @Test
    fun testContentReplacedSemanticsWithChildElement() = runUIKitInstrumentedTest {
        setContent {
            Box(modifier = Modifier.semantics(mergeDescendants = true) {
                text = AnnotatedString("Text")
                contentDescription = "Description"
            }) {
                Box(modifier = Modifier.size(50.dp).testTag("Child"))
            }
        }

        assertAccessibilityTree {
            label = "Description"
            isAccessibilityElement = true
            node {
                identifier = "Child"
            }
        }
    }

    @Test
    fun testEnclosedSemanticsContainersOrder() = runUIKitInstrumentedTest {
        setContent {
            Box(modifier = Modifier.semantics { contentDescription = "Box 1" }) {
                Box(modifier = Modifier.semantics { contentDescription = "Box 2" }) {
                    Column(
                        modifier = Modifier.padding(1.dp)
                            .semantics { contentDescription = "Column 3" }) {
                        Text("Text 1")
                        Text("Text 2")
                    }
                }
            }
        }

        assertAccessibilityTree {
            node {
                label = "Box 1"
                isAccessibilityElement = true
            }
            node {
                label = "Box 2"
                isAccessibilityElement = false
            }
            node {
                label = "Column 3"
                isAccessibilityElement = false
            }
            node {
                label = "Text 1"
                isAccessibilityElement = true
            }
            node {
                label = "Text 2"
                isAccessibilityElement = true
            }
        }
    }

    @Test
    fun testMergedTextContentWithMergeDescendants() = runUIKitInstrumentedTest {
        setContent {
            Column(
                modifier = Modifier.semantics(mergeDescendants = true) {
                    contentDescription = "Content description"
                    stateDescription = "State description"
                }
            ) {
                Text("Text 1")
                Text("Text 2")
            }
        }

        assertAccessibilityTree {
            label = "Content description, Text 1, Text 2"
            value = "State description"
            isAccessibilityElement = true
            node {
                label = "Text 1"
                isAccessibilityElement = false
            }
            node {
                label = "Text 2"
                isAccessibilityElement = false
            }
        }
    }

    @Test
    fun testMergedTextContentWithoutMergeDescendants() = runUIKitInstrumentedTest {
        setContent {
            Column(
                modifier = Modifier.semantics(mergeDescendants = false) {
                    contentDescription = "Content description"
                    stateDescription = "State description"
                }
            ) {
                Text("Text 1")
                Text("Text 2")
            }
        }

        assertAccessibilityTree {
            node {
                label = "Content description"
                value = "State description"
                isAccessibilityElement = true
            }
            node {
                label = "Text 1"
                isAccessibilityElement = true
            }
            node {
                label = "Text 2"
                isAccessibilityElement = true
            }
        }
    }

    @Test
    fun testEnclosedComplexContentWithMergedSemantics() = runUIKitInstrumentedTest {
        setContent {
            Column(modifier = Modifier.semantics(mergeDescendants = true) {
                text = AnnotatedString("Text")
                contentDescription = "Description"
            }) {
                Box(modifier = Modifier.size(50.dp).semantics {
                    contentDescription = "Inner"
                }) {
                    @Suppress("DEPRECATION")
                    TextField(
                        value = "",
                        onValueChange = {},
                        label = { Text("Label") },
                        placeholder = { Text("Placeholder") }
                    )
                }
                Column(modifier = Modifier.semantics(mergeDescendants = true) {}) {
                    Text(text = "First Text")
                    Text(text = "Second Text")
                }
                Text(text = "Text")
            }
        }

        assertAccessibilityTree {
            node {
                label = "Description, Inner, Text"
                isAccessibilityElement = true
                node {
                    label = "Inner"
                    isAccessibilityElement = false
                }
                node {
                    label = "Text"
                    isAccessibilityElement = false
                }
            }
            node {
                isAccessibilityElement = true
                label = "Label"
                node {
                    label = "Label"
                    isAccessibilityElement = false
                }
            }
            node {
                label = "First Text, Second Text"
                isAccessibilityElement = true
                node {
                    label = "First Text"
                    isAccessibilityElement = false
                }
                node {
                    label = "Second Text"
                    isAccessibilityElement = false
                }
            }
        }
    }

    @Test
    fun testTestTagsHierarchy() = runUIKitInstrumentedTest {
        setContent {
            Column(
                modifier = Modifier.semantics {
                    testTag = "column"
                    isTraversalGroup = true // Should add a new tree level
                }
            ) {
                Button(
                    onClick = {},
                    modifier = Modifier.semantics {
                        testTag = "button"
                    }
                ) {
                    Text("Button text", modifier = Modifier.semantics { testTag = "button text" })
                }
            }
        }
        assertAccessibilityTree {
            identifier = "column"
            node {
                identifier = "button"
                node {
                    identifier = "button text"
                }
            }
        }
    }

    @Test
    fun testTraversalGroupWithSemantics() = runUIKitInstrumentedTest {
        setContent {
            Column(
                modifier = Modifier.semantics {
                    testTag = "group_column"
                    isTraversalGroup = true
                    // Should be added as a separate accessibility element
                    contentDescription = "Group Column"
                }
            ) {
                Button(
                    onClick = {},
                    modifier = Modifier.semantics {
                        testTag = "button"
                    }
                ) {
                    Text("Button text")
                }
            }
        }
        assertAccessibilityTree {
            isAccessibilityElement = false
            containerType = UIAccessibilityContainerTypeSemanticGroup
            node {
                identifier = "button"
                isAccessibilityElement = true
                containerType = UIAccessibilityContainerTypeNone
            }
            node {
                identifier = "group_column"
                label = "Group Column"
                isAccessibilityElement = true
                containerType = UIAccessibilityContainerTypeNone
            }
        }
    }

    @Test
    fun testMergeDescendantsWithButton() = runUIKitInstrumentedTest {
        setContent {
            Column(
                modifier = Modifier
                    .semantics(mergeDescendants = true) {},
            ) {
                Text(
                    text = "Hello",
                )
                Text(
                    text = "World",
                )

                Button(
                    onClick = {},
                    modifier = Modifier,
                ) {
                    Text("Button")
                }
            }
        }

        assertAccessibilityTree {
            node {
                isAccessibilityElement = true
                node {
                    label = "Hello"
                    isAccessibilityElement = false
                }
                node {
                    label = "World"
                    isAccessibilityElement = false
                }
            }
            node {
                label = "Button"
                isAccessibilityElement = true
                traits(UIAccessibilityTraitButton)
                node {
                    label = "Button"
                    isAccessibilityElement = false
                }
            }
        }
    }

    @Test
    fun testTextLinks() = runUIKitInstrumentedTestInBothLayoutDirections { layoutDirection ->
        setContent(layoutDirection = layoutDirection) {
            Text(text = buildAnnotatedString {
                append("Text ")
                withAnnotation(
                    tag = "annotation tag",
                    annotation = "annotation"
                ) {
                    append("annotation")
                }
                append(" ")
                withLink(
                    link = LinkAnnotation.Clickable(
                        tag = "clickable tag",
                        linkInteractionListener = LinkInteractionListener { }
                    )
                ) {
                    append("clickable")
                }
                append(" ")
                withLink(
                    link = LinkAnnotation.Url(
                        url = "https://example.com",
                        linkInteractionListener = LinkInteractionListener { }
                    )
                ) {
                    append("link")
                }
                append(".")
            })
        }

        assertAccessibilityTree {
            node {
                isAccessibilityElement = true
                label = "Text annotation clickable link."
                traits = listOf(UIAccessibilityTraitStaticText)
            }
            node(layoutDirection = layoutDirection) {
                node {
                    isAccessibilityElement = true
                    label = "clickable"
                    identifier = "clickable tag"
                    traits = listOf(UIAccessibilityTraitButton)
                }
                node {
                    isAccessibilityElement = true
                    label = "link"
                    traits = listOf(UIAccessibilityTraitButton)
                }
            }
        }
    }

    @Test
    fun testTextLinksAfterEmptyLink() = runUIKitInstrumentedTest {
        var clickedLink: String? = null
        val listener = LinkInteractionListener { link ->
            clickedLink = when (link) {
                is LinkAnnotation.Clickable -> link.tag
                is LinkAnnotation.Url -> link.url
                else -> null
            }
        }
        setContent {
            Text(text = buildAnnotatedString {
                append("Text ")
                // An empty link; no node is created for it
                withLink(
                    link = LinkAnnotation.Clickable(
                        tag = "empty tag",
                        linkInteractionListener = listener
                    )
                ) { }
                withLink(
                    link = LinkAnnotation.Clickable(
                        tag = "clickable tag",
                        linkInteractionListener = listener
                    )
                ) {
                    append("clickable")
                }
                append(" ")
                withLink(
                    link = LinkAnnotation.Url(
                        url = "https://example.com",
                        linkInteractionListener = listener
                    )
                ) {
                    append("link")
                }
                append(".")
            })
        }

        assertAccessibilityTree {
            node {
                isAccessibilityElement = true
                label = "Text clickable link."
                traits = listOf(UIAccessibilityTraitStaticText)
            }
            node {
                isAccessibilityElement = true
                label = "clickable"
                identifier = "clickable tag"
                traits = listOf(UIAccessibilityTraitButton)
            }
            node {
                isAccessibilityElement = true
                label = "link"
                traits = listOf(UIAccessibilityTraitButton)
            }
        }

        // Activating each link (found by its label) must click the corresponding link
        findNodeWithLabel("clickable").element?.accessibilityActivate()
        waitForIdle()
        assertEquals("clickable tag", clickedLink)

        findNodeWithLabel("link").element?.accessibilityActivate()
        waitForIdle()
        assertEquals("https://example.com", clickedLink)
    }

    @Test
    fun testSemanticsMergingWithFocusableNodes() = runUIKitInstrumentedTest {
        setContent {
            Column(modifier = Modifier.clickable {}) {
                Text("Line 1")
                Text("Line 2")
                Text("Line 3", modifier = Modifier.focusable())
            }
        }

        assertAccessibilityTree {
            node {
                isAccessibilityElement = true
                label = "Line 1, Line 2"
                traits(UIAccessibilityTraitButton)
                node {
                    isAccessibilityElement = false
                    label = "Line 1"
                    traits(UIAccessibilityTraitStaticText)
                }
                node {
                    isAccessibilityElement = false
                    label = "Line 2"
                    traits(UIAccessibilityTraitStaticText)
                }
            }
            node {
                isAccessibilityElement = true
                label = "Line 3"
                traits(UIAccessibilityTraitStaticText)
            }
        }
    }

    @Test
    fun testSemanticsMergingInsideFocusableNodes() = runUIKitInstrumentedTest {
        setContent {
            Column(modifier = Modifier.clickable {}) {
                Text("Line 1")
                Column(modifier = Modifier.focusable()) {
                    Text("Line 2")
                    Text("Line 3")
                }
            }
        }

        assertAccessibilityTree {
            node {
                isAccessibilityElement = true
                label = "Line 1"
                traits(UIAccessibilityTraitButton)
                node {
                    isAccessibilityElement = false
                    label = "Line 1"
                    traits(UIAccessibilityTraitStaticText)
                }
            }
            node {
                isAccessibilityElement = true
                label = "Line 2, Line 3"
                node {
                    isAccessibilityElement = false
                    label = "Line 2"
                    traits(UIAccessibilityTraitStaticText)
                }
                node {
                    isAccessibilityElement = false
                    label = "Line 3"
                    traits(UIAccessibilityTraitStaticText)
                }
            }
        }
    }

    @Test
    fun testSemanticsWithoutMergingInsideFocusableNodes() = runUIKitInstrumentedTest {
        setContent {
            Column(
                modifier = Modifier
                    .testTag("ContentBox")
                    .focusable()
            ) {
                Box {
                    Text("Text 1")
                }
                Text("Text 2")
            }
        }

        assertAccessibilityTree {
            node {
                isAccessibilityElement = false
                identifier = "ContentBox"
            }
            node {
                isAccessibilityElement = true
                label = "Text 1"
                traits(UIAccessibilityTraitStaticText)
            }
            node {
                isAccessibilityElement = true
                label = "Text 2"
                traits(UIAccessibilityTraitStaticText)
            }
        }
    }

    @Test
    fun testSemanticsMergingWithProgressIndicators() = runUIKitInstrumentedTestInBothLayoutDirections { layoutDirection ->
        setContent(layoutDirection = layoutDirection) {
            Column(modifier = Modifier.semantics(mergeDescendants = true) {}) {
                Row {
                    Text("Circular")
                    CircularProgressIndicator()
                }

                Row {
                    Text("Linear")
                    LinearProgressIndicator(modifier = Modifier.weight(1f))
                }
            }
        }

        assertAccessibilityTree {
            node {
                isAccessibilityElement = true
                label = "Circular, Linear"
                node {
                    isAccessibilityElement = false
                    label = "Circular"
                    traits(UIAccessibilityTraitStaticText)
                }
                node {
                    isAccessibilityElement = false
                    label = "Linear"
                    traits(UIAccessibilityTraitStaticText)
                }
            }
            node {
                isAccessibilityElement = true
            }
            node {
                isAccessibilityElement = true
            }
        }
    }

    @Test
    fun testSemanticsMergingWithComplexHierarchy() = runUIKitInstrumentedTest {
        setContent {
            Column(
                modifier = Modifier.clickable {}
            ) {
                Text("Line 1")
                Column(
                    modifier = Modifier.clickable {}
                ) {
                    Text("Line 3")
                    Button(onClick = {}) { Text("Button") }
                }
                Text("Line 2")
            }
        }

        assertAccessibilityTree {
            node {
                isAccessibilityElement = true
                label = "Line 1, Line 2"
                traits(UIAccessibilityTraitButton)
                node {
                    isAccessibilityElement = false
                    label = "Line 1"
                    traits(UIAccessibilityTraitStaticText)
                }
                node {
                    isAccessibilityElement = false
                    label = "Line 2"
                    traits(UIAccessibilityTraitStaticText)
                }
            }
            node {
                isAccessibilityElement = true
                label = "Line 3"
                traits(UIAccessibilityTraitButton)
                node {
                    isAccessibilityElement = false
                    label = "Line 3"
                    traits(UIAccessibilityTraitStaticText)
                }
            }
            node {
                isAccessibilityElement = true
                label = "Button"
                traits(UIAccessibilityTraitButton)
                node {
                    isAccessibilityElement = false
                    label = "Button"
                    traits(UIAccessibilityTraitStaticText)
                }
            }
        }
    }

    @Test
    fun testVerbatimTtsAnnotationInAttributedLabel() = runUIKitInstrumentedTest {
        setContent {
            Text(
                text = buildAnnotatedString {
                    append("Code ")
                    withAnnotation(VerbatimTtsAnnotation("ABC123")) {
                        append("ABC123")
                    }
                },
                modifier = Modifier.testTag("Verbatim")
            )
        }

        val label = assertNotNull(
            findNodeWithTag("Verbatim").accessibilityLabel,
            "Expected an attributed accessibility label"
        )
        // The verbatim part must be spelled out, the leading static text must not.
        label.assertSpelledOut("ABC123")
        assertEquals(
            null,
            label.attributeForSubstring(UIAccessibilitySpeechAttributeSpellOut!!, "Code"),
            "Plain text should not carry the spell-out attribute"
        )
    }

    @Test
    fun testLanguageSpanInAttributedLabel() = runUIKitInstrumentedTest {
        setContent {
            Text(
                text = buildAnnotatedString {
                    append("Hello ")
                    withStyle(SpanStyle(localeList = LocaleList("fr-FR"))) {
                        append("bonjour")
                    }
                },
                modifier = Modifier.testTag("Language")
            )
        }

        val label = assertNotNull(
            findNodeWithTag("Language").accessibilityLabel,
            "Expected an attributed accessibility label"
        )
        // The localized part must carry the language tag, the leading text must not.
        label.assertLanguage("bonjour", "fr-FR")
        assertEquals(
            null,
            label.attributeForSubstring(UIAccessibilitySpeechAttributeLanguage!!, "Hello"),
            "Plain text should not carry the language attribute"
        )
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun NSAttributedString.attributeForSubstring(name: String, substring: String): Any? {
    val location = string.indexOf(substring)
    assertTrue(location >= 0, "Substring \"$substring\" not found in \"$string\"")
    return attributesAtIndex(location.toULong(), null)[name]
}

private fun NSAttributedString.assertSpelledOut(substring: String) {
    val value = attributeForSubstring(UIAccessibilitySpeechAttributeSpellOut!!, substring)
    assertEquals(
        true,
        (value as? NSNumber)?.boolValue,
        "Expected spell-out speech attribute on \"$substring\" in \"$string\""
    )
}

private fun NSAttributedString.assertLanguage(substring: String, languageTag: String) {
    val value = attributeForSubstring(UIAccessibilitySpeechAttributeLanguage!!, substring)
    assertEquals(
        languageTag,
        value,
        "Expected language speech attribute on \"$substring\" in \"$string\""
    )
}
