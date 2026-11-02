/*
 * UltralightCardReader.kt
 *
 * Copyright 2016-2018 Michael Farrell <micolous+git@gmail.com>
 * Copyright 2019 Google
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

package au.id.micolous.metrodroid.card.ultralight

import au.id.micolous.metrodroid.card.CardLostException
import au.id.micolous.metrodroid.card.CardTransceiveException
import au.id.micolous.metrodroid.card.CardTransceiver
import au.id.micolous.metrodroid.card.TagReaderFeedbackInterface
import au.id.micolous.metrodroid.multi.Localizer
import au.id.micolous.metrodroid.multi.Log
import au.id.micolous.metrodroid.multi.R
import au.id.micolous.metrodroid.util.ImmutableByteArray
import au.id.micolous.metrodroid.util.toImmutable

object UltralightCardReader {
    private const val TAG = "UltralightCardReader"

    fun dumpTag(tech: UltralightTransceiver, feedbackInterface: TagReaderFeedbackInterface): UltralightCard? {
        feedbackInterface.updateProgressBar(0, 1)
        feedbackInterface.updateStatusText(Localizer.localizeString(R.string.mfu_detect))

        val p = UltralightProtocol(tech)
        val tRaw = p.getCardType()
        val t = tRaw.parse()

        if (t.pageCount <= 0) {
            return null
        }

        feedbackInterface.updateStatusText(Localizer.localizeString(R.string.mfu_reading))
        feedbackInterface.showCardType(null)

        // Now iterate through the pages and grab all the datas
        var pageNumber = 0
        var pageBuffer = ImmutableByteArray(0)
        val pages = mutableListOf<UltralightPage>()
        var unauthorized = false
        while (pageNumber < t.pageCount) {
            if (pageNumber % 4 == 0) {
                feedbackInterface.updateProgressBar(pageNumber, t.pageCount)
                // Lets make a new buffer of data. (16 bytes = 4 pages * 4 bytes)
                try {
                    pageBuffer = tech.readPages(pageNumber)
                    unauthorized = false
                } catch (e: CardTransceiveException) {
                    // Transceive failure, maybe authentication problem
                    unauthorized = true
                    Log.d(TAG, "Unable to read page $pageNumber", e)
                }

            }

            // Now lets stuff this into some pages.
            if (!unauthorized) {
                pages.add(UltralightPage(
                        pageBuffer.sliceOffLen(
                        pageNumber % 4 * UltralightCard.PAGE_SIZE, UltralightCard.PAGE_SIZE)))
            } else {
                pages.add(UltralightPage.unauthorized())
            }
            pageNumber++
        }

        // One-way counters are a MIFARE Ultralight EV1 / NTAG feature, signalled by a
        // successful GET_VERSION earlier. Cards without password protection on the
        // counters return them unauthenticated; anything else is recorded as null so a
        // failed read never shifts the following counters to the wrong index.
        val counters = mutableListOf<Int?>()
        if (tRaw.versionCmd != null) {
            for (n in 0 until 3) {
                try {
                    val reply = p.getCounter(n.toByte())
                    if (reply.size >= 3) {
                        counters += (reply[0].toInt() and 0xff) or
                                ((reply[1].toInt() and 0xff) shl 8) or
                                ((reply[2].toInt() and 0xff) shl 16)
                    } else {
                        counters += null
                    }
                } catch (e: CardTransceiveException) {
                    Log.d(TAG, "Unable to read counter $n", e)
                    counters += null
                    tech.reconnect()
                } catch (e: CardLostException) {
                    Log.d(TAG, "Card lost while reading counter $n", e)
                    counters += null
                    tech.reconnect()
                    break
                }
            }
        }

        // Now we have pages to stuff in the card.
        return UltralightCard(cardModel = t.toString(), cardRawModel = tRaw,
            pages = pages, isPartialRead = false, counters = counters)
    }

    class PageReader(val base: CardTransceiver) : CardTransceiver by base, UltralightTransceiver {
        override fun readPages(pageNumber: Int): ImmutableByteArray =
            base.transceive(ImmutableByteArray.ofB(0x30, pageNumber))
    }

    fun dumpTagA(
        tech: CardTransceiver,
        feedbackInterface: TagReaderFeedbackInterface
    ): UltralightCard? = dumpTag(
        PageReader(tech),
        feedbackInterface
    )
}
