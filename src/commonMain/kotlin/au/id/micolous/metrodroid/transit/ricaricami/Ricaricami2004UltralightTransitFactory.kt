/*
 * Ricaricami2004UltralightTransitFactory.kt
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

import au.id.micolous.metrodroid.card.CardType
import au.id.micolous.metrodroid.card.UnauthorizedException
import au.id.micolous.metrodroid.card.ultralight.UltralightCard
import au.id.micolous.metrodroid.card.ultralight.UltralightCardTransitFactory
import au.id.micolous.metrodroid.multi.FormattedString
import au.id.micolous.metrodroid.multi.Parcelize
import au.id.micolous.metrodroid.multi.R
import au.id.micolous.metrodroid.transit.CardInfo
import au.id.micolous.metrodroid.transit.TransitIdentity
import au.id.micolous.metrodroid.transit.TransitRegion
import au.id.micolous.metrodroid.transit.serialonly.SerialOnlyTransitData
import au.id.micolous.metrodroid.ui.HeaderListItem
import au.id.micolous.metrodroid.ui.ListItem
import au.id.micolous.metrodroid.ui.ListItemInterface
import au.id.micolous.metrodroid.util.ImmutableByteArray
import au.id.micolous.metrodroid.util.NumberUtils

/**
 * "RicaricaMi" is the rechargeable transit ticket of ATM (Azienda Trasporti Milanesi),
 * Milan, Italy. The 2024 redesign is on a MIFARE Ultralight EV1 MF0UL21 (41 pages).
 *
 * There is no public documentation of the data format. Everything below is derived from
 * an event-by-event diff of the dumps collected in the user's spreadsheets (Ticket 1-10:
 * purchase, rides, recharges, February-May 2025) plus the dumps attached to
 * https://github.com/metrodroid/metrodroid/issues/875.
 *
 * Card layout:
 *
 * - 0-2:    ISO 14443 UID (7 bytes: 3 bytes of page 0, 4 bytes of page 1)
 * - 3:      OTP (empty in all observed dumps)
 * - 4:      [86080000] ATM operator marker (constant across observed cards)
 * - 5:      empty
 * - 6-7:    MAC of the two validation slots (rewritten at every validation)
 * - 8:      empty on single tickets, non-zero on the carnet
 * - 9:      per-card data (4 bytes), meaning unknown
 * - 10-14:  Contract (slot 2; populated on the carnet, i.e. the recharge slot)
 * - 15-16:  empty
 * - 17-21:  Contract (slot 1; used on freshly loaded cards)
 * - 22-23:  empty
 * - Validation log, two alternating slots:
 *   - Slot A: page 6 = MAC, pages 24-26 = event
 *   - Slot B: page 7 = MAC, pages 30-32 = event
 * - 29:     state byte: 0 after purchase/recharge, 1 after the next slot-A write
 *           (not a counter; correlates with the log/contract alternation below)
 * - 35:     state byte, not a ticket-type flag: flips on some recharges and on
 *           the first scan after a recharge (observed on Tickets 9 and 10)
 * - 36:     dynamic configuration, CHK byte = 0xBD (observed on every ATM card)
 * - 37:     configuration 000000FF: AUTH0 (first byte) is 0x00 here, so user memory is
 *           publicly readable. The 0xFF is the last byte of the page, not AUTH0.
 * - 38-40:  configuration / PWD / PACK (not read)
 *
 * Validation event (pages 24-26 / 30-32), observed on 50+ events:
 *
 * - Timestamp page (24 / 30):
 *   - bits 8..23: 16-bit word; the low 13 bits equal 4 x minutes-since-midnight.
 *     The upper 3 bits carry an unresolved per-validation code (it changes between
 *     events of the same day), so they are not a date and not a time offset.
 *     **The card does not store the validation date**: only the time of day.
 *   - byte 3: 0x04 = ATM reader (metro/Passante), 0x08 = Trenord reader (FS).
 *   - byte 0: status/MAC-related, varies (0xFB..0xFF).
 * - Event page (25 / 31): [kind][0x58][0x20][station]:
 *   - byte 0 event kind: 0x61 = tap-in (ATM), 0x62 = tap-out (ATM), 0x66 = tap-in
 *     again (after a previous exit), 0xA1/A2 = tap-in/out (Trenord), 0xA6 = extra
 *     scan at a Trenord train reader.
 *   - byte 3 station code (ATM in 0x3x, Trenord in 0x5x); see [STATIONS].
 * - Info page (26 / 32): byte 0 = (reader-bank code << 5) | 0x11, where the
 *   bank code plus the station code identifies the station (see [STATION_BANKS]);
 *   bytes 1-2 = journey-start minutes-of-day in 11 bits ((byte1 << 3) |
 *   (byte2 >> 5)), with byte 2 low bits fixed 0x1C; byte 3 = 0x40 | one
 *   unresolved flag bit.
 *
 * The two slots alternate: slot A holds the newest tap-in, slot B the newest tap-out,
 * but after an odd number of validations slot A is newer than slot B. The list is
 * therefore ordered by decoded time (see [orderTaps]) rather than by slot.
 *
 * Recharges alternate between two contract areas: one writes pages 8/10-14 and
 * clears or mirrors the last validation into slot A, the next writes page 9 and
 * pages 19-21 and rewrites or clears slot B (the carnet x10 recharge writes the
 * 17-21 area but clears slot A). At a recharge the last validation can be mirrored
 * into the other slot with an incremented state code, so both slots may then hold
 * the same event; [dedupTaps] collapses such duplicates. The third word of each
 * contract slot carries a sequence byte (first byte of pages 12/19): every
 * recharge write advances the global sequence by 0x10 (mod 256) and stores it in
 * the area it writes, so the area whose sequence is exactly 0x10 ahead (mod 256)
 * is the most recently written ("active") contract, see
 * [contractDescriptor]. The fourth word is not a static tariff id either: its
 * third byte steps EC02 -> FC02 -> 0C02 across successive recharges.
 *
 * The contract pages and the counter increments per tap are shown as raw values until
 * their exact semantics are pinned down.
 */
