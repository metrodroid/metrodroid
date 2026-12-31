/*
 * UltralightCardReaderTest.kt
 *
 * Reader-level tests for MIFARE Ultralight EV1 handling in
 * [UltralightCardReader.dumpTag]: GET_VERSION type detection, page dump and
 * the one-way counter reads (GET_COUNTER) that the Ricaricami (2024) factory
 * depends on. The parser tests inject counters directly into UltralightCard;
 * these tests exercise the path that produces them, using a fake transceiver.
 */

package au.id.micolous.metrodroid.card.ultralight

import au.id.micolous.metrodroid.card.CardTransceiveException
import au.id.micolous.metrodroid.card.TagReaderFeedbackInterface
import au.id.micolous.metrodroid.transit.CardInfo
import au.id.micolous.metrodroid.transit.ricaricami.Ricaricami2004UltralightTransitFactory
import au.id.micolous.metrodroid.util.ImmutableByteArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

private val FEEDBACK = object : TagReaderFeedbackInterface {
    override fun updateStatusText(msg: String) {}
    override fun updateProgressBar(progress: Int, max: Int) {}
    override fun showCardType(cardInfo: CardInfo?) {}
}

private class FakeUltralightTransceiver(
        private val pages: List<ImmutableByteArray>,
        private val counters: List<Int> = listOf(131071, 0, 1792),
        private val failVersion: Boolean = false,
        private val failCounter: Int = -1,
) : UltralightTransceiver {
    var reconnects = 0

    override val uid: ImmutableByteArray?
        get() = ImmutableByteArray.fromHex("04FD8732881D95")

    override fun reconnect() {
        reconnects++
    }

    override fun readPages(pageNumber: Int): ImmutableByteArray = ImmutableByteArray(16) { i ->
        val page = pages.getOrNull(pageNumber + i / 4)
        if (page != null) page[i % 4] else 0
    }

    override fun transceive(data: ImmutableByteArray): ImmutableByteArray = when (data[0].toInt() and 0xFF) {
        0x60 -> { // GET_VERSION
            if (failVersion) throw CardTransceiveException("GET_VERSION refused")
            // vendor=0x04, product=0x03 (Ultralight), storage size 0x0E at [6] = MF0UL21
            ImmutableByteArray.ofB(0x00, 0x04, 0x03, 0x01, 0x01, 0x00, 0x0E, 0x03)
        }
        0x39 -> { // GET_COUNTER
            val n = data[1].toInt() and 0xFF
            if (n == failCounter) throw CardTransceiveException("counter $n protected")
            val v = counters[n]
            ImmutableByteArray.ofB(v and 0xFF, (v shr 8) and 0xFF, (v shr 16) and 0xFF, 0)
        }
        else -> throw CardTransceiveException("unsupported command")
    }
}

private fun zeroPages(count: Int = 41): List<ImmutableByteArray> =
        List(count) { ImmutableByteArray.fromHex("00000000") }

class UltralightCardReaderTest {
    @Test
    fun testEv1DumpReadsPagesAndCounters() {
        val pages = zeroPages().toMutableList()
        pages[4] = ImmutableByteArray.fromHex("86080000")
        pages[36] = ImmutableByteArray.fromHex("000000BD")
        val fake = FakeUltralightTransceiver(pages)

        val card = UltralightCardReader.dumpTag(fake, FEEDBACK)

        assertNotNull(card)
        assertEquals("EV1_MF0UL21", card.cardModel)
        assertEquals(41, card.pages.size)
        assertEquals("86080000", card.pages[4].data.toHexString())
        // Counters are positional and assembled LSB-first from the 3 reply bytes.
        assertEquals(listOf(131071, 0, 1792), card.counters)
    }

    @Test
    fun testFailedCounterStaysNullAndDoesNotShiftOthers() {
        val fake = FakeUltralightTransceiver(zeroPages(), failCounter = 0)

        val card = UltralightCardReader.dumpTag(fake, FEEDBACK)

        assertNotNull(card)
        assertEquals(listOf(null, 0, 1792), card.counters)
        assertEquals(1, fake.reconnects)
    }

    @Test
    fun testNonEv1CardReadsNoCounters() {
        // Without a successful GET_VERSION the reader falls back to the legacy
        // type probe (MF0ICU1, 16 pages) and never attempts GET_COUNTER. This
        // matters on platforms that refuse EV1 commands (e.g. some CoreNFC
        // setups): the Ricaricami (2024) check then cannot pass, because its
        // fingerprint lives on pages 4 and 36.
        val fake = FakeUltralightTransceiver(zeroPages(16), failVersion = true)

        val card = UltralightCardReader.dumpTag(fake, FEEDBACK)

        assertNotNull(card)
        assertEquals("MF0ICU1", card.cardModel)
        assertEquals(16, card.pages.size)
        assertEquals(emptyList(), card.counters)
    }

    @Test
    fun testEv1DumpFeedsRicaricamiFactory() {
        // Same dump as Ricaricami2004Test.DUMP_SINGLE_USED, but this time the
        // pages and counters arrive through the reader instead of being
        // injected into UltralightCard by hand.
        val words = """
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
        """.trim().split(Regex("\\s+"))
        val pages = words.map { ImmutableByteArray.fromHex(it) }
        val fake = FakeUltralightTransceiver(pages)

        val card = UltralightCardReader.dumpTag(fake, FEEDBACK)

        assertNotNull(card)
        val data = Ricaricami2004UltralightTransitFactory.parseTransitData(card)
        assertEquals(0, data.rides)
        assertEquals(1, data.block)
        assertEquals(1792, data.eventCounter)
        assertEquals(2, data.taps.size)
    }
}
