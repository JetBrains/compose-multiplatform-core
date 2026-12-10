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

<<<<<<<< HEAD:compose/material3/material3-ripple/src/commonMain/kotlin/androidx/compose/material3/ripple/ExperimentalMaterial3RippleApi.kt
package androidx.compose.material3.ripple

/**
 * Marks Material 3 ripple APIs that are experimental and may change or be removed in the future.
 */
@RequiresOptIn(
    "This material3-ripple API is experimental and is likely to change or to be removed in the" +
        " future."
)
@Retention(AnnotationRetention.BINARY)
public annotation class ExperimentalMaterial3RippleApi
========
package androidx.compose.ui

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers

// Dispatchers.Main on web dispatches to Dispatchers.Default, but unlike it doesn't implement Delay,
// which postDelayed needs to avoid its slower fallback.
internal actual val PostDelayedDispatcher: CoroutineContext
    get() = Dispatchers.Default
>>>>>>>> jb-main:compose/ui/ui/src/webMain/kotlin/androidx/compose/ui/Actuals.web.kt
