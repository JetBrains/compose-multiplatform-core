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

package androidx.compose.ui.graphics

internal actual fun ImageBitmap.useAsSoftwareImageBitmap(block: (ImageBitmap) -> Unit) {
    // TODO(Merge) Major, Implement after merging 6ea544f889fb8dbf4459c3ce35bbf7e5998a79e5.
    // Copy GPU-backed images before drawing; their atlas sprites are blank until then.
    if (config != ImageBitmapConfig.Gpu) {
        block(this)
    }
}
