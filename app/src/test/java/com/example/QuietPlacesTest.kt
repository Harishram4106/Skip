package com.example

import android.net.Uri
import com.example.network.PlaceResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class QuietPlacesTest {

  private fun place(id: String, level: String = "Low", isOpen: Boolean = true) = PlaceResponse(
    placeId = id, name = id, type = "cafe", latitude = 0.0, longitude = 0.0, address = "",
    currentQueue = 0, estimatedWait = 9, crowdLevel = level, isOpen = isOpen
  )

  /** Runs one check after another and returns who was alerted about each time. */
  private fun alerts(vararg checks: Pair<String, List<PlaceResponse>>): List<List<String>> {
    var history = AlertHistory()
    return checks.map { (day, places) ->
      val (fresh, next) = newlyQuiet(places, history, day)
      history = next
      fresh.map { it.placeId }
    }
  }

  @Test
  fun `alerts once when a place becomes quiet`() {
    val result = alerts(
      "mon" to listOf(place("a", "High")),
      "mon" to listOf(place("a")),
      "mon" to listOf(place("a"))
    )
    assertEquals(listOf(emptyList(), listOf("a"), emptyList<String>()), result)
  }

  @Test
  fun `a wait hovering around the limit alerts once a day`() {
    val quiet = listOf(place("a"))
    val busy = listOf(place("a", "Moderate"))
    val result = alerts("mon" to quiet, "mon" to busy, "mon" to quiet, "tue" to busy, "tue" to quiet)
    assertEquals(listOf(listOf("a"), emptyList(), emptyList(), emptyList(), listOf("a")), result)
  }

  @Test
  fun `a longer queue can qualify at thirty percent below its daytime average`() {
    val bank = place("bank", "Moderate").copy(estimatedWait = 21, usualWait = 30)
    val almost = bank.copy(estimatedWait = 22)
    assertEquals(
      listOf(emptyList(), listOf("bank"), emptyList(), emptyList<String>()),
      alerts("mon" to listOf(almost), "mon" to listOf(bank), "mon" to listOf(almost), "mon" to listOf(bank))
    )
    assertEquals("About 21 min · usually 30 min · Estimate", bank.alertText())
  }

  @Test
  fun `relative alerts require a valid baseline and an open place`() {
    val bank = place("bank", "Moderate").copy(estimatedWait = 20)
    val ineligible = listOf(bank, bank.copy(usualWait = 0), bank.copy(isOpen = false, usualWait = 40))
    assertEquals(emptyList<String>(), alerts("mon" to ineligible).single())
    assertEquals(listOf("cafe"), alerts("mon" to listOf(place("cafe").copy(usualWait = 10))).single())
  }

  @Test
  fun `a place that stays quiet overnight is not news in the morning`() {
    val quiet = listOf(place("a"))
    assertEquals(listOf(listOf("a"), emptyList<String>()), alerts("mon" to quiet, "tue" to quiet))
  }

  @Test
  fun `closed places are never called quiet`() {
    assertEquals(listOf(emptyList<String>()), alerts("mon" to listOf(place("a", isOpen = false))))
  }

  @Test
  fun `links survive the round trip and strange ones are ignored`() {
    for (target in listOf(LinkTarget.Place("osm_n1"), LinkTarget.Place("a/b?c d"), LinkTarget.SavedPlaces)) {
      assertEquals(target, LinkTarget.from(target.uri))
    }
    for (other in listOf("https://example.com/place/x", "skip://place/", "skip://elsewhere/x")) {
      assertNull(other, LinkTarget.from(Uri.parse(other)))
    }
    assertNull(LinkTarget.from(null))
  }
}