@Parcelize
data class Ricaricami2004UltralightTransitData(
        private val mSerial: String?,
        private val mRides: Int? = null,
        private val mBlock: Int? = null,
        private val mEventCounter: Int? = null,
        private val mCountersRaw: List<Int?> = emptyList(),
        private val mKeyData: ImmutableByteArray? = null,
        private val mContract1: ImmutableByteArray? = null,
        private val mContract2: ImmutableByteArray? = null,
        private val mContractDesc: Int? = null,
        private val mTariffName: String? = null,
        private val mTaps: List<Ricaricami2004Tap> = emptyList(),
        private val mLogA: ImmutableByteArray? = null,
        private val mLogB: ImmutableByteArray? = null,
        private val mHasUnknownStations: Boolean = false) : SerialOnlyTransitData() {

    override val hasUnknownStations get() = mHasUnknownStations

    override val serialNumber get() = mSerial

    override val cardName get() = Ricaricami2004UltralightTransitFactory.NAME

    /** Test/parser-friendly view of the remaining rides (null = unknown). */
    val rides: Int? get() = mRides

    /** Number of loaded ticket blocks (counter 0, high 16 bits); increases on recharge. */
    val block: Int? get() = mBlock

    /** Raw value of the third one-way counter (increments on every event). */
    val eventCounter: Int? get() = mEventCounter

    /**
     * Fourth word of the active contract slot, exposed as an undecoded descriptor:
     * 0xF923EC02 on every single ticket, 0xF9526C02 on the carnet recharge slot.
     */
    val contractDescriptor: Int? get() = mContractDesc

    /** Human-readable ticket name for [contractDescriptor], when the code is known. */
    val tariffName: String? get() = mTariffName

    /** Decoded validation slots, oldest first. */
    val taps: List<Ricaricami2004Tap> get() = mTaps

    /**
     * The card content is fully readable (AUTH0 = 0x00), but the contract data is MAC
     * protected and still undecoded, so it is presented as raw hex.
     */
    override val reason get() = Reason.MORE_RESEARCH_NEEDED

    override val extraInfo: List<ListItemInterface>
        get() {
            val ret = mutableListOf<ListItemInterface>()

            if (mRides != null) {
                ret += ListItem(R.string.ricaricami2004_rides_remaining,
                        FormattedString(mRides.toString()))
            }
            if (mBlock != null) {
                ret += ListItem(R.string.ricaricami2004_block,
                        FormattedString(mBlock.toString()))
            }
            if (mEventCounter != null) {
                ret += ListItem(R.string.ricaricami2004_counter_2,
                        FormattedString(mEventCounter.toString()))
            }
            if (mContractDesc != null) {
                val name = mTariffName
                ret += ListItem(R.string.ricaricami2004_ticket_type,
                        FormattedString(if (name != null) name
                        else NumberUtils.intToHex(mContractDesc)))
            }
            if (mTaps.isNotEmpty()) {
                ret += HeaderListItem(R.string.ricaricami2004_taps)
                mTaps.forEach { ret += it.toListItems() }
            }
            fun add(name: String, data: ImmutableByteArray?) {
                if (data != null)
                    ret.add(ListItem(FormattedString(name), data.toHexDump()))
            }
            add("Card data (page 9)", mKeyData)
            add("Contract 2 (pages 10-14)", mContract2)
            add("Contract 1 (pages 17-21)", mContract1)
            add("Validation slot A (pages 6, 24-26)", mLogA)
            add("Validation slot B (pages 7, 30-32)", mLogB)
            // Only show the raw counter list when at least one counter was unreadable,
            // which is when the diagnostic view is actually useful.
            if (mCountersRaw.any { it == null }) {
                ret += ListItem(R.string.ricaricami2004_counters_raw,
                        FormattedString(mCountersRaw.joinToString(" ") { it?.toString() ?: "-" }))
            }
            return ret
        }
}

