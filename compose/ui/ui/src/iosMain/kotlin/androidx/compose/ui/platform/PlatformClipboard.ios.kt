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
import kotlinx.cinterop.BetaInteropApi
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.UIKit.UIPasteboard
import platform.UIKit.UIPasteboardTypeListString
import platform.UIKit.UIPasteboardTypeListURL

actual typealias NativeClipboard = UIPasteboard

private const val PlainTextType = "public.utf8-plain-text"
private const val HtmlType = "public.html"
private const val UrlType = "public.url"

internal class IosClipboard(
    override val nativeClipboard: UIPasteboard = UIPasteboard.generalPasteboard
) : Clipboard {
    override suspend fun getClipEntry(): ClipEntry? {
        if (nativeClipboard.numberOfItems() == 0L) return null
        return ClipEntry(nativeClipboard)
    }

    @Suppress("CAST_NEVER_SUCCEEDS") // Kotlin/Native bridges String to NSString.
    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        if (clipEntry == null) {
            nativeClipboard.items = emptyList<Map<String, Any>>()
            return
        }

        val item = buildMap<String, Any> {
            clipEntry.readPlainText()?.let { put(PlainTextType, it) }
            clipEntry.readHtml()?.let { html ->
                (html as NSString).dataUsingEncoding(NSUTF8StringEncoding)?.let { put(HtmlType, it) }
            }
            clipEntry.readUrl()?.let { url ->
                NSURL.URLWithString(url)?.let { put(UrlType, it) }
            }
        }
        if (item.isNotEmpty()) nativeClipboard.items = listOf(item)
    }
}

@Suppress("DEPRECATION")
private class IosClipboardManager : ClipboardManager {
    override fun getText(): AnnotatedString? =
        UIPasteboard.generalPasteboard.string?.let { AnnotatedString(it) }

    override fun setText(annotatedString: AnnotatedString) {
        UIPasteboard.generalPasteboard.string = annotatedString.text
    }

    override fun hasText(): Boolean = !UIPasteboard.generalPasteboard.string.isNullOrEmpty()

    override fun getClip(): ClipEntry? = null

    @Suppress("GetterSetterNames")
    override fun setClip(clipEntry: ClipEntry?) = Unit
}

@Suppress("DEPRECATION")
internal actual fun createPlatformClipboardManager(): ClipboardManager = IosClipboardManager()

internal actual fun createPlatformClipboard(): Clipboard = IosClipboard()

/** Reads pasteboard content lazily so inspecting metadata doesn't request paste permission. */
actual class ClipEntry private constructor(
    actual val clipMetadata: ClipMetadata,
    private val plainText: () -> String?,
    private val html: () -> String?,
    private val url: () -> String?
) {
    internal constructor(pasteboard: UIPasteboard, changeCount: Long = pasteboard.changeCount) : this(
        clipMetadata = ClipMetadata(
            hasPlainText = pasteboard.containsPasteboardTypes(UIPasteboardTypeListString),
            hasHtml = pasteboard.containsPasteboardTypes(listOf(HtmlType)),
            hasUrl = pasteboard.containsPasteboardTypes(UIPasteboardTypeListURL)
        ),
        plainText = { if (pasteboard.changeCount == changeCount) pasteboard.string else null },
        html = { if (pasteboard.changeCount == changeCount) pasteboard.readHtml() else null },
        url = { if (pasteboard.changeCount == changeCount) pasteboard.URL?.absoluteString else null }
    )

    actual suspend fun readText(): String? = readPlainText() ?: readHtml() ?: readUrl()

    actual suspend fun readPlainText(): String? = getPlainText()

    actual suspend fun readHtml(): String? = if (clipMetadata.hasHtml()) html() else null

    actual suspend fun readUrl(): String? = if (clipMetadata.hasUrl()) url() else null

    @ExperimentalComposeUiApi
    fun getPlainText(): String? = if (clipMetadata.hasPlainText()) plainText() else null

    @ExperimentalComposeUiApi
    fun hasPlainText(): Boolean = clipMetadata.hasPlainText()

    actual companion object {
        actual fun withText(plainText: String, html: String?): ClipEntry =
            create(plainText, html, null)

        actual fun withUrl(url: String, plainText: String, html: String?): ClipEntry =
            create(plainText, html, url)

        private fun create(plainText: String, html: String?, url: String?): ClipEntry =
            ClipEntry(ClipMetadata(true, html != null, url != null), { plainText }, { html }, { url })

        @ExperimentalComposeUiApi
        fun withPlainText(text: String): ClipEntry = withText(text)
    }
}

@OptIn(BetaInteropApi::class)
private fun UIPasteboard.readHtml(): String? =
    when (val value = valueForPasteboardType(HtmlType)) {
        is String -> value
        is NSData -> NSString.create(data = value, encoding = NSUTF8StringEncoding)?.toString()
        else -> null
    }
