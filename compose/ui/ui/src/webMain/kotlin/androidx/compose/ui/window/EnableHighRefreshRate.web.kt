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

package androidx.compose.ui.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.ExperimentalComposeUiApi

/**
 * Requests experimental high-refresh-rate rendering (up to 120 Hz) for the current [ComposeViewport].
 *
 * When [enabled] is false, rendering uses the browser's normal requestAnimationFrame scheduling.
 * The actual presentation rate depends on the browser, display, and power-saving settings.
 * This affects the entire viewport, not just this composable's children. Use a single call per viewport.
 *
 * Changes take effect without recreating the canvas. When this call leaves the composition, the
 * previous rendering mode is restored. Does nothing when not hosted by a [ComposeViewport].
 */
@ExperimentalComposeUiApi
@Composable
fun EnableHighRefreshRate(enabled: Boolean) {
    val window = LocalComposeWindow.current
    SideEffect {
        window?.highRefreshRateEnabled = enabled
    }
}

@Composable
fun isHighRefreshRateEnabled(): Boolean {
    return LocalComposeWindow.current?.highRefreshRateEnabled ?: false
}