object Ricaricami2004UltralightTransitFactory : UltralightCardTransitFactory {

    const val NAME = "RicaricaMi (2024)"

    /** ATM operator marker in page 4 (first two bytes, big-endian). */
    private const val ATM_MARKER = 0x8608

    /** Last byte of page 36 (dynamic configuration "CHK" byte) as observed on ATM cards. */
    private const val ATM_CHK_BYTE = 0xBD

    /** First word of every contract slot observed on the dataset. */
    private const val CONTRACT_HEADER = 0x38071203

    /**
     * Station codes from byte 3 of the event pages (raw observations mined from the
     * dataset extendable here). ATM gates use codes 0x30-0x3F, Trenord gates 0x50+.
     *
     * Three stations share these codes with a neighbour on the same line
     * (San Babila also 0x33, Garibaldi also 0x36, Loreto also 0x3A, each
     * observed once). The reader-bank code in the top 3 bits of info page
     * byte 0 separates them (see [STATION_BANKS]): the (code, bank) pair maps
     * to the spreadsheet station on all 75 scan events. The bank assignments
     * for the three single-observation stations are provisional until a
     * targeted dump at those gates confirms them.
     */
    private val STATIONS = mapOf(
            0x32 to "Rho Fiera (ATM)",
            0x33 to "Lima (M1)",
            0x34 to "Rondò (M1)",
            0x36 to "Piola (M2)",
            0x3A to "Lambrate (M2)",
            0x51 to "Porta Venezia (Trenord)",
            0x52 to "Rho Fiera (Trenord)")

    /**
     * (station code, reader-bank code) -> station, for the stations whose
     * event-page code collides with a neighbour. Bank = top 3 bits of info
     * page byte 0. Observed assignments on the full dataset, for reference:
     * Rho ATM (0x32,5), Lima (0x33,7), San Babila (0x33,6), Rondò (0x34,4),
     * Piola (0x36,1), Garibaldi (0x36,3), Lambrate (0x3A,2), Loreto (0x3A,0),
     * Porta Venezia Trenord (0x51,4), Rho Trenord (0x52,7). Only the
     * colliding entries need a map entry; the rest fall back to [STATIONS].
     * The three colliding entries rest on one observation each.
     */
    private val STATION_BANKS = mapOf(
            (0x33 to 6) to "San Babila",
            (0x36 to 3) to "Garibaldi",
            (0x3A to 0) to "Loreto")

    /**
     * Contract descriptor (fourth word of the active contract slot) to a human-readable
     * ticket name. Every observed value is listed; unknown codes are shown as raw hex
     * instead of being guessed.
     *
     * Observed on the 2025 dataset: 0xF923EC02 on every single ticket and 0xF9526C02 on
     * the carnet recharge slot.
     */
    private val TARIFFS = mapOf(
            0xF923EC02.toInt() to "Ordinario Mi1-Mi3 90 min",
            0xF9526C02.toInt() to "Carnet 10 corse (Mi1-Mi3)",
            // Same carnet product in the slot-1 area after the x10 recharge
            // (Ticket 10): the descriptor differs from slot 2 by one sequence
            // step (0x5C vs 0x6C in the third byte).
            0xF9525C02.toInt() to "Carnet 10 corse (Mi1-Mi3)")

    private val CARD_INFO = CardInfo(
            name = NAME,
            cardType = CardType.MifareUltralight,
            region = TransitRegion.ITALY,
            locationId = R.string.location_milan,
            imageId = R.drawable.ricaricami,
            imageAlphaId = R.drawable.iso7810_id1_alpha,
            preview = true)

