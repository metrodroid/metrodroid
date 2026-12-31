/*
 * Ricaricami2004Test.kt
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

import au.id.micolous.metrodroid.card.ultralight.UltralightCard
import au.id.micolous.metrodroid.card.ultralight.UltralightPage
import au.id.micolous.metrodroid.ui.ListItem
import au.id.micolous.metrodroid.util.ImmutableByteArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Dumps captured while travelling with real tickets (2025-03/04):
 *
 * - [DUMP_SINGLE_USED]: single-ride ticket, tap-in 08:10 at Rondò, tap-out 08:59 at
 *   Rho Fiera (pages 24-26 and 30-32); one-way counter 0 reports no rides left.
 *
 * - [DUMP_SINGLE_THIRD_VALIDATION]: the same ticket after the second tap-in (09:01).
 *   Slot A now holds a *newer* event than slot B, which exercises the chronological
 *   ordering of the two slots.
 *
 * - [DUMP_CARNET_RECHARGED]: 10-ride carnet recharged at 10 rides. A recharge clears
 *   validation slot A; slot B still holds the last validation before the recharge
 *   (tap-out 00:48 at Rondò). Note the timestamp word 0x00C0 without the 0x4000 day
 *   marker. Counter 0 = rides 10.
 *
 * - [DUMP_TRENORD_SCAN]: the same class of card used at a Trenord reader (reader byte
 *   0x08, event kind 0xA6, station 0x52).
 */
private const val DUMP_SINGLE_USED = """
04FD87F6 32881D95 32480000 00000000
86080000 00000000 84BEB8B7 DB167269
00000000 CEEDBD7F 00000000 00000000
00000000 00000000 00000000 00000000
00000000 38071203 E5D7E13A FD6103D3
F923EC02 36D22000 00000000 00000000
FE47A804 61582034 813D5C40 00000000
00000000 00000001 FE486C04 62582032
B13D5C40 00000000 00000000 00000001
000000BD 000000FF 00050000 00000000
00000000
"""

private const val DUMP_SINGLE_THIRD_VALIDATION = """
04FD87F6 32881D95 32480000 00000000
86080000 00000000 0D154B9A DB167269
00000000 CEEDBD7F 00000000 00000000
00000000 00000000 00000000 00000000
00000000 38071203 E5D7E13A FD6103D3
F923EC02 36D22000 00000000 00000000
FE487404 66582032 B13D5C40 00000000
00000000 00000001 FE486C04 62582032
B13D5C40 00000000 00000000 00000001
000000BD 000000FF 00050000 00000000
00000000
"""

private const val DUMP_CARNET_RECHARGED = """
04FCFE8E 3A7E1C90 C8480000 00000000
86080000 00000000 C5B0F647 DC1AEF17
C5CB0B26 C9F85CAB 38071203 E5D7ED3C
3D6103D3 F9526C02 2BD42000 00000000
00000000 38071203 E5D7ED3E 0D6103D3
F9525C02 2B7E2000 00000000 00000000
00000000 00000000 00000000 00000000
00000000 00000001 FB00C004 62582034
81041C41 00000000 00000000 00000000
000000BD 000000FF 00050000 00000000
00000000
"""

private const val DUMP_TRENORD_SCAN = """
045221FF B2881D91 B6480000 00000000
86080000 00000000 DBA0FF26 C7ECB282
00000000 79810D42 00000000 00000000
00000000 00000000 00000000 00000000
00000000 38071203 E5D7E13B 2D6103D3
F923EC02 38B42000 00000000 00000000
FDC87808 A6582052 F13D5C40 00000000
00000000 00000001 FDC88008 A6582052
F13D5C40 00000000 00000000 00000001
000000BD 000000FF 00050000 00000000
00000000
"""

private fun pagesOf(dump: String): List<UltralightPage> =
        dump.trim().split(Regex("\\s+")).map { UltralightPage(ImmutableByteArray.fromHex(it)) }

private fun cardOf(dump: String, counters: List<Int?> = emptyList()): UltralightCard =
        UltralightCard(
                cardModel = "MF0UL21",
                pages = pagesOf(dump),
                counters = counters)

