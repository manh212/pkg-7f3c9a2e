package com.google.android.accessibility.talkback.recognition

import org.junit.Assert.*
import org.junit.Test

class LotteryTicketStoreTest {
  private val northern = LotteryOnlineResponseParser.STATIONS.filter { it.region == LotteryRegion.MIEN_BAC }

  private fun entry(station: LotteryStation, rawName: String? = null) = SavedLotteryTicket(
    "sample", ParsedLotteryTicket.Traditional(station, rawName, "14/12/2026", "12345", "5LT"),
    1000L, retryCount = 2, nextCheckAtMs = 2000L,
  )

  private fun legacy(rawName: String?): ParsedLotteryTicket.Traditional {
    val record = LotteryTicketStore.toJson(entry(northern.first(), rawName))
    record.remove("stationName")
    return LotteryTicketStore.fromJson(record)!!.ticket as ParsedLotteryTicket.Traditional
  }

  @Test fun storedStationIsIndependentOfSharedFeedAndRawName() {
    assertEquals(6, northern.size)
    for (station in LotteryOnlineResponseParser.STATIONS) {
      val original = entry(station)
      val restored = LotteryTicketStore.fromJson(LotteryTicketStore.toJson(original))
      assertEquals(original, restored)
      assertTrue(restored!!.summary().contains(station.displayName))
    }
  }

  @Test fun legacySharedFeedRecoversOnlyMatchingNorthernName() {
    for (station in northern) assertEquals(station, legacy(station.displayName).station)
    assertEquals("Nam Định", legacy("XSMB NAM DINH").station?.displayName)
    assertEquals("Hải Phòng", legacy("Miền Bắc - Hải Phòng").station?.displayName)
  }

  @Test fun missingOrConflictingLegacyNamesKeepRegionButDoNotGuessCity() {
    for (raw in listOf(null, "Miền Bắc", "XSMB", "An Giang", "Nam Định / Thái Bình")) {
      val station = legacy(raw).station!!
      assertEquals("Miền Bắc", station.displayName)
      assertEquals("mien-bac-xsmb", station.rssSlug)
      assertEquals("xsmb", station.htmlSlug)
      assertEquals(LotteryRegion.MIEN_BAC, station.region)
      val item = entry(station, raw)
      assertEquals(item, LotteryTicketStore.fromJson(LotteryTicketStore.toJson(item)))
    }
  }

  @Test fun restoredTicketUsesSameResultAndCorrectSpokenName() {
    val xml = "<item><link>/ngay-14-12-2026</link><description>1: 12345</description></item>"
    for (station in northern) {
      val ticket = legacy(station.displayName)
      val result = LotteryResultChecker.evaluateRssXml(xml, ticket.drawDate!!, ticket.number, ticket.station)
      assertTrue(result is LotteryCheckResult.Won)
      assertTrue(result!!.message.contains(station.displayName))
    }
  }
}
