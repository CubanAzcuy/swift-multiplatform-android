/*
 * Copyright 2023 The Android Open Source Project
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
// Modified for SwiftMultiplatform: only what depends on the device's language and settings; the calendar's maths are in Swift.
package dev.swiftmultiplatform.material3.internal

import android.content.Context
import android.icu.text.DateFormat
import android.icu.text.DisplayContext
import android.icu.util.TimeZone
import java.time.DayOfWeek
import java.time.chrono.Chronology
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.text.DecimalFormatSymbols
import java.util.Locale

internal object CalendarModelImpl {
    private val formatterCache = HashMap<String, DateFormat>()

    /** "24", "locale|<tag>" or "date|<tag>|<skeleton>|<milliseconds>"; an empty tag is the device's language. */
    fun answer(context: Context, question: String): String {
        val q = question.split('|')
        if (q[0] == "24") return if (android.text.format.DateFormat.is24HourFormat(context)) "1" else ""
        val locale = if (q[1].isEmpty()) context.resources.configuration.locales[0] else Locale.forLanguageTag(q[1])
        if (q[0] == "date") return formatWithSkeleton(q[3].toLong(), q[2], locale)
        return listOf(
            locale.toLanguageTag(),
            WeekFields.of(locale).firstDayOfWeek.value.toString(),
            DateTimeFormatterBuilder.getLocalizedDateTimePattern(FormatStyle.SHORT, null, Chronology.ofLocale(locale), locale),
            DecimalFormatSymbols.getInstance(locale).zeroDigit.toString(),
            DayOfWeek.entries.joinToString("|") { it.getDisplayName(TextStyle.FULL_STANDALONE, locale) },
            DayOfWeek.entries.joinToString("|") { it.getDisplayName(TextStyle.NARROW_STANDALONE, locale) },
            DecimalFormatSymbols.getInstance(locale).groupingSeparator.toString(),
        ).joinToString("\n")
    }

    private fun formatWithSkeleton(utcTimeMillis: Long, skeleton: String, locale: Locale): String =
        formatterCache.getOrPut("S:$skeleton${locale.toLanguageTag()}") {
            DateFormat.getInstanceForSkeleton(skeleton, locale).apply {
                setContext(DisplayContext.CAPITALIZATION_FOR_STANDALONE)
                timeZone = TimeZone.GMT_ZONE
            }
        }.format(java.util.Date(utcTimeMillis))
}