class Ricaricami2004Test {
    @Test
    fun testSingleRideUsedCard() {
        // Counters as read on the card at this state: counter0 = ride complement,
        // counter1 = 0, counter2 grows by 256/512/768 per event.
        val card = cardOf(DUMP_SINGLE_USED, counters = listOf(131071, 0, 1792))

        assertTrue(Ricaricami2004UltralightTransitFactory.check(card))

        val id = Ricaricami2004UltralightTransitFactory.parseTransitIdentity(card)
        assertNotNull(id)
        assertEquals(Ricaricami2004UltralightTransitFactory.NAME, id.name)
        // ISO 14443 UID: 3 bytes of page 0 + the 4 bytes of page 1.
        assertEquals("04fd8732881d95", id.serialNumber)

        val data = Ricaricami2004UltralightTransitFactory.parseTransitData(card)
        assertIs<Ricaricami2004UltralightTransitData>(data)
        assertEquals("04fd8732881d95", data.serialNumber)

        // One ride used at this state.
        assertEquals(0, data.rides)
        // Counter 0 high word: first loaded ticket block.
        assertEquals(1, data.block)
        assertEquals(1792, data.eventCounter)

        // Validation slots: tap-in 08:10 Rondò (ATM), then tap-out 08:59 Rho (ATM).
        val taps = data.taps
        assertEquals(2, taps.size)
        assertEquals(490, taps[0].timeMinutes)
        assertEquals(0x34, taps[0].stationCode)
        assertEquals(0x61, taps[0].kindCode)
        assertEquals(539, taps[1].timeMinutes)
        assertEquals(0x32, taps[1].stationCode)
        assertEquals(0x62, taps[1].kindCode)

        // Contract descriptor for a single ticket, resolved to a human-readable name.
        assertEquals(0xF923EC02.toInt(), data.contractDescriptor)
        assertEquals("Ordinario Mi1-Mi3 90 min", data.tariffName)

        // The station code is resolved to a readable name.
        assertTrue(taps[0].displayText.contains("Rondò"))

        // Raw slot data is shown for undecoded fields ("sviluppi" scope).
        val info = assertNotNull(data.info)
        assertTrue(info.any { it is ListItem && it.text1?.toString() == "Validation slot A (pages 6, 24-26)" })
        assertTrue(info.any { it is ListItem && it.text1?.toString() == "Contract 1 (pages 17-21)" })
    }

    @Test
    fun testThirdValidationIsOrderedChronologically() {
        // Slot A now holds 09:01 (tap-in again) and slot B the previous 08:59 tap-out.
        // The slot order A,B is therefore wrong and the parsed list must be sorted.
        val card = cardOf(DUMP_SINGLE_THIRD_VALIDATION)

        val data = Ricaricami2004UltralightTransitFactory.parseTransitData(card)

        val taps = data.taps
        assertEquals(2, taps.size)
        assertEquals(539, taps[0].timeMinutes)
        assertEquals(0x62, taps[0].kindCode)
        assertEquals(541, taps[1].timeMinutes)
        assertEquals(0x66, taps[1].kindCode)
        // Slot letters still identify the source pages.
        assertEquals("B", taps[0].slot)
        assertEquals("A", taps[1].slot)
    }

    @Test
    fun testCarnetRechargedCard() {
        // Counter0 complement of 10 rides after the recharge; counter1 = 0.
        val card = cardOf(DUMP_CARNET_RECHARGED, counters = listOf(262133, 0, 13312))

        assertTrue(Ricaricami2004UltralightTransitFactory.check(card))

        val data = Ricaricami2004UltralightTransitFactory.parseTransitData(card)
        assertIs<Ricaricami2004UltralightTransitData>(data)

        assertEquals(10, data.rides)
        assertEquals(3, data.block)

        // The recharge slot carries a different contract descriptor.
        assertEquals(0xF9526C02.toInt(), data.contractDescriptor)
        assertEquals("Carnet 10 corse (Mi1-Mi3)", data.tariffName)

        // The recharge cleared slot A; slot B holds the last tap-out of the old block:
        // 00:48 (48 minutes of day) at Rondò. This exercises the timestamp parse
        // without the 0x4000 day marker.
        val taps = data.taps
        assertEquals(1, taps.size)
        assertEquals(48, taps[0].timeMinutes)
        assertEquals(0x34, taps[0].stationCode)
        assertEquals(0x62, taps[0].kindCode)

        val info = assertNotNull(data.info)
        // The reload zeroed the event pages of slot A (24-26), but its MAC page (6)
        // is still non-zero, so the raw item is still shown.
        assertTrue(info.any { it is ListItem && it.text1?.toString() == "Validation slot A (pages 6, 24-26)" })
        assertTrue(info.any { it is ListItem && it.text1?.toString() == "Contract 1 (pages 17-21)" })
    }

    @Test
    fun testTrenordReader() {
        val card = cardOf(DUMP_TRENORD_SCAN, counters = listOf(131071, 0, 2816))

        val data = Ricaricami2004UltralightTransitFactory.parseTransitData(card)
        val taps = data.taps
        assertEquals(2, taps.size)

        // Reader byte 0x08 identifies a Trenord gate.
        assertEquals(0x08, taps[0].reader)
        assertEquals(0xA6, taps[0].kindCode)
        assertEquals(0x52, taps[0].stationCode)
        assertEquals(542, taps[0].timeMinutes)
        assertEquals(544, taps[1].timeMinutes)
    }

    @Test
    fun testMissingFirstCounterDoesNotShiftRides() {
        // GET_COUNTER failed for counter 0: the card still reports counter 1 and 2.
        val card = cardOf(DUMP_SINGLE_USED, counters = listOf(null, 0, 1792))

        val data = Ricaricami2004UltralightTransitFactory.parseTransitData(card)

        // Unknown, not a value computed from the wrong counter.
        assertNull(data.rides)
        assertNull(data.block)
        assertEquals(1792, data.eventCounter)
    }

