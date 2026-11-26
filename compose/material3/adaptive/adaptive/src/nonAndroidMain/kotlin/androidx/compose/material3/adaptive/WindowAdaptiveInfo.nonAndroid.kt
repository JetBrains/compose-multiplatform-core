/*
 * Copyright 2024 The Android Open Source Project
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

@file:JvmName("WindowAdaptiveInfo_skikoKt")
@file:OptIn(InternalComposeUiApi::class)

package androidx.compose.material3.adaptive

import androidx.compose.runtime.Composable
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.PlatformWindowPosture
import androidx.compose.ui.platform.calculatePlatformPosture
import kotlin.jvm.JvmName

@Deprecated(
    level = DeprecationLevel.HIDDEN,
    message = "Moved to common source set, maintained for binary compatibility.",
)
@Composable
fun currentWindowAdaptiveInfo(): WindowAdaptiveInfo = currentWindowAdaptiveInfo(false)

@Composable
internal actual fun calculatePosture(): Posture =
    calculatePlatformPosture().toAdaptivePosture()

private fun PlatformWindowPosture.toAdaptivePosture(): Posture =
    Posture(
        isTabletop = isTabletop,
        hingeList = hingeList.map { hinge ->
            HingeInfo(
                bounds = hinge.bounds,
                isFlat = hinge.isFlat,
                isVertical = hinge.isVertical,
                isSeparating = hinge.isSeparating,
                isOccluding = hinge.isOccluding,
            )
        },
    )
