package com.noxitro.apkmanager.install

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED
import android.content.pm.PackageInstaller.SessionParams.USER_ACTION_REQUIRED
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowPackageInstaller
import org.robolectric.util.ReflectionHelpers

/**
 * 確認画面を省く更新を、端末が断ったときの動き。
 *
 * Xiaomi の MIUI / HyperOS は、確認画面で許可されていないインストールを
 * `INSTALL_FAILED_ABORTED: Permission denied` で中止する。エミュレータの OS では起きないので、偽の OS で起こす。
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [FakeOs::class, FakeOs.Session::class])
class ApkInstallerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        FakeOs.reset()
        // Robolectric は、マニフェストの受信機のうち intent-filter の無いものを登録しない
        context.registerReceiver(
            InstallResultReceiver(),
            IntentFilter(InstallResultReceiver.ACTION),
            Context.RECEIVER_NOT_EXPORTED,
        )
    }

    @Test
    fun `Xiaomi の端末では、最初から確認画面を出す`() {
        ShadowBuild.setManufacturer("Xiaomi")
        FakeOs.refusesSilent = true

        val outcome = install(ApkInstaller(context))

        assertEquals(ApkInstaller.Result.Success(PACKAGE), outcome.result)
        assertEquals(listOf(USER_ACTION_REQUIRED), FakeOs.requested)
        assertEquals(1, outcome.confirmRequests)
    }

    @Test
    fun `ほかの端末でも、断られたら確認画面を出してやり直し、次からは最初から出す`() {
        FakeOs.refusesSilent = true
        val installer = ApkInstaller(context)

        val first = install(installer)

        assertEquals(ApkInstaller.Result.Success(PACKAGE), first.result)
        assertEquals(listOf(USER_ACTION_NOT_REQUIRED, USER_ACTION_REQUIRED), FakeOs.requested)
        assertEquals(1, first.confirmRequests)

        FakeOs.requested.clear()
        assertEquals(ApkInstaller.Result.Success(PACKAGE), install(installer).result)
        assertEquals(listOf(USER_ACTION_REQUIRED), FakeOs.requested)
    }

    @Test
    fun `断らない端末では、これまでどおり確認画面を省く`() {
        val outcome = install(ApkInstaller(context))

        assertEquals(ApkInstaller.Result.Success(PACKAGE), outcome.result)
        assertEquals(listOf(USER_ACTION_NOT_REQUIRED), FakeOs.requested)
        assertEquals(0, outcome.confirmRequests)
    }

    @Test
    fun `利用者が確認画面で取り消したら、やり直さない`() {
        FakeOs.asksAnyway = true
        FakeOs.userAccepts = false

        val outcome = install(ApkInstaller(context))

        assertTrue("${outcome.result}", outcome.result is ApkInstaller.Result.Aborted)
        assertEquals(listOf(USER_ACTION_NOT_REQUIRED), FakeOs.requested)
        assertEquals(1, outcome.confirmRequests)
    }

    @Test
    fun `確認画面で許可しても断られたら、くり返さずに失敗を返す`() {
        ShadowBuild.setManufacturer("Xiaomi")
        FakeOs.refusesEverything = true

        val outcome = install(ApkInstaller(context))

        assertTrue("${outcome.result}", outcome.result is ApkInstaller.Result.Aborted)
        assertEquals(listOf(USER_ACTION_REQUIRED), FakeOs.requested)
    }

    private data class Outcome(val result: ApkInstaller.Result, val confirmRequests: Int)

    /** 結果の通知はメインスレッドに届くので、流しながら待つ。 */
    private fun install(installer: ApkInstaller): Outcome {
        var confirmRequests = 0
        val apk = temp.newFile().apply { writeText("apk") }
        val pending = CoroutineScope(Dispatchers.IO).async {
            installer.install(apk, PACKAGE, onUserAction = { confirmRequests++ })
        }
        val deadline = System.nanoTime() + 10_000_000_000
        while (!pending.isCompleted) {
            check(System.nanoTime() < deadline) { "10 秒たっても結果が来ない。頼んだ内容: ${FakeOs.requested}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return Outcome(pending.getCompleted(), confirmRequests)
    }

    private companion object {
        const val PACKAGE = "com.example.app"
    }
}

/** PackageInstaller の代わり。頼まれた確認の要否を記録し、決めたとおりの結果を通知で返す。 */
@Implements(PackageInstaller::class)
class FakeOs : ShadowPackageInstaller() {

    @Implementation
    override fun createSession(params: PackageInstaller.SessionParams): Int {
        requested += ReflectionHelpers.getField<Int>(params, "requireUserAction")
        return super.createSession(params)
    }

    @Implements(PackageInstaller.Session::class)
    class Session : ShadowSession() {

        @Implementation
        override fun commit(statusReceiver: IntentSender) {
            val asks = requested.last() == USER_ACTION_REQUIRED || asksAnyway
            if (asks) {
                statusReceiver.report(PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    putExtra(Intent.EXTRA_INTENT, Intent("confirm"))
                }
            }
            when {
                asks && !userAccepts ->
                    statusReceiver.report(PackageInstaller.STATUS_FAILURE_ABORTED, "INSTALL_FAILED_ABORTED: User rejected permissions")
                refusesEverything || (refusesSilent && !asks) ->
                    statusReceiver.report(PackageInstaller.STATUS_FAILURE_ABORTED, "INSTALL_FAILED_ABORTED: Permission denied")
                else -> statusReceiver.report(PackageInstaller.STATUS_SUCCESS)
            }
        }

        private fun IntentSender.report(status: Int, message: String? = null, extras: Intent.() -> Unit = {}) {
            val result = Intent()
                .putExtra(PackageInstaller.EXTRA_STATUS, status)
                .putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, message)
                .putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, "com.example.app")
                .apply(extras)
            sendIntent(RuntimeEnvironment.getApplication(), 0, result, null, null, null)
        }
    }

    companion object {
        /** セッションごとに頼まれた、確認の要否。 */
        val requested = mutableListOf<Int>()

        /** 確認画面を省くよう頼まれたら断る(MIUI / HyperOS)。 */
        var refusesSilent = false

        /** 確認画面で許可されても断る。 */
        var refusesEverything = false

        /** 省くよう頼まれても確認画面を出す(ほかの経路で入れたアプリなど)。 */
        var asksAnyway = false

        var userAccepts = true

        fun reset() {
            requested.clear()
            refusesSilent = false
            refusesEverything = false
            asksAnyway = false
            userAccepts = true
        }
    }
}