    override val allCards: List<CardInfo>
        get() = listOf(CARD_INFO)

    override fun check(card: UltralightCard): Boolean =
            try {
                // Page 4: ATM operator marker (MF0UL21 has user memory here; smaller
                // cards would throw IndexOutOfBoundsException, caught below).
                card.getPage(4).data.byteArrayToInt(0, 2) == ATM_MARKER &&
                        // Page 36, last byte: dynamic configuration CHK byte observed on
                        // ATM cards.
                        (card.getPage(36).data[3].toInt() and 0xff) == ATM_CHK_BYTE
            } catch (e: IndexOutOfBoundsException) {
                false
            } catch (e: UnauthorizedException) {
                false
            }

    override fun parseTransitIdentity(card: UltralightCard) =
            TransitIdentity(NAME, getSerial(card))

    override fun parseTransitData(card: UltralightCard): Ricaricami2004UltralightTransitData {
        val counters = card.counters
        val counter0 = counters.getOrNull(0)
        val descriptor = contractDescriptor(card)
        val taps = orderTaps(dedupTaps(listOfNotNull(
                parseTap(card, 24),
                parseTap(card, 30))))
        return Ricaricami2004UltralightTransitData(
                mSerial = getSerial(card),
                mRides = ridesOf(counter0),
                mBlock = blockOf(counter0),
                mEventCounter = counters.getOrNull(2),
                mCountersRaw = counters,
                mKeyData = readIfPresent(card, 9, 1),
                mContract2 = readIfPresent(card, 10, 5),
                mContract1 = readIfPresent(card, 17, 5),
                mContractDesc = descriptor,
                mTariffName = descriptor?.let { TARIFFS[it] },
                mTaps = taps,
                mLogA = readValidationSlot(card, 6, 24),
                mLogB = readValidationSlot(card, 7, 30),
                mHasUnknownStations = taps.any { tap ->
                    val code = tap.stationCode
                    code != null && code !in STATIONS &&
                            (code to tap.stationBank) !in STATION_BANKS
                })
    }

    /**
     * Remaining rides, consistent across every event of the dataset: the low 16 bits
     * of counter 0 hold the inverted ride count of the current ticket block:
     * rides = 65535 - (counter0 & 0xFFFF).
     *
     * A missing counter (null) or an erased counter reading 0 gives an unknown value
     * instead of a nonsense 65535.
     */
    private fun ridesOf(counter0: Int?): Int? {
        val value = counter0 ?: return null
        val inverted = value and 0xFFFF
        if (inverted == 0) return null
        return 65535 - inverted
    }

    /** Loaded ticket blocks: the high 16 bits of counter 0 move on every recharge. */
    private fun blockOf(counter0: Int?): Int? = counter0?.shr(16)

    /**
     * Decodes one validation slot (the two alternate tap events).
     * @param tStart first event page (timestamp page); MAC page is tStart - 18
     */
    private fun parseTap(card: UltralightCard, tStart: Int): Ricaricami2004Tap? =
            try {
                val wTimestamp = card.getPage(tStart).data
                val wEvent = card.getPage(tStart + 1).data
                val wInfo = card.getPage(tStart + 2).data
                if (wTimestamp.isAllZero() || wEvent.isAllZero()) null
                else Ricaricami2004Tap.parse(if (tStart == 24) "A" else "B",
                        wTimestamp, wEvent, wInfo, STATIONS, STATION_BANKS)
            } catch (e: IndexOutOfBoundsException) {
                null
            } catch (e: UnauthorizedException) {
                null
            }

    private fun readValidationSlot(card: UltralightCard, macPage: Int,
                                   timeStampPage: Int): ImmutableByteArray? =
            try {
                val data = card.readPages(macPage, 1) +
                        card.readPages(timeStampPage, 3)
                data.takeUnless { it.isAllZero() }
            } catch (e: IndexOutOfBoundsException) {
                null
            } catch (e: UnauthorizedException) {
                null
            }