    @Test
    fun testErasedCounterMeansUnknownRides() {
        val card = cardOf(DUMP_SINGLE_USED, counters = listOf(0, 0, 1792))

        val data = Ricaricami2004UltralightTransitFactory.parseTransitData(card)

        // 65535 - 0 would claim 65535 remaining rides.
        assertNull(data.rides)
        assertEquals(0, data.block)
    }

    @Test
    fun testStateCodeIsExposed() {
        val card = cardOf(DUMP_SINGLE_USED, counters = listOf(131071, 0, 1792))
        val data = Ricaricami2004UltralightTransitFactory.parseTransitData(card)

        // 0x47A8 has the 0x4000 bit set: the unresolved per-validation code is 2.
        // It is not a date: two different days can share the same value.
        assertEquals(2, data.taps[0].stateCode)
    }

    @Test
    fun testBlankCardNotRecognized() {
        val pages = pagesOf("""
            047926D3 228E3A80 16480000 00000000
            00000000 00000000 00000000 00000000
            00000000 00000000 00000000 00000000
            00000000 00000000 00000000 00000000
            00000000 00000000 00000000 00000000
            00000000 00000000 00000000 00000000
            00000000 00000000 00000000 00000000
            00000000 00000000 00000000 00000000
            00000000 00000000 00000000 00000000
            00000000 00000000 00000000 00000000
            00000000
        """)

        val card = UltralightCard(cardModel = "MF0UL21", pages = pages)
        assertFalse(Ricaricami2004UltralightTransitFactory.check(card))
    }

    @Test
    fun testShortCardDoesNotCrash() {
        // Ultralight (MF0ICU1) has only 16 pages; pages 4 and 36 cannot both exist here.
        val pages = pagesOf("""
            047926D3 228E3A80 16480000 00000000
            00000000 00000000 00000000 00000000
            00000000 00000000 00000000 00000000
            00000000 00000000 00000000 00000000
        """)

        val card = UltralightCard(cardModel = "MF0ICU1", pages = pages)
        assertFalse(Ricaricami2004UltralightTransitFactory.check(card))
    }

    @Test
    fun testUnauthorizedPagesDoNotCrash() {
        val pages = pagesOf(DUMP_SINGLE_USED).mapIndexed { idx, page ->
            if (idx == 4 || idx == 36) UltralightPage.unauthorized() else page
        }

        val card = UltralightCard(cardModel = "MF0UL21", pages = pages)
        assertFalse(Ricaricami2004UltralightTransitFactory.check(card))
    }

    private fun tap(slot: String, stateCode: Int?, timeMinutes: Int? = 1133) =
            Ricaricami2004Tap(
                    slot = slot,
                    timeMinutes = timeMinutes,
                    stateCode = stateCode,
                    stationCode = 0x34,
                    reader = 0x04,
                    kindCode = 0x62,
                    timestampWord = ImmutableByteArray.fromHex("FE71B404"),
                    eventWord = ImmutableByteArray.fromHex("62582034"),
                    infoWord = ImmutableByteArray.fromHex("81835C40"),
                    stationNames = emptyMap())

    @Test
    fun testDedupKeepsOriginalCopy() {
        // After a recharge both slots can hold the same validation, the mirrored
        // copy with an incremented state code (Ticket 2 first recharge). The
        // original write (lower state code) is the one to keep.
        val mirrored = tap("A", 3)
        val original = tap("B", 2)
        val deduped = Ricaricami2004UltralightTransitFactory.dedupTaps(listOf(mirrored, original))
        assertEquals(1, deduped.size)
        assertEquals("B", deduped[0].slot)
    }

    @Test
    fun testDedupKeepsDistinctAndUndecodableTaps() {
        val a = tap("A", 2)
        val b = tap("B", null, timeMinutes = null)
        val c = tap("B", null, timeMinutes = null)
        assertEquals(3, Ricaricami2004UltralightTransitFactory.dedupTaps(listOf(a, b, c)).size)
    }

    @Test
    fun testInfoBankAndJourneyStart() {
        // Ticket 9 after the San Babila tap-out: station code 0x33 is Lima's
        // code, but the info page bank code 6 identifies San Babila. Both taps
        // carry journey-start 19:12 (1152) in the info page.
        val card = cardOf("""
04AFE8CB 02E31B90 6A480000 00000000 86080000 00000000 E5101648 7E871B99
A402755C FE737602 38071203 E5D7E13B FD6103D3 FA240C02 37602000 00000000
00000000 38071203 E5D7E13C 0D6103D3 F9A3FC02 2B7E2000 00000000 00000000
FE720004 61582034 81901C40 00000000 00000000 00000001 FE724C04 62582033
C1901C40 00000000 00000000 00000001 000000BD 000000FF 00050000 00000000
00000000
        """, counters = listOf(393214, 0, 8192))

        val data = Ricaricami2004UltralightTransitFactory.parseTransitData(card)
        assertEquals(2, data.taps.size)
        assertTrue(data.taps[1].displayText.contains("San Babila"), data.taps[1].displayText)
        assertEquals(6, data.taps[1].stationBank)
        assertEquals(1152, data.taps[0].journeyStartMinutes)
        assertEquals(1152, data.taps[1].journeyStartMinutes)
        assertFalse(data.hasUnknownStations)
    }
}
