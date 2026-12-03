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

package androidx.compose.material3

import androidx.compose.material3.internal.calendarLocale
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalMaterial3Api::class)
internal class DatePickerFormatterTest {

    @Test
    fun utcMonthStartKeepsItsMonthAndDayWestOfUtc() {
        val formatter = DatePickerDefaults.dateFormatter()
        val locale = calendarLocale("en", "US")
        val aprilFirstUtc = 1_775_001_600_000L // 2026-04-01T00:00:00Z

        withDefaultDateFormattingTimeZone("America/Denver") {
            assertEquals("April 2026", formatter.formatMonthYear(aprilFirstUtc, locale))
            assertEquals("Apr 1, 2026", formatter.formatDate(aprilFirstUtc, locale))
            assertEquals(
                "Wednesday, April 1, 2026",
                formatter.formatDate(aprilFirstUtc, locale, forContentDescription = true),
            )
        }
    }
}

// Supply a browser default for this test while honoring an explicit formatter time zone.
@OptIn(ExperimentalWasmJsInterop::class)
private fun withDefaultDateFormattingTimeZone(timeZone: String, block: () -> Unit): Unit =
    js(
        """{
            const original = Date.prototype.toLocaleDateString;
            Date.prototype.toLocaleDateString = function(locales, options) {
                return original.call(this, locales, Object.assign({ timeZone: timeZone }, options));
            };
            try {
                block();
            } finally {
                Date.prototype.toLocaleDateString = original;
            }
        }"""
    )