    /**
     * Fourth word of the active contract slot, exposed as an undecoded descriptor.
     * The contract header is validated first so a blank or unrelated slot is not
     * reported.
     *
     * Recharges alternate between the two areas, so "active" cannot mean "slot 2
     * if present": after a recharge into slot 1 that would report the stale slot-2
     * descriptor. The third word of each slot (first byte at offset 8: pages 19
     * and 12) carries a sequence byte that advances by exactly 0x10 (mod 256) at
     * every recharge write, globally across both areas. The area whose sequence
     * is 0x10 ahead of the other's is therefore the most recently written one.
     * This reproduces the last-written area on every recharge of the 92-snapshot
     * corpus except the carnet x10 recharge (Ticket 10), where the sequence jump
     * is not a single step; there we fall back to slot 2, whose descriptor at
     * least names the same carnet product.
     */
    private fun contractDescriptor(card: UltralightCard): Int? {
        val slot1 = contractAt(card, 17)
        val slot2 = contractAt(card, 10)
        fun descriptorOf(slot: ImmutableByteArray) = slot.byteArrayToInt(12, 4)
        return when {
            slot1 != null && slot2 != null -> {
                val seq1 = slot1[8].toInt() and 0xFF
                val seq2 = slot2[8].toInt() and 0xFF
                when {
                    (seq1 - seq2) and 0xFF == 0x10 -> descriptorOf(slot1)
                    (seq2 - seq1) and 0xFF == 0x10 -> descriptorOf(slot2)
                    else -> descriptorOf(slot2)
                }
            }
            slot2 != null -> descriptorOf(slot2)
            slot1 != null -> descriptorOf(slot1)
            else -> null
        }
    }

    /** Returns the 20 bytes of a contract slot when its header matches, else null. */
    private fun contractAt(card: UltralightCard, startPage: Int): ImmutableByteArray? =
            try {
                val pages = card.readPages(startPage, 5)
                if (pages.isAllZero() || pages.byteArrayToInt(0, 4) != CONTRACT_HEADER) null
                else pages
            } catch (e: IndexOutOfBoundsException) {
                null
            } catch (e: UnauthorizedException) {
                null
            }

    /**
     * The ticket serial number is the ISO 14443 UID: 3 bytes of page 0 followed by the
     * first 4 bytes of page 1.
     */
    private fun getSerial(card: UltralightCard): String? = try {
        (card.getPage(0).data.sliceOffLen(0, 3) + card.getPage(1).data).toHexString()
    } catch (e: UnauthorizedException) {
        null
    }

    private fun readIfPresent(card: UltralightCard, startPage: Int, pageCount: Int):
            ImmutableByteArray? = try {
        card.readPages(startPage, pageCount).takeUnless { it.isAllZero() }
    } catch (e: IndexOutOfBoundsException) {
        null
    } catch (e: UnauthorizedException) {
        null
    }

    /**
     * A recharge can mirror the last validation into the other slot (with the
     * state code incremented), leaving both slots holding the same event: e.g.
     * Ticket 2 after its first recharge and Ticket 9 after the x2 recharge.
     * Collapse taps that agree on decoded time, kind, station and reader into
     * one, keeping the copy with the lower state code (the original write).
     * Taps whose time could not be decoded are never collapsed: they cannot be
     * shown to be the same event. A genuine double-tap at the same gate within
     * the same minute would also collapse; that is preferable to showing the
     * mirrored recharge copy twice.
     */
    internal fun dedupTaps(taps: List<Ricaricami2004Tap>): List<Ricaricami2004Tap> {
        val out = mutableListOf<Ricaricami2004Tap>()
        for (tap in taps) {
            val existingIdx = out.indexOfFirst { existing ->
                tap.timeMinutes != null &&
                        existing.timeMinutes == tap.timeMinutes &&
                        existing.kindCode == tap.kindCode &&
                        existing.stationCode == tap.stationCode &&
                        existing.reader == tap.reader
            }
            if (existingIdx < 0) {
                out += tap
            } else if ((tap.stateCode ?: Int.MAX_VALUE) <
                    (out[existingIdx].stateCode ?: Int.MAX_VALUE)) {
                out[existingIdx] = tap
            }
        }
        return out
    }

    /**
     * Slot A and slot B alternate, so the slot order is not the chronological order:
     * after the third validation slot A is newer than slot B. Sort by the time of day
     * and use the 12-hour rule to handle a pair that straddles midnight. When a time is
     * unknown the original slot order is kept.
     */
    internal fun orderTaps(taps: List<Ricaricami2004Tap>): List<Ricaricami2004Tap> {
        if (taps.size != 2) return taps
        val a = taps[0].timeMinutes ?: return taps
        val b = taps[1].timeMinutes ?: return taps
        return when {
            a == b -> taps
            // b looks like it belongs to the next day: a is the older validation.
            a - b > 12 * 60 -> taps
            // a looks like it belongs to the next day: b is the older validation.
            b - a > 12 * 60 -> listOf(taps[1], taps[0])
            a < b -> taps
            else -> listOf(taps[1], taps[0])
        }
    }
}
