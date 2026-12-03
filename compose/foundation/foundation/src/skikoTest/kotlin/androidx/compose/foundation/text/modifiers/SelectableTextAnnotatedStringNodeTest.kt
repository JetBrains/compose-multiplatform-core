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

@file:OptIn(ExperimentalFoundationStyleApi::class)

package androidx.compose.foundation.text.modifiers

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.style.ExperimentalFoundationStyleApi
import androidx.compose.foundation.text.selection.SelectionRegistrarImpl
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.intl.LocaleList
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class SelectableTextAnnotatedStringNodeTest {

    // LayoutNode.attach() applies a pending modifier before its nodes are attached, so updating a
    // detached node must not read composition locals (CMP-10722).
    @Test
    fun updateOnDetachedNodeDoesNotThrow() =
        assertUpdateOnDetachedNodeDoesNotThrow { text, selectionController ->
            SelectableTextAnnotatedStringElement(
                text = AnnotatedString(text),
                style = TextStyle.Default,
                fontFamilyResolver = createFontFamilyResolver(),
                defaultLocaleList = LocaleList.current,
                selectionController = selectionController,
            )
        }

    @Suppress("DEPRECATION")
    @Test
    fun updateWithStyleProviderOnDetachedNodeDoesNotThrow() =
        assertUpdateOnDetachedNodeDoesNotThrow { text, selectionController ->
            SelectableTextAnnotatedStringElement(
                text = AnnotatedString(text),
                styleProvider = {},
                fontFamilyResolver = createFontFamilyResolver(),
                defaultLocaleList = LocaleList.current,
                selectionController = selectionController,
            )
        }

    private fun assertUpdateOnDetachedNodeDoesNotThrow(
        element: (String, SelectionController) -> SelectableTextAnnotatedStringElement
    ) = runComposeUiTest {
        val selectionController =
            SelectionController(
                selectableId = 1L,
                selectionRegistrar = SelectionRegistrarImpl(),
                backgroundSelectionColor = Color.Blue,
            )
        val textNode = element("initial", selectionController).create()
        val host = HostNode(textNode)
        setContent { Box(Modifier.then(HostElement(host))) }

        runOnIdle {
            assertTrue(textNode.isAttached)
            host.release()
            assertFalse(textNode.isAttached)

            element("updated", selectionController).update(textNode)
        }
    }

    private class HostNode(private val child: SelectableTextAnnotatedStringNode) :
        DelegatingNode() {
        override fun onAttach() {
            delegate(child)
        }

        fun release() {
            undelegate(child)
        }
    }

    private class HostElement(private val node: HostNode) : ModifierNodeElement<HostNode>() {
        override fun create() = node

        override fun update(node: HostNode) {}

        override fun equals(other: Any?) = other is HostElement && other.node === node

        override fun hashCode() = node.hashCode()
    }
}
