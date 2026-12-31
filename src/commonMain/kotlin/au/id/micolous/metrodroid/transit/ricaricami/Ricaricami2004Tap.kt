/*
 * Ricaricami2004Tap.kt
 *
 * Copyright 2026 M35mar
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package au.id.micolous.metrodroid.transit.ricaricami

import au.id.micolous.metrodroid.multi.FormattedString
import au.id.micolous.metrodroid.multi.Localizer
import au.id.micolous.metrodroid.multi.Parcelize
import au.id.micolous.metrodroid.multi.Parcelable
import au.id.micolous.metrodroid.multi.R
import au.id.micolous.metrodroid.ui.ListItem
import au.id.micolous.metrodroid.ui.ListItemInterface
import au.id.micolous.metrodroid.util.ImmutableByteArray
import au.id.micolous.metrodroid.util.NumberUtils

/**
 * One event of the alternating two-slot validation log (pages 6/24-26 and 7/30-32).
 *
 * Layout derived from diffs of the collected dataset (see the documentation in
 * [Ricaricami2004UltralightTransitData]):
 *
 * - timestamp page: bits 8..23 = 3-bit state code + 4 x minutes-of-day,
 *   byte 3 = reader family (0x04 ATM, 0x08 Trenord);
 *   byte 0 = 0xF8 | a 3-bit code that is constant per day in the dataset
 *   (semantics unresolved, see AGENTS.md appendix)
 * - event page: byte 0 = event kind, byte 3 = station code
 * - info page: byte 0 = (reader-bank code << 5) | 0x11, bytes 1-2 top bits =
 *   journey-start minutes-of-day ([journeyStartMinutes]), byte 2 low bits
 *   0x1C and byte 3 = 0x40 | one unresolved flag bit
 *
 * The slot letter is shown next to the event kind so that a pair of taps can always be
 * traced back to pages 24-26 (A) or 30-32 (B).
 */
@Parcelize
data class Ricaricami2004Tap(
        val slot: String,
        val timeMinutes: Int?,
        /**
         * Unresolved 3-bit code carried in bits 13..15 of the timestamp word.
         *
         * It is **not** a date: the same card on the same day can carry different values,
         * and two tickets issued on consecutive days share the same value. It is exposed
         * for diagnostics only and never used to derive a day.
         */
        val stateCode: Int?,
        val stationCode: Int?,
        val reader: Int?,
        val kindCode: Int?,
        val timestampWord: ImmutableByteArray,
        val eventWord: ImmutableByteArray,
        val infoWord: ImmutableByteArray,
        private val stationNames: Map<Int, String>,
        private val stationBankNames: Map<Pair<Int, Int>, String> = emptyMap()) : Parcelable {

    /**
     * Reader-bank code: top 3 bits of info page byte 0. Together with
     * [stationCode] it identifies the station where event-page codes collide
     * (e.g. Lima 0x33/bank 7 vs San Babila 0x33/bank 6).
     */
    val stationBank: Int?
        get() = if (infoWord.size == 4) (infoWord[0].toInt() and 0xFF) ushr 5 else null

    /**
     * Minutes-of-day at which this journey started, encoded in info page
     * bytes 1-2: eleven bits, (byte1 << 3) | (byte2 >> 5). For a tap-in this
     * equals [timeMinutes]; tap-out/tap-in-again/Trenord-scan taps carry the
     * minutes of the tap-in that opened the journey. Verified on all 75 scan
     * events of the corpus. Null when the info page shape is unexpected.
     */
    val journeyStartMinutes: Int?
        get() {
            if (infoWord.size != 4) return null
            if ((infoWord[2].toInt() and 0x1F) != 0x1C) return null
            if ((infoWord[3].toInt() and 0xFE) != 0x40) return null
            val mins = ((infoWord[1].toInt() and 0xFF) shl 3) or
                    ((infoWord[2].toInt() and 0xFF) ushr 5)
            return mins.takeIf { it < 1440 }
        }

    private val kindString: String
        get() = when (kindCode) {
            0x61 -> R.string.ricaricami2004_tap_in
            0x62 -> R.string.ricaricami2004_tap_out
            0x66 -> R.string.ricaricami2004_tap_reentry
            0xA1 -> R.string.ricaricami2004_tap_in_train
            0xA2 -> R.string.ricaricami2004_tap_out_train
            0xA6 -> R.string.ricaricami2004_tap_scan_train
            else -> R.string.ricaricami2004_tap_unknown
        }.let { Localizer.localizeString(it) }

    /** "08:10", or the raw state when the day code makes the parse unsafe. */
    private val timeString: String
        get() = timeMinutes?.let { "${NumberUtils.zeroPad(it / 60, 2)}:${NumberUtils.zeroPad(it % 60, 2)}" }
                ?: NumberUtils.intToHex(timestampWord.byteArrayToInt(1, 2))

    private val stationString: String
        get() {
            val code = stationCode ?: return "-"
            val bank = stationBank
            val byBank = if (bank != null) stationBankNames[code to bank] else null
            return byBank ?: stationNames[code] ?: NumberUtils.byteToHex(code.toByte())
        }

    val displayText: String
        get() = listOf(timeString, stationString).joinToString(" — ")

    fun toListItems(): ListItemInterface = ListItem(
            FormattedString("$kindString ($slot)"),
            FormattedString(displayText))

    companion object {
        /**
         * Bits 8..23 of the timestamp page hold an unresolved day code plus
         * 4 x minutes-of-day; the minutes always fit in 13 bits (23:59 = 5756).
         */
        fun unwrapTime(t16: Int): Int? {
            val raw = t16 and 0x1FFF
            return if (raw % 4 == 0 && raw / 4 < 1440) raw / 4 else null
        }

        /** Bits 13..15 of the timestamp word: unknown per-validation state code. */
        fun unwrapStateCode(t16: Int): Int = (t16 ushr 13) and 0x7

        fun parse(slot: String, timestamp: ImmutableByteArray, event: ImmutableByteArray,
                  info: ImmutableByteArray, stationNames: Map<Int, String>,
                  stationBankNames: Map<Pair<Int, Int>, String> = emptyMap()):
                Ricaricami2004Tap {
            val t16 = timestamp.byteArrayToInt(1, 2)
            return Ricaricami2004Tap(
                slot = slot,
                timeMinutes = unwrapTime(t16),
                stateCode = unwrapStateCode(t16),
                stationCode = event[3].toInt() and 0xFF,
                reader = timestamp[3].toInt() and 0xFF,
                kindCode = event[0].toInt() and 0xFF,
                timestampWord = timestamp,
                eventWord = event,
                infoWord = info,
                stationNames = stationNames,
                stationBankNames = stationBankNames)
        }
    }
}
