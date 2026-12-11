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

package androidx.compose.ui.accessibility

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.UIKitInstrumentedTest
import androidx.compose.ui.test.firstNodeOrNull
import androidx.compose.ui.test.getAccessibilityTree
import androidx.compose.ui.test.findNodeWithLabelOrNull
import androidx.compose.ui.test.runUIKitInstrumentedTest
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotEquals

class TextLinksAccessibilityTest {
    @Test
    fun testLinkCoveredBySiblingIsNotAccessibilityElement() = runUIKitInstrumentedTest {
        setContent {
            Box(Modifier.fillMaxWidth()) {
                Text(
                    text = buildAnnotatedString {
                        append("Visible line\nPlain\nPlain ")
                        withLink(
                            LinkAnnotation.Clickable(
                                tag = "link tag",
                                linkInteractionListener = LinkInteractionListener { }
                            )
                        ) {
                            append("link")
                        }
                    },
                    textAlign = TextAlign.End,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.matchParentSize()) {
                    Spacer(Modifier.weight(0.7f).fillMaxHeight())
                    Column(Modifier.weight(0.3f).fillMaxHeight()) {
                        Spacer(Modifier.weight(1f).fillMaxWidth())
                        Box(
                            Modifier
                                .weight(2f)
                                .fillMaxWidth()
                                .background(Color.White)
                                .semantics { contentDescription = "Overlay" }
                        )
                    }
                }
            }
        }

        // Sanity checks: the text is still partially visible, and the overlay is exposed.
        assertNotNull(firstNodeOrNull { it.label?.startsWith("Visible line") == true }, dumpTree())
        assertNotNull(findNodeWithLabelOrNull("Overlay"), dumpTree())

        // A covered node may stay in the tree (for scrolling to it), but VoiceOver must not be
        // able to focus it.
        assertNotEquals(
            true,
            findNodeWithLabelOrNull("link")?.isAccessibilityElement,
            "The link covered by the overlay must not be an accessibility element.\n${dumpTree()}"
        )
    }

    @Test
    fun testLinkNextToCoveringSiblingIsAccessibilityElement() = runUIKitInstrumentedTest {
        setContent {
            Box(Modifier.fillMaxWidth()) {
                Text(
                    text = buildAnnotatedString {
                        append("Visible line\nPlain\nPlain ")
                        withLink(
                            LinkAnnotation.Clickable(
                                tag = "link tag",
                                linkInteractionListener = LinkInteractionListener { }
                            )
                        ) {
                            append("link")
                        }
                    },
                    textAlign = TextAlign.End,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.matchParentSize()) {
                    Column(Modifier.weight(0.7f).fillMaxHeight()) {
                        Spacer(Modifier.weight(1f).fillMaxWidth())
                        Box(
                            Modifier
                                .weight(2f)
                                .fillMaxWidth()
                                .background(Color.White)
                                .semantics { contentDescription = "Overlay" }
                        )
                    }
                    Spacer(Modifier.weight(0.3f).fillMaxHeight())
                }
            }
        }

        assertNotNull(findNodeWithLabelOrNull("Overlay"), dumpTree())
        assertEquals(
            true,
            findNodeWithLabelOrNull("link")?.isAccessibilityElement,
            "The link next to the overlay must be an accessibility element.\n${dumpTree()}"
        )
    }

    private fun UIKitInstrumentedTest.dumpTree(): String = getAccessibilityTree().printTree()
}
