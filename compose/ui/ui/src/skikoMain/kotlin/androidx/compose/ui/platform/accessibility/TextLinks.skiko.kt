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

package androidx.compose.ui.platform.accessibility

import androidx.compose.ui.internal.fastIndexOfFirst
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.util.fastFilter
import androidx.compose.ui.util.fastForEach

/**
 * Whether this node represents a [LinkAnnotation] inside a text.
 *
 * Every link in a text gets its own child node of the text node, marked with
 * [SemanticsProperties.LinkTestMarker] (see `TextLinkScope` in foundation).
 */
internal fun SemanticsNode.isTextLink(): Boolean =
    unmergedConfig.contains(SemanticsProperties.LinkTestMarker)

/**
 * Returns the link annotations of this text that get their own link node.
 *
 * `TextLinkScope` doesn't create nodes for links with empty text, so these are skipped.
 */
internal fun AnnotatedString.linkAnnotationsWithNodes(): List<AnnotatedString.Range<LinkAnnotation>> =
    getLinkAnnotations(0, length).fastFilter { it.start != it.end }

/**
 * Returns the text and the [LinkAnnotation] range in it that this link node corresponds to, or
 * `null` if this is not a link node, or the corresponding annotation can't be found.
 */
internal fun SemanticsNode.findTextLinkAnnotation():
    Pair<AnnotatedString, AnnotatedString.Range<LinkAnnotation>>? {
    if (!isTextLink()) return null
    val parentNode = parent ?: return null

    // The n-th link child corresponds to the n-th link annotation in the parent's text (see
    // `SemanticsNodeInteraction.performFirstLinkClick`), skipping the links without nodes.
    var linkIndex = parentNode.children
        .fastFilter { it.isTextLink() }
        .fastIndexOfFirst { it.id == id }
        .takeIf { it >= 0 } ?: return null
    val texts = parentNode.config.getOrNull(SemanticsProperties.Text) ?: return null
    texts.fastForEach { text ->
        val annotations = text.linkAnnotationsWithNodes()
        if (linkIndex < annotations.size) {
            return text to annotations[linkIndex]
        }
        linkIndex -= annotations.size
    }
    return null
}

/**
 * Returns the text of the [LinkAnnotation] this link node corresponds to, or `null` if this is not
 * a link node, or the corresponding annotation can't be found.
 */
internal fun SemanticsNode.textLinkText(): String? {
    val (text, annotation) = findTextLinkAnnotation() ?: return null
    return text.text.substring(annotation.start, annotation.end)
}
