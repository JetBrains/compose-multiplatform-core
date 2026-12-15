/*
 * Copyright 2025 The Android Open Source Project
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

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.text.AnnotatedString
import platform.AppKit.NSPasteboard
import platform.AppKit.NSPasteboardTypeString

actual typealias NativeClipboard = NSPasteboard

@Suppress("DEPRECATION")
private class NSPasteboardPlatformClipboardManager : ClipboardManager {
    override fun getText(): AnnotatedString? =
        getClipboardText()?.let { AnnotatedString(it) }

    override fun setText(annotatedString: AnnotatedString) {
        setClipboardText(annotatedString.text)
    }

    override fun hasText(): Boolean = !getClipboardText().isNullOrEmpty()

    override fun getClip(): ClipEntry? = null

    @Suppress("GetterSetterNames")
    override fun setClip(clipEntry: ClipEntry?) = Unit

    private fun setClipboardText(text: String) {
        NSPasteboard.generalPasteboard.clearContents()
        NSPasteboard.generalPasteboard.setString(string = text, forType = NSPasteboardTypeString)
    }

    private fun getClipboardText(): String? {
        return NSPasteboard.generalPasteboard.stringForType(dataType = NSPasteboardTypeString)
    }
}

internal class NSPasteboardPlatformClipboard : Clipboard {
    override suspend fun getClipEntry(): ClipEntry? {
        if (nativeClipboard.pasteboardItems == null) return null
        if (nativeClipboard.pasteboardItems!!.isEmpty()) return null

        val str = nativeClipboard.stringForType(NSPasteboardTypeString)
        if (str.isNullOrEmpty()) return null

        return ClipEntry.withPlainText(str)
    }

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        nativeClipboard.clearContents()
        val plainText = clipEntry?.plainText ?: return
        nativeClipboard.setString(plainText, NSPasteboardTypeString)
    }

    override val nativeClipboard: NativeClipboard
        get() = NSPasteboard.generalPasteboard
}

@Suppress("DEPRECATION")
internal actual fun createPlatformClipboardManager(): ClipboardManager = NSPasteboardPlatformClipboardManager()

internal actual fun createPlatformClipboard(): Clipboard = NSPasteboardPlatformClipboard()

// The native macOS pasteboard currently only transfers the plain-text representation.
actual class ClipEntry internal constructor(
    internal val plainText: String?,
    private val html: String?,
    private val url: String?
) {
    actual val clipMetadata: ClipMetadata = ClipMetadata(plainText != null, html != null, url != null)

    actual suspend fun readText(): String? = plainText ?: html ?: url

    actual suspend fun readPlainText(): String? = plainText

    actual suspend fun readHtml(): String? = html

    actual suspend fun readUrl(): String? = url

    @ExperimentalComposeUiApi
    fun getPlainText(): String? = plainText

    actual companion object {
        actual fun withText(plainText: String, html: String?): ClipEntry =
            ClipEntry(plainText, html, null)

        actual fun withUrl(url: String, plainText: String, html: String?): ClipEntry =
            ClipEntry(plainText, html, url)

        @ExperimentalComposeUiApi
        fun withPlainText(text: String): ClipEntry = withText(text)
    }
}
