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

package androidx.compose.ui.text.platform

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder

/**
 * Maps text offsets between the Compose text of a paragraph and the text of the Skia paragraph
 * built from it.
 *
 * [ParagraphBuilder] replaces the range of every placeholder (its alternate text) with a single
 * placeholder character (U+FFFC) in the Skia paragraph, so the offsets after a placeholder differ
 * between the two texts.
 *
 * A placeholder is atomic: a Compose offset strictly inside its range has no exact Skia offset, and
 * no Skia offset maps to a Compose offset strictly inside it.
 *
 * @param placeholders The placeholders of the paragraph; they must not overlap.
 */
internal class PlaceholderOffsetMapping(placeholders: List<AnnotatedString.Range<Placeholder>>) {

    /** The starts of the placeholders in the Compose text, sorted. */
    private val starts: IntArray

    /** The ends of the placeholders in the Compose text, in the order of [starts]. */
    private val ends: IntArray

    init {
        val sorted = placeholders.sortedBy { it.start }
        starts = IntArray(sorted.size) { sorted[it].start }
        ends = IntArray(sorted.size) { sorted[it].end }
    }

    /** Whether the offsets are the same in both texts, i.e. there are no placeholders. */
    val isIdentity: Boolean
        get() = starts.isEmpty()

    /**
     * Returns the offset in the Skia text corresponding to the given offset in the Compose text.
     *
     * An offset strictly inside a placeholder is mapped to the offset before the placeholder
     * character if [roundUp] is `false`, and to the offset after it if [roundUp] is `true`.
     */
    fun toSkia(offset: Int, roundUp: Boolean = false): Int {
        var shift = 0
        for (i in starts.indices) {
            val start = starts[i]
            val end = ends[i]
            if (offset <= start) break
            if (offset < end) {
                // Strictly inside the placeholder
                val skiaStart = start - shift
                return if (roundUp) skiaStart + 1 else skiaStart
            }
            shift += (end - start) - 1
        }
        return offset - shift
    }

    /**
     * Returns the offset in the Compose text corresponding to the given offset in the Skia text.
     *
     * The offset before a placeholder character is mapped to the start of the placeholder, and the
     * offset after it is mapped to its end.
     */
    fun toCompose(skiaOffset: Int): Int {
        var shift = 0
        for (i in starts.indices) {
            val start = starts[i]
            val skiaStart = start - shift
            if (skiaOffset <= skiaStart) break
            shift += (ends[i] - start) - 1
        }
        return skiaOffset + shift
    }
}
