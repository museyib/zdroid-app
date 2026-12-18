package az.inci.zdroid.api

import az.inci.zdroid.data.MemorySessionStore
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ApiClientTest {

    private val server = MockWebServer()
    private lateinit var session: MemorySessionStore
    private var expired = 0

    private val me = """{"userId":"S091","deviceId":"d1","scope":null,"permissions":[],"params":[]}"""
    private val tokens = """{"accessToken":"new-access","refreshToken":"new-refresh","tokenType":"Bearer","expiresIn":900}"""

    @Before
    fun start() {
        server.start()
        session = MemorySessionStore(server.url("/").toString())
        session.saveTokens("S091", "old-access", "old-refresh")
    }

    @After
    fun stop() {
        server.close()
    }

    private val logged = mutableListOf<String>()

    private fun client() = ApiClient(session, appVersion = 7, log = { logged += it }) { expired++ }

    @Test
    fun failedCallsAreLoggedWithoutBodiesOrTokens() = runTest {
        server.enqueue(MockResponse(code = 409, body = """{"title":"Conflict","status":409,"code":"open_documents","detail":"secret"}"""))
        server.enqueue(MockResponse(body = me))
        val api = client().api()

        runCatching { api.me() }
        api.me()

        assertEquals(listOf("GET /api/v1/me -> 409 open_documents"), logged)
    }

    @Test
    fun sendsTokenAndAppVersion() = runTest {
        server.enqueue(MockResponse(body = me))
        assertEquals("S091", client().api().me().userId)
        val r = server.takeRequest()
        assertEquals("Bearer old-access", r.headers["Authorization"])
        assertEquals("7", r.headers["X-App-Version"])
    }

    @Test
    fun expiredAccessTokenIsRenewedOnceAndTheCallRepeated() = runTest {
        server.enqueue(MockResponse(code = 401))
        server.enqueue(MockResponse(body = tokens))
        server.enqueue(MockResponse(body = me))

        assertEquals("S091", client().api().me().userId)

        server.takeRequest()
        val refresh = server.takeRequest()
        assertEquals("/api/v1/auth/refresh", refresh.url.encodedPath)
        assertTrue(refresh.body!!.utf8().contains("old-refresh"))
        assertNull("refresh call carries no bearer token", refresh.headers["Authorization"])
        assertEquals("Bearer new-access", server.takeRequest().headers["Authorization"])
        assertEquals("new-access", session.accessToken)
        assertEquals("new-refresh", session.refreshToken)
        assertEquals(0, expired)
    }

    @Test
    fun rejectedRefreshEndsTheSession() = runTest {
        server.enqueue(MockResponse(code = 401))
        server.enqueue(MockResponse(code = 401))
        try {
            client().api().me()
            fail("expected 401")
        } catch (e: retrofit2.HttpException) {
            assertEquals(401, e.code())
        }
        assertNull(session.accessToken)
        assertNull(session.refreshToken)
        assertEquals(1, expired)
    }

    @Test
    fun baseUrlIsNormalised() {
        assertEquals("http://host:8080/", ApiClient.baseUrl("host:8080"))
        assertEquals("https://h/", ApiClient.baseUrl("https://h/"))
    }
}
