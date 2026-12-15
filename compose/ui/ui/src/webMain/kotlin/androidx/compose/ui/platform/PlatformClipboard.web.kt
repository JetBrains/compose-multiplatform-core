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

@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package androidx.compose.ui.platform

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import kotlin.coroutines.cancellation.CancellationException
import kotlin.js.JsAny
import kotlin.js.JsArray
import kotlin.js.JsName
import kotlin.js.JsString
import kotlin.js.Promise
import kotlin.js.js
import kotlin.js.toJsString
import kotlin.js.toList
import org.w3c.files.Blob

actual typealias NativeClipboard = W3CTemporaryClipboard

internal val isSecureContext: Boolean by lazy {
    isSecureContext()
}

// We don't expect the availability of browser APIs to change at runtime, so detect it and save
// It's necessary for https://youtrack.jetbrains.com/issue/CMP-8631
internal val isFullClipboardApiSupported: Boolean by lazy {
    isSecureContext && isFullClipboardApiSupported()
}

internal val isFallbackWriteTextApiAvailable: Boolean by lazy {
    isSecureContext && isFallbackWriteTextApiAvailable()
}

// clipboard.read(), clipboard.write(), ClipboardItem are not available in FF < 127 versions
// https://developer.mozilla.org/en-US/docs/Web/API/Clipboard/read#browser_compatibility
// https://developer.mozilla.org/en-US/docs/Web/API/Clipboard/write#browser_compatibility
// It's possible to fall back to clipboard.writeText() if the content type is a text.
internal fun isFullClipboardApiSupported(): Boolean =
    js(
        """Boolean(
        window.navigator.clipboard && 
        window.navigator.clipboard.write && 
        window.navigator.clipboard.read && 
        typeof(ClipboardItem) !== 'undefined'
        )
    """
    )

internal fun isSecureContext(): Boolean = js("window.isSecureContext === true")

internal fun isFallbackWriteTextApiAvailable(): Boolean =
    js("Boolean(window.navigator.clipboard && window.navigator.clipboard.writeText)")

internal fun getW3CClipboard(): NativeClipboard = js("window.navigator.clipboard")

/**
 * https://developer.mozilla.org/en-US/docs/Web/API/Clipboard_API
 *
 * We declare this external interface temporary because
 * the IDL in kotlinx-browser is incorrect:
 * https://github.com/Kotlin/kotlinx-browser/issues/14
 */
@ExperimentalComposeUiApi
@JsName("Clipboard")
external class W3CTemporaryClipboard {
    fun read(): Promise<JsArray<ClipboardItem>>
    fun write(data: JsArray<ClipboardItem>): Promise<Nothing>
    fun writeText(text: String): Promise<Nothing>
}

/**
 * https://developer.mozilla.org/en-US/docs/Web/API/Clipboard_API
 *
 * We declare this external interface temporary because
 * the IDL in kotlinx-browser is incorrect:
 * https://github.com/Kotlin/kotlinx-browser/issues/14
 */
@ExperimentalComposeUiApi
@JsName("ClipboardItem")
external interface ClipboardItem : JsAny {
    val types: JsArray<JsString>
    fun getType(type: JsString): Promise<Blob>
}

private const val PlainText = "text/plain"
private const val Html = "text/html"
private const val UriList = "text/uri-list"
private const val WebUriList = "web text/uri-list"

actual class ClipEntry
@ExperimentalComposeUiApi
constructor(
    @property:ExperimentalComposeUiApi
    val clipboardItems: JsArray<ClipboardItem>
) {
    private val items = clipboardItems.toList()

    @InternalComposeUiApi
    var fallbackPlainText: String? = null
    private var fallbackHtml: String? = null
    private var fallbackUrl: String? = null

    actual val clipMetadata: ClipMetadata
        get() = ClipMetadata(
            hasPlainText = fallbackPlainText != null || hasType(PlainText),
            hasHtml = fallbackHtml != null || hasType(Html),
            hasUrl = fallbackUrl != null || hasType(UriList) || hasType(WebUriList)
        )

    actual suspend fun readText(): String? = readPlainText() ?: readHtml() ?: readUrl()

    actual suspend fun readPlainText(): String? = fallbackPlainText ?: readType(PlainText)

    actual suspend fun readHtml(): String? = fallbackHtml ?: readType(Html)

    actual suspend fun readUrl(): String? =
        fallbackUrl ?: readType(UriList) ?: readType(WebUriList)

    private fun hasType(type: String): Boolean =
        items.any { it.hasType(type) }

    private suspend fun readType(type: String): String? {
        for (item in items) {
            if (!item.hasType(type)) continue
            try {
                val text = readBlobText(item.getType(type.toJsString())).awaitText()
                if (type != UriList && type != WebUriList) return text
                text.firstUri()?.let { return it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // A representation may have become unavailable. Try the next item.
            }
        }
        return null
    }

    actual companion object {
        actual fun withText(plainText: String, html: String?): ClipEntry =
            create(plainText, html, null)

        actual fun withUrl(url: String, plainText: String, html: String?): ClipEntry =
            create(plainText, html, url)

        fun withPlainText(text: String): ClipEntry = withText(text)

        private fun create(plainText: String, html: String?, url: String?): ClipEntry {
            if (!isFullClipboardApiSupported) {
                // ClipboardItem may be undefined. writeText can still use the plain text.
                return ClipEntry(emptyClipboardItems()).apply {
                    fallbackPlainText = plainText
                    fallbackHtml = html
                    fallbackUrl = url
                }
            }

            val items = createClipboardItems(plainText, html, url)
            return ClipEntry(items).apply {
                if (url != null && !hasType(UriList) && !hasType(WebUriList)) fallbackUrl = url
            }
        }
    }
}

private fun ClipboardItem.hasType(type: String): Boolean = includes(types, type)

private fun includes(types: JsArray<JsString>, type: String): Boolean = js("types.includes(type)")

private fun emptyClipboardItems(): JsArray<ClipboardItem> = js("[]")

private fun readBlobText(blob: Promise<Blob>): Promise<JsString> = js("blob.then(it => it.text())")

internal expect suspend fun Promise<JsString>.awaitText(): String

// URL support is optional. Including an unsupported type rejects the entire write.
internal fun createClipboardItems(
    plainText: String,
    html: String?,
    url: String?
): JsArray<ClipboardItem> = js("""
    (() => {
        const data = { 'text/plain': new Blob([plainText], { type: 'text/plain' }) };
        if (html != null) data['text/html'] = new Blob([html], { type: 'text/html' });
        if (url != null && ClipboardItem.supports) {
            const type = ['text/uri-list', 'web text/uri-list'].find(t => ClipboardItem.supports(t));
            if (type) data[type] = new Blob([url], { type: 'text/uri-list' });
        }
        return [new ClipboardItem(data)];
    })()
""")
