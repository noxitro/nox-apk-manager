package com.noxitro.apkmanager.install

import android.content.Intent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 並行して入れたときに、OS の確認画面の要求を別の行と取り違えないこと。 */
@RunWith(RobolectricTestRunner::class)
class InstallEventsTest {

    @After
    fun tearDown() {
        InstallEvents.forget(1)
        InstallEvents.forget(2)
    }

    @Test
    fun `先に始めた方が終わっても、後の方の確認待ちが届く`() {
        val asked = mutableListOf<Int>()
        InstallEvents.register(1) { asked += 1 }
        InstallEvents.register(2) { asked += 2 }

        InstallEvents.emitResult(1, ApkInstaller.Result.Success("a"))
        InstallEvents.forget(1)
        InstallEvents.emitUserAction(2, Intent())

        assertEquals(listOf(2), asked)
    }
}
