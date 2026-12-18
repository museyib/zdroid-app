package az.inci.zdroid.update

import az.inci.zdroid.R
import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.data.MemorySessionStore
import az.inci.zdroid.ui.common.UiText
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AppUpdaterTest {
    private val server = MockWebServer()
    private val dir: File = Files.createTempDirectory("zdroid-upd").toFile().also { it.deleteOnExit() }
    private var release = """{"versionCode":5,"downloadable":true}"""
    private var releaseCode = 200
    private var identity: ApkIdentity? = ApkIdentity("az.inci.zdroid", 5)
    private val logged = mutableListOf<String>()
    private lateinit var updater: AppUpdater

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when (request.url.encodedPath) {
                "/api/v1/app/releases/latest" -> MockResponse(code = releaseCode, body = release)
                "/api/v1/app/releases/latest/apk" -> MockResponse.Builder().code(200).body(Buffer().write(ByteArray(300_000) { 7 })).build()
                else -> MockResponse(code = 404)
            }
        }
        server.start()
        val session = MemorySessionStore(server.url("/").toString())
        session.saveTokens("S091", "access", "refresh")
        val client = ApiClient(session, appVersion = 4, onSessionExpired = {})
        updater = AppUpdater(client, dir, currentVersion = 4, packageName = "az.inci.zdroid", identify = { identity }) { logged += it }
    }

    @After
    fun stop() = server.close()

    @Test
    fun aNewerReleaseIsOfferedAndItsCheckedApkIsReady() = runTest {
        updater.check()
        assertEquals(UpdateState.Available(5), updater.state.value)

        updater.download(5)

        val ready = updater.state.value as UpdateState.Ready
        assertEquals(300_000L, ready.apk.length())
        assertFalse("no partial file left", File(dir, "ZDroid.apk.part").exists())
    }

    @Test
    fun theSameVersionIsTheLatestButTheQuietCheckSaysNothing() = runTest {
        release = """{"versionCode":4,"downloadable":true}"""
        updater.checkOnce()
        assertEquals(UpdateState.Idle, updater.state.value)

        updater.check()
        assertEquals(UpdateState.Latest, updater.state.value)
    }

    @Test
    fun noPublishedReleaseMeansNothingNew() = runTest {
        releaseCode = 404
        release = """{"title":"Not Found","status":404,"code":"release_not_found"}"""
        updater.check()
        assertEquals(UpdateState.Latest, updater.state.value)
    }

    @Test
    fun aReleaseWithoutAnApkIsReported() = runTest {
        release = """{"versionCode":5,"downloadable":false}"""
        updater.check()
        assertEquals(UpdateState.Failed(UiText.Res(R.string.err_apk_not_found)), updater.state.value)
    }

    @Test
    fun anApkOfAnotherAppOrOlderVersionIsDeletedNotInstalled() = runTest {
        identity = ApkIdentity("az.inci.zdroid", 9)
        updater.download(5)
        assertEquals(UpdateState.Failed(UiText.Res(R.string.err_update_invalid)), updater.state.value)
        assertFalse(File(dir, "ZDroid.apk").exists())

        identity = ApkIdentity("az.inci.zdroid", 4)
        updater.download(5)
        assertTrue(updater.state.value is UpdateState.Failed)
        assertEquals(2, logged.size)
    }
}