package com.example

import com.example.network.PlaceResponse
import com.example.network.BestTimeResponse
import com.example.network.HourlySlot
import com.example.network.QueueResponse
import com.example.network.withQueue
import com.example.network.StatsResponse
import com.example.ui.theme.StatusGreen
import com.example.ui.theme.TextSecondary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure display/filtering logic - the parts most likely to silently show a user
 * the wrong thing, and the only parts testable without a device.
 */
class FormattingTest {

  // ─── Distance ───────────────────────────────────────────────────────────────

  @Test
  fun `no location yields no distance text`() {
    assertNull(formatDistance(null))
  }

  @Test
  fun `distance is in the units of the phone's region`() {
    assertEquals("3.1 mi", formatDistance(5.0, "US"))
    assertEquals("5.0 km", formatDistance(5.0, "IN"))
  }

  @Test
  fun `very close places read as nearby rather than a tiny number`() {
    assertEquals("nearby", formatDistance(0.05))
  }

  @Test
  fun `distance rounds to one decimal place`() {
    val formatted = formatDistance(12.3456, "US")!!
    assertTrue("expected one decimal, got $formatted", formatted.matches(Regex("""\d+\.\d mi""")))
  }

  @Test
  fun `zero distance is nearby not zero miles`() {
    assertEquals("nearby", formatDistance(0.0))
  }

  // ─── Waits ──────────────────────────────────────────────────────────────────

  private fun place(isOpen: Boolean, hours: String? = "24/7") = PlaceResponse(
    placeId = "p", name = "P", type = "bank", latitude = 0.0, longitude = 0.0, address = "",
    currentQueue = 0, estimatedWait = 12, crowdLevel = "Low", isOpen = isOpen,
    openingHours = hours, hoursListed = hours != null
  )

  @Test
  fun `source and time follow the current estimate even when the last report expires`() {
    val cafe = place(true).copy(timezone = "Asia/Kolkata")
    assertEquals("Estimate", cafe.waitSourceDetail())
    val queue = QueueResponse(2, 8, "Low", "2025-01-01T12:00:00+05:30", 1, "2025-01-01T06:25:00+00:00")
    val reported = cafe.withQueue(queue)
    assertEquals("1 report · latest Jan 1, 11:55 AM", reported.waitSourceDetail())
    val typical = reported.withQueue(queue.copy(recentReportCount = 0, latestReportAt = null, estimatedWait = 20))
    assertEquals("Typical wait · as of Jan 1, 12:00 PM", typical.waitSourceDetail())
    assertEquals(20, typical.estimatedWait)
    assertNull(typical.latestReportAt)
  }

  @Test
  fun `the recommendation can be beyond seven bars and only tomorrow's slots say tomorrow`() {
    val slots = (0..11).map { i ->
      val hour = (18 + i) % 24
      val day = if (hour < 6) "Tomorrow" else null
      val at = "2026-12-${if (day == null) 15 else 16}T${hour.toString().padStart(2, '0')}:00:00-05:00"
      val label = if (hour == 0) "12 AM" else if (hour < 6) "$hour AM" else "${hour - 12} PM"
      HourlySlot(label, if (i == 8) 8 else 20, "Low", at, day)
    }
    val best = BestTimeResponse("2 AM", "Tomorrow", 8, slots, slots[8].at)
    assertEquals(8, best.recommendedIndex())
    assertEquals("Tomorrow 2 AM", best.slotLabel(8))
    assertEquals("6 PM", best.slotLabel(0))
    assertEquals(8, best.copy(bestAt = null).recommendedIndex())
  }

  @Test
  fun `the server can choose the second occurrence of a repeated hour`() {
    val first = HourlySlot("1 AM", 12, "Low", "2026-11-01T01:00:00-04:00")
    val second = first.copy(at = "2026-11-01T01:00:00-05:00")
    val best = BestTimeResponse("1 AM", null, 12, listOf(first, second), second.at)
    assertEquals(1, best.recommendedIndex())
    assertEquals("1 AM UTC-05:00", best.slotLabel(1))
  }

  @Test
  fun `search surfaces the matching spelling when the primary name is in a different script`() {
    val cafe = place(true).copy(name = "Kovai Cafe", alternateNames = listOf("கோவை உணவகம்"))
    assertEquals("கோவை உணவகம்", cafe.matchedName(" கோவை "))
    assertEquals("கோவை உணவகம்", cafe.matchedName(java.text.Normalizer.normalize("கோவை", java.text.Normalizer.Form.NFD)))
    assertNull(cafe.matchedName("KOVAI"))
    assertNull(cafe.matchedName(" "))
  }

  @Test
  fun `an open place shows its wait in the crowd colour`() {
    assertEquals("12 min wait", waitLabel(place(isOpen = true)))
    assertEquals(StatusGreen, waitColor(place(isOpen = true)))
  }

  @Test
  fun `a closed place never advertises a wait`() {
    assertEquals("Closed", waitLabel(place(isOpen = false)))
    assertEquals(TextSecondary, waitColor(place(isOpen = false)))
  }

  @Test
  fun `assumed hours are never stated as fact`() {
    assertEquals("Likely closed", waitLabel(place(isOpen = false, hours = null)))
    assertTrue(hoursText(place(isOpen = true, hours = null)).startsWith("Hours not listed"))
  }

  @Test
  fun `each opening hours rule gets its own line`() {
    assertEquals(
      "Mo-Fr 09:00-17:00\nSa 10:00-14:00",
      hoursText(place(isOpen = true, hours = "Mo-Fr 09:00-17:00; Sa 10:00-14:00"))
    )
  }

  // ─── Time saved ─────────────────────────────────────────────────────────────

  @Test
  fun `time saved is never claimed without something behind it`() {
    fun stats(minutes: Int, visits: Int) = StatsResponse(minutes, visits, null, "")
    assertEquals("None yet", timeSaved(stats(0, 0)))
    assertEquals("None yet", timeSaved(stats(-8, 2)))
    assertEquals("About 25 min", timeSaved(stats(25, 1)))
    assertEquals("About 2 h", timeSaved(stats(120, 9)))
    assertEquals("About 2 h 5 min", timeSaved(stats(125, 9)))
    assertTrue(timeSavedNote(stats(25, 1)).contains("1 visit,"))
    assertTrue(timeSavedNote(stats(-8, 2)).contains("weren't shorter"))
  }

  // ─── Timestamps ─────────────────────────────────────────────────────────────

  @Test
  fun `iso timestamp is rendered human readably`() {
    val formatted = formatTimestamp("2026-08-09T12:40:35.914342+00:00")
    assertTrue("unexpected format: $formatted", formatted.contains("Aug 9"))
  }

  @Test
  fun `unparseable timestamp falls back to the raw value instead of crashing`() {
    assertEquals("not-a-timestamp", formatTimestamp("not-a-timestamp"))
  }
}
