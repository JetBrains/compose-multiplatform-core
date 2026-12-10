/*
 * Copyright 2021 The Android Open Source Project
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
// VERSION: 41.1.19
// GENERATED CODE - DO NOT MODIFY BY HAND

<<<<<<<< HEAD:compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/tokens/StateLayerTokens.kt
package androidx.compose.material3.tokens

internal object StateLayerTokens {
    const val DisabledOpacity = 0.38f
    const val DraggedOpacity = 0.16f
    const val FocusOpacity = 0.1f
    const val HoverOpacity = 0.08f
    const val PressedOpacity = 0.1f
}
========
package androidx.compose.material3.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf

// TODO https://youtrack.jetbrains.com/issue/COMPOSE-1394/Implement-rememberAccessibilityServiceState
private val AccessibilityServiceEnabled = mutableStateOf(false)

@Composable
internal actual fun rememberAccessibilityServiceState(
    listenToTouchExplorationState: Boolean,
    listenToSwitchAccessState: Boolean,
    listenToVoiceAccessState: Boolean,
): State<Boolean> = AccessibilityServiceEnabled
>>>>>>>> jb-main:compose/material3/material3/src/wasmJsMain/kotlin/androidx/compose/material3/internal/AccessibilityServiceStateProvider.wasm.kt
