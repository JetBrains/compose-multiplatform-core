/*
 * Copyright 2020 The Android Open Source Project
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

actual class ClipMetadata internal constructor(
    private val hasPlainText: Boolean,
    private val hasHtml: Boolean,
    private val hasUrl: Boolean
) {
    actual fun hasText(): Boolean = hasPlainText || hasHtml || hasUrl

    actual fun hasPlainText(): Boolean = hasPlainText

    actual fun hasHtml(): Boolean = hasHtml

    actual fun hasUrl(): Boolean = hasUrl
}

// A text/uri-list can contain comments and multiple URLs.
internal fun String.firstUri(): String? =
    lineSequence().firstOrNull { it.isNotBlank() && !it.startsWith('#') }

@Suppress("DEPRECATION")
internal expect fun createPlatformClipboardManager(): ClipboardManager

internal expect fun createPlatformClipboard(): Clipboard
