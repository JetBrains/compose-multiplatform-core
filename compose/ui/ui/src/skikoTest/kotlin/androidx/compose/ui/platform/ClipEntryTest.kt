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

package androidx.compose.ui.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class ClipEntryTest {

    @Test
    fun plainTextDoesNotImplyUrlOrHtml() = runTest {
        val text = "https://example.com"
        val entry = ClipEntry.withText(text)

        assertTrue(entry.clipMetadata.hasText())
        assertTrue(entry.clipMetadata.hasPlainText())
        assertFalse(entry.clipMetadata.hasHtml())
        assertFalse(entry.clipMetadata.hasUrl())
        assertEquals(text, entry.readText())
        assertEquals(text, entry.readPlainText())
        assertNull(entry.readHtml())
        assertNull(entry.readUrl())
    }

    @Test
    fun emptyPlainTextTakesPrecedenceOverHtml() = runTest {
        val entry = ClipEntry.withText("", "<br>")

        assertTrue(entry.clipMetadata.hasPlainText())
        assertTrue(entry.clipMetadata.hasHtml())
        assertFalse(entry.clipMetadata.hasUrl())
        assertEquals("", entry.readText())
        assertEquals("<br>", entry.readHtml())
    }

    @Test
    fun urlDefaultsToItsOwnPlainText() = runTest {
        val url = "https://example.com"
        val entry = ClipEntry.withUrl(url)

        assertTrue(entry.clipMetadata.hasPlainText())
        assertTrue(entry.clipMetadata.hasUrl())
        assertFalse(entry.clipMetadata.hasHtml())
        assertEquals(url, entry.readText())
        assertEquals(url, entry.readPlainText())
        assertEquals(url, entry.readUrl())
        assertNull(entry.readHtml())
    }

    @Test
    fun urlKeepsAllRepresentationsDistinct() = runTest {
        val url = "https://example.com"
        val html = """<a href="$url">Café</a>"""
        val entry = ClipEntry.withUrl(url, "Café", html)

        assertTrue(entry.clipMetadata.hasText())
        assertTrue(entry.clipMetadata.hasPlainText())
        assertTrue(entry.clipMetadata.hasHtml())
        assertTrue(entry.clipMetadata.hasUrl())
        assertEquals("Café", entry.readText())
        assertEquals("Café", entry.readPlainText())
        assertEquals(html, entry.readHtml())
        assertEquals(url, entry.readUrl())
    }
}
