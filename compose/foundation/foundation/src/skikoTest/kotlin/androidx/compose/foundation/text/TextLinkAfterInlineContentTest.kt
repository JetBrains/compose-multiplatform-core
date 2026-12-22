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

package androidx.compose.foundation.text

import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Tests links placed after inline content (CMP-11200).
 */
class TextLinkAfterInlineContentTest {

    @Test
    fun linkAfterInlineContentIsPlacedOverItsText() =
        testLinkAfterInlineContent(linkPerformanceOptimizationEnabled = false)

    @Test
    fun linkAfterInlineContentIsPlacedOverItsTextWithLinkPerformanceOptimization() =
        testLinkAfterInlineContent(linkPerformanceOptimizationEnabled = true)

    private fun testLinkAfterInlineContent(linkPerformanceOptimizationEnabled: Boolean) {
        val originalFlagValue = ComposeFoundationFlags.isLinkPerformanceOptimizationEnabled
        ComposeFoundationFlags.isLinkPerformanceOptimizationEnabled =
            linkPerformanceOptimizationEnabled
        try {
            runComposeUiTest {
                var clickedLink: String? = null
                val text = buildAnnotatedString {
                    append("Icon ")
                    // The alternate text is longer than the single character Skia replaces it with
                    appendInlineContent("icon", "[icon]")
                    append(" followed by a ")
                    withLink(
                        LinkAnnotation.Clickable(
                            tag = "link",
                            linkInteractionListener = LinkInteractionListener {
                                clickedLink = (it as LinkAnnotation.Clickable).tag
                            }
                        )
                    ) {
                        append("link")
                    }
                    append(".")
                }
                val linkStart = text.text.indexOf("link")
                val linkEnd = linkStart + "link".length
                setContent {
                    BasicText(
                        text = text,
                        modifier = Modifier.testTag("text"),
                        inlineContent = mapOf(
                            "icon" to InlineTextContent(
                                Placeholder(24.sp, 24.sp, PlaceholderVerticalAlign.Center)
                            ) {
                                Spacer(Modifier.size(24.dp))
                            }
                        )
                    )
                }

                val textNode = onNodeWithTag("text").fetchSemanticsNode()
                val layoutResults = mutableListOf<TextLayoutResult>()
<<<<<<< HEAD
                textNode.config[SemanticsActions.GetTextLayoutResult].action!!(layoutResults)
=======
                val _ =
                    textNode.config[SemanticsActions.GetTextLayoutResult].action!!(layoutResults)
>>>>>>> jb-main
                val expectedLinkBounds = layoutResults.single()
                    .getPathForRange(linkStart, linkEnd)
                    .getBounds()
                    .translate(textNode.boundsInRoot.topLeft)
                assertTrue(expectedLinkBounds.width > 0f, "Expected link bounds are empty")

                val linkNode = onNode(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.LinkTestMarker),
                    useUnmergedTree = true
                ).fetchSemanticsNode()
                assertRectsAlmostEqual(expectedLinkBounds, linkNode.boundsInRoot)

                // Clicking the link's text clicks the link
                onNodeWithTag("text").performTouchInput {
                    click(expectedLinkBounds.center - textNode.boundsInRoot.topLeft)
                }
                waitForIdle()
                assertEquals("link", clickedLink)
            }
        } finally {
            ComposeFoundationFlags.isLinkPerformanceOptimizationEnabled = originalFlagValue
        }
    }

    private fun assertRectsAlmostEqual(expected: Rect, actual: Rect) {
        // The link's bounds are rounded to pixels
        val tolerance = 1f
        assertTrue(
            abs(expected.left - actual.left) <= tolerance &&
                abs(expected.top - actual.top) <= tolerance &&
                abs(expected.right - actual.right) <= tolerance &&
                abs(expected.bottom - actual.bottom) <= tolerance,
            "Expected link bounds $expected, but was $actual"
        )
    }
}
