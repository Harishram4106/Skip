package com.example

import com.example.data.Coordinates
import com.example.network.PlaceResponse
import com.example.viewmodel.BestTimeUiState
import com.example.viewmodel.CheckInUiState
import com.example.viewmodel.PredictionUiState
import com.example.viewmodel.Area
import com.example.viewmodel.MainViewModel
import com.example.viewmodel.HomeStateHolder
import com.example.viewmodel.PlacesUiState
import com.example.viewmodel.QueueUiState
import com.example.viewmodel.SearchFilters
import com.example.viewmodel.SearchStateHolder
import com.example.viewmodel.SearchUiState
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Where the app looks for places, and what it hands the map. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlacesTest {

  private val timesSquare = Coordinates(40.758, -73.9855)
  private val brooklyn = Coordinates(40.69, -73.98)
  private val requests = LinkedBlockingQueue<String>()
  private lateinit var server: HttpServer

  @Before
  fun setUp() {
    Dispatchers.setMain(Dispatchers.Unconfined)
    server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.executor = Executors.newCachedThreadPool()
    server.createContext("/") { exchange ->
      val query = exchange.requestURI.query.orEmpty()
      requests += query
      if ("lat=${timesSquare.latitude}" in query) Thread.sleep(400) // slower than any other area
      val body = """[{"placeId":"$query","name":"P","type":"cafe","latitude":40.69,"longitude":-73.98,
        "address":"","currentQueue":0,"estimatedWait":9,"crowdLevel":"Low","distanceKm":0.0}]"""
      exchange.sendResponseHeaders(200, body.length.toLong())
      exchange.responseBody.use { it.write(body.toByteArray()) }
    }
    server.start()
    System.setProperty("http.proxyHost", "127.0.0.1")
    System.setProperty("http.proxyPort", server.address.port.toString())
  }

  @After
  fun tearDown() {
    System.clearProperty("http.proxyHost")
    System.clearProperty("http.proxyPort")
    server.stop(0)
    Dispatchers.resetMain()
  }

  private fun HomeStateHolder.loaded() = runBlocking {
    withTimeout(5_000) { placesState.first { it is PlacesUiState.Success } as PlacesUiState.Success }
  }

  @Test
  fun `asks for an area when the device won't say where it is`() {
    val viewModel = MainViewModel().session.home
    viewModel.setCoordinates(null)

    assertEquals(PlacesUiState.NeedsArea, viewModel.placesState.value)
    assertNull(requests.poll(200, TimeUnit.MILLISECONDS))

    viewModel.setArea(Area("Brooklyn", brooklyn))
    assertNull("distance from an unknown position", viewModel.loaded().places.single().distanceKm)
  }

  @Test
  fun `a picked area is searched but distances stay relative to the device`() {
    val viewModel = MainViewModel().session.home
    viewModel.setCoordinates(timesSquare)
    viewModel.setArea(Area("Brooklyn", brooklyn))

    val result = viewModel.loaded()
    assertEquals(brooklyn, result.center)
    assertEquals(7.6, result.places.single().distanceKm!!, 0.1)
  }

  @Test
  fun `the server only learns roughly where you are`() {
    val viewModel = MainViewModel().session.home
    viewModel.setCoordinates(Coordinates(40.6912345, -73.9854321))
    val place = viewModel.loaded().places.single()

    val query = requests.single()
    assertTrue(query, "lat=40.691&lng=-73.985" in query)
    assertEquals("distance uses the exact position", 0.48, place.distanceKm!!, 0.02)
  }

  @Test
  fun `a slow answer for the old area never replaces the new one`() {
    val viewModel = MainViewModel().session.home
    viewModel.setCoordinates(timesSquare)
    viewModel.setArea(Area("Brooklyn", brooklyn))
    viewModel.loaded()
    Thread.sleep(600)

    assertEquals(brooklyn, viewModel.loaded().center)
  }

  @Test
  fun `more results preserve the search and survive a failed request and overlapping pages`() {
    val fail = AtomicBoolean(true)
    val queries = LinkedBlockingQueue<String>()
    server.createContext("/places/search") { exchange ->
      val query = exchange.requestURI.query
      queries += query
      val offset = Regex("offset=([0-9]+)").find(query)!!.groupValues[1].toInt()
      val error = offset == 20 && fail.getAndSet(false)
      val ids = when (offset) {
        0 -> 1..20
        20 -> 20..39 // a live wait changed between pages
        else -> 40..41
      }
      val rows = ids.joinToString { id ->
        """{"placeId":"$id","name":"Cafe $id","type":"cafe","latitude":40.69,"longitude":-73.98,
          "address":"","currentQueue":0,"estimatedWait":9,"crowdLevel":"Low","alternateNames":["காபி"]}"""
      }
      val body = if (error) """{"detail":"try later"}"""
        else """{"items":[$rows],"offset":$offset,"limit":20,"total":42}"""
      val bytes = body.toByteArray()
      exchange.sendResponseHeaders(if (error) 503 else 200, bytes.size.toLong())
      exchange.responseBody.use { it.write(bytes) }
    }
    val session = MainViewModel().session
    session.home.setCoordinates(brooklyn)
    val search = session.search
    search.search(SearchFilters("காபி", "cafe", true, "near"))
    val first = search.page()
    assertEquals(20, first.places.size)
    assertEquals("காபி", first.places.first().alternateNames.single())
    assertEquals(0.0, first.places.first().distanceKm!!, 0.01)
    search.loadMore()
    val failed = search.page()
    assertEquals(first.places, failed.places)
    assertEquals("try later", failed.pageError)
    search.loadMore()
    val second = search.page()
    assertEquals(39, second.places.size)
    assertEquals(40, second.nextOffset)
    search.loadMore()
    val last = search.page()
    assertEquals((1..41).map { it.toString() }, last.places.map { it.placeId })
    assertTrue(!last.hasMore)
    search.loadMore()
    assertEquals(listOf("0", "20", "20", "40"), queries.map { it.substringAfter("offset=").substringBefore("&") })
    assertTrue(queries.all { query ->
      listOf("q=காபி", "type=cafe", "open_now=true", "sort=near", "lat=40.69", "lng=-73.98").all { it in query }
    })
    session.home.setArea(Area("Manhattan", timesSquare))
    assertEquals(20, search.page().nextOffset)
    assertTrue("lat=40.758" in queries.last())
  }

  private fun SearchStateHolder.page() = runBlocking {
    withTimeout(5_000) {
      searchState.first { it is SearchUiState.Success && !it.loadingMore } as SearchUiState.Success
    }
  }

  @Test
  fun `new filters cancel a pending page and start over`() {
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    server.createContext("/places/search") { exchange ->
      val query = exchange.requestURI.query
      val next = "offset=1&" in query
      if (next) {
        started.countDown()
        release.await(5, TimeUnit.SECONDS)
      }
      val id = if (next) "late" else if ("type=bank" in query) "new" else "old"
      val body = """{"items":[{"placeId":"$id","name":"P","type":"bank","latitude":1,"longitude":1,
        "address":"","currentQueue":0,"estimatedWait":9,"crowdLevel":"Low"}],"offset":0,"limit":20,"total":2}"""
      exchange.sendResponseHeaders(200, body.length.toLong())
      exchange.responseBody.use { it.write(body.toByteArray()) }
    }
    val search = MainViewModel().session.search
    search.search()
    assertEquals("old", search.page().places.single().placeId)
    search.loadMore()
    assertTrue(started.await(5, TimeUnit.SECONDS))
    search.loadMore()
    search.search(SearchFilters(type = "bank"))
    val page = search.page()
    assertEquals("new", page.places.single().placeId)
    release.countDown()
    runBlocking { assertNull(withTimeoutOrNull(400) { search.searchState.first { it != page } }) }
  }

  @Test
  fun `a delayed queue cannot replace the wait for the next place`() {
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    server.createContext("/places/") { exchange ->
      if (exchange.requestURI.path.endsWith("/photos")) {
        exchange.sendResponseHeaders(200, 2)
        exchange.responseBody.use { it.write("[]".toByteArray()) }
        return@createContext
      }
      val first = exchange.requestURI.path.endsWith("/first/details")
      if (first) {
        started.countDown()
        release.await(5, TimeUnit.SECONDS)
      }
      val wait = if (first) 47 else 8
      val body = """{"queue":{"currentQueue":1,"estimatedWait":$wait,"crowdLevel":"Low","recentReportCount":1,
        "latestReportAt":"2026-12-15T08:01:00+00:00","estimatedAt":"2026-12-15T08:03:00+00:00"},
        "prediction":{"predicted_wait":$wait,"crowd_level":"Low","confidence":"New","reason":"Typical"},
        "bestTime":null,"activeCheckIn":{"active":true,"placeId":"second","checkInId":"id"}}"""
      exchange.sendResponseHeaders(200, body.length.toLong())
      exchange.responseBody.use { it.write(body.toByteArray()) }
    }
    val vm = MainViewModel().session.detail
    val place = PlaceResponse("first", "Cafe", "cafe", 1.0, 2.0, "", 0, 9, "Low")
    vm.selectPlace(place)
    assertTrue(started.await(5, TimeUnit.SECONDS))
    vm.selectPlace(place.copy(placeId = "second"))
    val second = runBlocking {
      withTimeout(5_000) { vm.queueState.first { it is QueueUiState.Success } as QueueUiState.Success }
    }
    assertEquals(8, second.queue.estimatedWait)
    assertEquals(1, second.queue.recentReportCount)
    release.countDown()
    runBlocking {
      assertNull(withTimeoutOrNull(500) { vm.queueState.first { it != second } })
    }
    assertEquals("second", vm.selectedPlace.value?.placeId)
    assertEquals(8, (vm.predictionState.value as PredictionUiState.Success).prediction.predictedWait)
    assertTrue(vm.bestTimeState.value is BestTimeUiState.Error)
    assertEquals("id", (vm.checkInState.value as CheckInUiState.CheckedIn).checkin.checkInId)
  }

  @Test
  fun `place details use four requests including a two-review preview`() {
    val paths = LinkedBlockingQueue<String>()
    server.removeContext("/")
    server.createContext("/") { exchange ->
      paths += exchange.requestURI.path + (exchange.requestURI.query?.let { "?$it" } ?: "")
      val body = when (exchange.requestURI.path) {
        "/places/test/details" -> """{"queue":{"currentQueue":1,"estimatedWait":10,"crowdLevel":"Low"},
          "prediction":{"predicted_wait":10,"crowd_level":"Low","confidence":"New","reason":"Typical"},
          "bestTime":{"best_time":"9 AM","expected_wait":5,"all_predictions":[]},
          "activeCheckIn":{"active":true,"placeId":"other"}}"""
        "/places/test/photos" -> "[]"
        "/reviews/test" -> """{"reviews":[],"averageRating":0,"reviewCount":0}"""
        else -> """{"reports":[],"reportCount":0}"""
      }
      exchange.sendResponseHeaders(200, body.length.toLong())
      exchange.responseBody.use { it.write(body.toByteArray()) }
    }
    val vm = MainViewModel().session.detail
    vm.selectPlace(PlaceResponse("test", "Cafe", "cafe", 1.0, 2.0, "", 0, 9, "Low"))
    runBlocking { withTimeout(5000) { vm.queueState.first { it is QueueUiState.Success } } }
    assertEquals(5, (vm.bestTimeState.value as BestTimeUiState.Success).bestTime.expectedWait)
    assertEquals(CheckInUiState.Idle, vm.checkInState.value)
    assertEquals(setOf("/places/test/details", "/places/test/photos", "/reports/test", "/reviews/test?limit=2"),
      List(4) { paths.poll(5, TimeUnit.SECONDS) }.toSet())
    assertNull(paths.poll(200, TimeUnit.MILLISECONDS))
  }

  @Test
  fun `the map gets open waits, and closed places without a number`() {
    fun place(id: String, isOpen: Boolean) = PlaceResponse(
      placeId = id, name = "Cafe", type = "cafe", latitude = 1.0, longitude = 2.0,
      address = "", currentQueue = 0, estimatedWait = 9, crowdLevel = "Low", isOpen = isOpen
    )
    val json = placesGeoJson(listOf(place("a\"b", true).copy(recentReportCount = 2), place("c", false)))
    val features = JSONObject(json).getJSONArray("features")
    val open = features.getJSONObject(0)
    val closed = features.getJSONObject(1).getJSONObject("properties")

    assertEquals("a\"b", open.getJSONObject("properties").getString("id"))
    assertEquals("9 min\n2 reports", open.getJSONObject("properties").getString("label"))
    assertEquals("longitude comes first", 2.0, open.getJSONObject("geometry").getJSONArray("coordinates").getDouble(0), 0.0)
    assertEquals("Closed", closed.getString("level"))
    assertEquals("", closed.getString("label"))
  }
}
