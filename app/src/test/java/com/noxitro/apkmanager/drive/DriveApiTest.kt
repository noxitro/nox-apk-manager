package com.noxitro.apkmanager.drive

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/** Drive の応答ごとのやり直しと、ダウンロードの中止。 */
class DriveApiTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private val refreshes = mutableListOf<Boolean>()
    private val api by lazy {
        DriveApi(OkHttpClient(), server.url("/files").toString()) { force -> refreshes += force; "token" }
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun respond(code: Int, body: String = "") =
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))

    private fun codeOf(block: suspend () -> Unit): Int = runBlocking {
        try {
            block()
            200
        } catch (e: DriveException) {
            e.code
        }
    }

    @Test
    fun `混雑の失敗は待ってやり直す`() = runBlocking {
        respond(503)
        // 長い説明が先に 2 回来て、理由(reason)は 500 文字より後ろになる
        val text = "User Rate Limit Exceeded. " + "Rate of requests for user exceed configured project quota. ".repeat(6)
        respond(403, """{"error":{"code":403,"message":"$text","errors":[{"message":"$text","reason":"userRateLimitExceeded"}]}}""")
        respond(200, "中身")

        assertEquals("中身", api.downloadText("a"))
        // 混雑ではトークンを取り直さない
        assertEquals(listOf(false, false, false), refreshes)
    }

    @Test
    fun `混雑が続けば諦めて失敗にする`() {
        repeat(3) { respond(503) }

        assertEquals(503, codeOf { api.downloadText("a") })
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `認証の失敗はトークンを取り直して 1 回だけやり直す`() {
        repeat(2) { respond(401) }

        assertEquals(401, codeOf { api.downloadText("a") })
        assertEquals(listOf(false, true), refreshes)
    }

    @Test
    fun `見つからないときはやり直さない`() {
        respond(404)

        assertEquals(404, codeOf { api.downloadText("a") })
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `ダウンロードの途中で中止すると、落とし終わるのを待たずに止まる`() = runBlocking {
        // 64KB を 100ms ごと。最後まで落とすと 10 秒かかる
        server.enqueue(
            MockResponse().setBody(Buffer().write(ByteArray(6_400_000))).throttleBody(64_000, 100, TimeUnit.MILLISECONDS),
        )
        val dest = File(tmp.root, "app.apk")
        val download = async(Dispatchers.IO) { api.downloadToFile("a", dest, 6_400_000) }
        delay(800)

        val started = System.nanoTime()
        download.cancelAndJoin()
        val waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

        assertTrue("中止に $waited ms かかった", waited < 3_000)
        assertFalse(dest.exists())
        assertFalse(File(tmp.root, "app.apk.part").exists())
    }
}
