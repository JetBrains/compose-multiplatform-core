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

@file:OptIn(ExperimentalWasmJsInterop::class)

package androidx.compose.ui.platform

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsArray
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class WebClipEntryTest {

    @Test
    fun unavailablePlainTextFallsBackToHtml() = runTest {
        val entry = ClipEntry(itemsWithUnavailableText())
        assertTrue(entry.clipMetadata.hasPlainText())
        assertTrue(entry.clipMetadata.hasHtml())
        assertFalse(entry.clipMetadata.hasUrl())
        assertNull(entry.readPlainText())
        assertEquals("<br>", entry.readText())
    }

    @Test
    fun ignoresLaterItemsWhenFirstUriListHasNoUrl() = runTest {
        val entry = ClipEntry(itemsWithEmptyFirstUriList())
        assertTrue(entry.clipMetadata.hasUrl())
        assertFalse(entry.clipMetadata.hasPlainText())
        assertFalse(entry.clipMetadata.hasHtml())
        assertNull(entry.readPlainText())
        assertNull(entry.readHtml())
        assertNull(entry.readUrl())
        assertNull(entry.readText())
    }

    @Test
    fun readsFirstUrlWithinOneItem() = runTest {
        val entry = ClipEntry(itemWithMultipleUrls())
        assertTrue(entry.clipMetadata.hasText())
        assertTrue(entry.clipMetadata.hasUrl())
        assertFalse(entry.clipMetadata.hasPlainText())
        assertNull(entry.readPlainText())
        assertNull(entry.readHtml())
        assertEquals("https://example.com", entry.readText())
    }
}

private fun itemsWithUnavailableText(): JsArray<ClipboardItem> = js("""
    [{
        types: ['text/plain', 'text/html'],
        getType: type => type === 'text/plain'
            ? Promise.reject(new Error('Unavailable'))
            : Promise.resolve(new Blob(['<br>']))
    }]
""")

private fun itemsWithEmptyFirstUriList(): JsArray<ClipboardItem> = js("""
    [{
        types: ['text/uri-list'],
        getType: () => Promise.resolve(new Blob(['# no URLs']))
    }, {
        types: ['text/plain', 'text/html', 'text/uri-list'],
        getType: () => Promise.resolve(new Blob(['https://example.com']))
    }]
""")

private fun itemWithMultipleUrls(): JsArray<ClipboardItem> = js("""
    [{
        types: ['text/uri-list'],
        getType: () => Promise.resolve(new Blob(['# comment\r\nhttps://example.com\r\nhttps://example.org']))
    }]
""")
