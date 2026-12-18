package com.example

import com.example.data.ApiResult
import com.example.data.SkipRepository
import com.example.network.SkipApiClient
import com.example.network.UserResponse
import com.example.viewmodel.AccountUiState
import com.example.viewmodel.AuthUiState
import com.example.viewmodel.ContributionsUiState
import com.example.viewmodel.DeletionUiState
import com.example.viewmodel.FavoritesUiState
import com.example.viewmodel.MainViewModel
import com.example.viewmodel.SearchFilters
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What ends a session and what must not, through the real HTTP client. A local
 * server stands in for the backend by acting as the JVM's HTTP proxy.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SessionTest {

  private data class Seen(val path: String, val authorization: String?)

  private val seen = LinkedBlockingQueue<Seen>()
  private val replies = mutableMapOf<String, Pair<Int, String>>()
  private val user = UserResponse("u1", "Name", "a@example.com", "now")
  private lateinit var server: HttpServer

  @Before
  fun setUp() {
    Dispatchers.setMain(Dispatchers.Unconfined)
    server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/") { exchange ->
      val path = exchange.requestURI.path
      seen += Seen(path, exchange.requestHeaders.getFirst("Authorization"))
      val (code, body) = replies[path] ?: (401 to """{"detail":"Unauthorized"}""")
      exchange.sendResponseHeaders(code, body.length.toLong())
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
    SkipApiClient.clearTokens()
    SkipApiClient.onAuthFailure = null
    server.stop(0)
    Dispatchers.resetMain()
  }

  private fun signedIn() = MainViewModel().apply {
    auth.restoreSession("ACCESS", "REFRESH", user)
    SkipApiClient.onAuthFailure = { auth.onSessionExpired() }
  }

  @Test
  fun `logout sends the token it is revoking`() {
    replies["/logout"] = 200 to """{"message":"Logged out"}"""
    signedIn().auth.logout()

    assertEquals(Seen("/logout", "Bearer ACCESS"), seen.poll(5, TimeUnit.SECONDS))
    assertNull(SkipApiClient.authToken)
  }

  @Test
  fun `logout discards the previous account's search and saved places`() {
    replies["/logout"] = 200 to """{"message":"Logged out"}"""
    replies["/favorites"] = 200 to """[{"placeId":"p","name":"P","type":"cafe","latitude":1.0,
      "longitude":1.0,"address":"","currentQueue":0,"estimatedWait":9,"crowdLevel":"Low","usualWait":23}]"""
    val vm = signedIn()
    val previous = vm.session
    previous.favorites.loadFavorites()
    val saved = runBlocking {
      withTimeout(5_000) {
        previous.favorites.favoritesState.first { it is FavoritesUiState.Success }
      }
    } as FavoritesUiState.Success
    assertEquals(23, saved.places.single().usualWait)
    previous.search.search(SearchFilters(query = "a private search"))
    vm.auth.logout()
    assertTrue(vm.session !== previous)
    assertEquals("", vm.session.search.filters.value.query)
    assertEquals(FavoritesUiState.Idle, vm.session.favorites.favoritesState.value)
    assertEquals("/favorites", seen.poll(5, TimeUnit.SECONDS)?.path)
    assertEquals("/logout", seen.poll(5, TimeUnit.SECONDS)?.path)
  }

  @Test
  fun `a failed refresh that is not a 401 keeps the session`() {
    val viewModel = signedIn()
    for (code in listOf(429, 500, 503)) {
      replies["/refresh"] = code to """{"detail":"try later"}"""
      runBlocking { SkipRepository().getFavorites() }
      assertEquals("after $code", user, viewModel.auth.currentUser.value)
      assertEquals("after $code", "REFRESH", SkipApiClient.refreshToken)
    }
  }

  @Test
  fun `a rejected refresh token ends the session`() {
    val viewModel = signedIn()
    runBlocking { SkipRepository().getFavorites() }

    assertNull(viewModel.auth.currentUser.value)
    assertTrue(viewModel.auth.sessionExpired.value)
    assertNull(SkipApiClient.refreshToken)
  }

  @Test
  fun `a wrong password is not reported as an expired session`() {
    val viewModel = MainViewModel()
    SkipApiClient.onAuthFailure = { viewModel.auth.onSessionExpired() }
    runBlocking { SkipRepository().login("a@example.com", "wrong") }

    assertFalse(viewModel.auth.sessionExpired.value)
  }

  @Test
  fun `a wrong password when deleting keeps you signed in`() {
    val viewModel = signedIn()
    viewModel.session.profile.deleteAccount("wrong")

    val state = runBlocking { withTimeout(5_000) { viewModel.session.profile.deletionState.first { it is DeletionUiState.Error } } }
    assertEquals(DeletionUiState.Error("That password isn't right"), state)
    assertEquals(user, viewModel.auth.currentUser.value)
    assertEquals(listOf("/delete-account"), seen.map { it.path })
  }

  @Test
  fun `deleting the account signs you out`() {
    replies["/delete-account"] = 200 to """{"message":"Deleted"}"""
    val viewModel = signedIn()
    viewModel.session.profile.deleteAccount("right")

    runBlocking { withTimeout(5_000) { viewModel.auth.currentUser.first { it == null } } }
    assertNull(SkipApiClient.authToken)
    assertNull(SkipApiClient.refreshToken)
    assertFalse(viewModel.auth.sessionExpired.value)
  }

  @Test
  fun `signing in with Google starts a session`() {
    replies["/auth/google"] = 200 to """{"message":"ok","token":"A2","refreshToken":"R2",
      "user":{"userId":"g1","name":"G","email":"g@gmail.com","createdAt":"now","mustConfirmEmail":false,"hasPassword":false}}"""
    val viewModel = MainViewModel()
    viewModel.auth.signInWithGoogle { ApiResult.Success("google-token") }

    val signedIn = runBlocking { withTimeout(5_000) { viewModel.auth.currentUser.first { it != null }!! } }
    assertEquals("g1", signedIn.userId)
    assertFalse(signedIn.hasPassword)
    assertEquals("A2", SkipApiClient.authToken)
  }

  @Test
  fun `closing the Google picker is not an error`() {
    val viewModel = MainViewModel()
    viewModel.auth.signInWithGoogle { null }
    assertEquals(AuthUiState.Idle, viewModel.auth.authState.value)
    viewModel.auth.signInWithGoogle { ApiResult.Error("No Google account") }
    assertEquals(AuthUiState.Error("No Google account"), viewModel.auth.authState.value)
    assertTrue(seen.isEmpty())
  }

  @Test
  fun `a refused review tells the person why`() {
    replies["/reviews/p"] = 403 to """{"detail":"Confirm your email first"}"""
    val viewModel = signedIn()
    viewModel.session.contributions.submitReview("p", 5, "")
    assertEquals("Confirm your email first", runBlocking { withTimeout(5_000) { viewModel.session.messages.first() } })
  }

  @Test
  fun `confirming the email elsewhere shows up in the app`() {
    val viewModel = signedIn()
    fun reply(id: String, mustConfirm: Boolean) {
      replies["/me"] = 200 to
        """{"userId":"$id","name":"N","email":"e","createdAt":"now","mustConfirmEmail":$mustConfirm,"hasPassword":true}"""
    }
    reply("u1", true)
    viewModel.session.profile.refreshUser()
    runBlocking { withTimeout(5_000) { viewModel.auth.currentUser.first { it?.mustConfirmEmail == true } } }

    reply("someone-else", false)
    viewModel.session.profile.refreshUser()
    Thread.sleep(300)
    assertEquals("u1", viewModel.auth.currentUser.value?.userId)
  }

  @Test
  fun `changing the password saves the new session`() {
    replies["/me/password"] = 200 to """{"message":"ok","token":"A2","refreshToken":"R2",
      "user":{"userId":"u1","name":"Name","email":"a@example.com","createdAt":"now"}}"""
    val viewModel = signedIn()
    var saved: Pair<String, String>? = null
    SkipApiClient.onTokensRefreshed = { access, refresh -> saved = access to refresh }
    viewModel.session.profile.changePassword("old", "brand-new")

    runBlocking { withTimeout(5_000) { viewModel.session.profile.accountState.first { it is AccountUiState.Done } } }
    assertEquals("A2" to "R2", saved)
    assertEquals("A2" to "R2", SkipApiClient.authToken to SkipApiClient.refreshToken)
    SkipApiClient.onTokensRefreshed = null
  }

  @Test
  fun `a refused account change says why and changes nothing`() {
    replies["/me/password"] = 403 to """{"detail":"That password isn't right"}"""
    val viewModel = signedIn()
    viewModel.session.profile.changePassword("wrong", "brand-new")

    val state = runBlocking { withTimeout(5_000) { viewModel.session.profile.accountState.first { it is AccountUiState.Error } } }
    assertEquals(AccountUiState.Error("That password isn't right"), state)
    assertEquals("ACCESS", SkipApiClient.authToken)
    assertEquals(user, viewModel.auth.currentUser.value)
  }

  @Test
  fun `editing a review from contributions leaves the open place alone`() {
    fun place(id: String) = """{"placeId":"$id","name":"$id","type":"cafe","latitude":1.0,"longitude":1.0,
      "address":"","currentQueue":0,"estimatedWait":5,"crowdLevel":"Low"}"""
    val review = """{"reviewId":"r1","placeId":"other","placeName":"Other","userId":"u1","userName":"N","rating":4,
      "comment":"","timestamp":"2026-12-15T12:00:00+00:00"}"""
    replies["/refresh"] = 500 to "{}" // the calls not stubbed here must not end the session
    replies["/places/open"] = 200 to place("open")
    replies["/places/other"] = 200 to place("other")
    replies["/reviews/other"] = 200 to review
    replies["/me/contributions"] = 200 to """{"reviews":[$review],"reports":[],"photos":[]}"""
    val viewModel = signedIn()
    viewModel.session.contributions.loadContributions()
    runBlocking { withTimeout(5_000) { viewModel.session.contributions.contributionsState.first { it is ContributionsUiState.Success } } }
    viewModel.session.detail.selectPlace(runBlocking { SkipRepository().getPlace("open") as ApiResult.Success }.data)
    seen.clear()

    viewModel.session.contributions.submitReview("other", 4, "")
    Thread.sleep(500)
    assertEquals("open", viewModel.session.detail.selectedPlace.value?.placeId)
    assertTrue("the list was reloaded", seen.any { it.path == "/me/contributions" })
  }

  @Test
  fun `server errors are shown as readable messages`() {
    fun messageFor(body: String): String {
      replies["/places/x"] = 422 to body
      return (runBlocking { SkipRepository().getPlace("x") } as ApiResult.Error).message
    }
    assertEquals("Too long", messageFor("""{"detail":[{"type":"t","msg":"Too long"}]}"""))
    assertEquals("""Say "hi" now""", messageFor("""{"detail":"Say \"hi\" now"}"""))
    assertEquals("not json", messageFor("not json"))
  }
}
