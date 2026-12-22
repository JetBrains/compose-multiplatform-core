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

<<<<<<<< HEAD:compose/ui/ui-graphics/src/commonStubsMain/kotlin/androidx/compose/ui/graphics/TextureAtlas.commonStubs.kt
package androidx.compose.ui.graphics

internal actual fun ImageBitmap.useAsSoftwareImageBitmap(block: (ImageBitmap) -> Unit): Unit =
    implementedInJetBrainsFork()
========
package androidx.compose.ui.test.snapshots

internal actual class StateChangeTracer {
    actual fun recordWrite(state: Any) {}

    actual fun retainWrites(states: Set<Any>) {}

    actual fun forgetWrites(states: Set<Any>) {}

    actual fun explain(failure: Throwable, changed: Map<Any, String>, registeredAt: Throwable) {}
}
>>>>>>>> jb-main:compose/ui/ui-test/src/skikoMain/kotlin/androidx/compose/ui/test/snapshots/StateChangeTracer.skiko.kt
