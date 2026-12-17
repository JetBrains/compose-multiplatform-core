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

package androidx.compose.foundation.internal

import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.text.AnnotatedString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class ClipEntryConversionTest {

    @Test
    fun plainTextRoundTrip() = runTest {
        val text = AnnotatedString("Café")
        val entry = assertNotNull(text.toClipEntry())

        assertTrue(entry.hasText())
        assertEquals(text, entry.readAnnotatedString())
    }

    @Test
    fun emptyPlainTextIsNotReplacedByHtmlOrUrl() = runTest {
        val entry = ClipEntry.withUrl("https://example.com", "", "<br>")

        assertTrue(entry.hasText())
        assertEquals(AnnotatedString(""), entry.readAnnotatedString())
    }

    @Test
    fun nullTextClearsTheEntry() {
        val text: AnnotatedString? = null
        val entry = text.toClipEntry()

        assertNull(entry)
        assertFalse(entry.hasText())
    }
}
