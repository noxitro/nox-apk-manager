package com.noxitro.apkmanager.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.noxitro.apkmanager.model.AppEntry
import com.noxitro.apkmanager.model.ChangeNote
import com.noxitro.apkmanager.ui.theme.NoxApkManagerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 紹介文が行と詳細のシートに出ること。見た目は見ない。 */
@RunWith(RobolectricTestRunner::class)
class ChangeNotesScreenTest {

    @get:Rule
    val compose = createComposeRule()

    // updatable() は 0.5.0(code 5)が入っていて 0.6.0(code 6)が取れる行
    private fun withChanges(vararg changes: ChangeNote): AppEntry =
        updatable("photo", label = "Photo").copy(changes = changes.toList())

    private fun showRow(entry: AppEntry) = compose.setContent {
        NoxApkManagerTheme {
            AppRow(
                entry = entry, icon = null, job = null, batchRunning = false,
                onOpenDetail = {}, onInstall = {}, onOpenApp = {}, onDismissJob = {},
                onReopenConfirm = {}, onRetry = {}, onUninstallFailed = {},
            )
        }
    }

    private fun showSheet(entry: AppEntry, batchRunning: Boolean = false) = compose.setContent {
        NoxApkManagerTheme {
            AppDetailSheet(
                entry = entry, icon = null, job = null, batchRunning = batchRunning,
                onDismiss = {}, onInstall = {}, onOpenApp = {}, onUninstall = {},
            )
        }
    }

    @Test
    fun `更新のある行は説明の代わりに入る版の紹介文を出す`() {
        showRow(withChanges(ChangeNote(6, "0.6.0", "写真を回せる"), ChangeNote(5, "0.5.0", "入っている版")))

        compose.onNodeWithText("写真を回せる").assertExists()
        compose.onNodeWithText("Photo の説明").assertDoesNotExist()
    }

    @Test
    fun `入る版が複数なら行には最新の文とほかの件数を出す`() {
        showRow(fromVersion4(ChangeNote(6, "0.6.0", "写真を回せる"), ChangeNote(5, "0.5.0", "暗い画面")))

        compose.onNodeWithText("写真を回せる").assertExists()
        compose.onNodeWithText("ほか 1 件の更新").assertExists()
    }

    @Test
    fun `紹介文が長くても、ほかの件数は本文と別に出て切れない`() {
        val long = "更新のある行に、その版で変わることを出すようにした。詳細では、入っている版より新しい分と、これまでの更新を読める"
        showRow(fromVersion4(ChangeNote(6, "0.6.0", long), ChangeNote(5, "0.5.0", "暗い画面")))

        compose.onNodeWithText(long).assertExists()
        compose.onNodeWithText("ほか 1 件の更新").assertIsDisplayed()
    }

    @Test
    fun `詳細のシートには、入れる版より新しい版の紹介文を出さない`() {
        // updatable() は 0.5.0(code 5)が入っていて 0.6.0(code 6)が取れる。code 7 は別の variant にだけある版
        showSheet(withChanges(
            ChangeNote(7, "0.7.0", "まだ入れられない版"),
            ChangeNote(6, "0.6.0", "写真を回せる"),
            ChangeNote(5, "0.5.0", "暗い画面"),
        ))

        compose.onNodeWithText("写真を回せる").performScrollTo().assertExists()
        compose.onNodeWithText("暗い画面").performScrollTo().assertExists()
        compose.onNodeWithText("まだ入れられない版").assertDoesNotExist()
    }

    // 0.4.0(code 4)が入っていて 0.6.0(code 6)が取れる行。入る版が 2 つある
    private fun fromVersion4(vararg changes: ChangeNote): AppEntry =
        updatable("photo", label = "Photo").let {
            it.copy(
                status = com.noxitro.apkmanager.model.AppStatus.UpdateAvailable(
                    com.noxitro.apkmanager.model.InstalledInfo("com.noxitro.photo", "0.4.0", 4), it.selected!!,
                ),
                changes = changes.toList(),
            )
        }

    @Test
    fun `紹介文の無い行はこれまでどおり説明を出す`() {
        showRow(updatable("photo", label = "Photo"))

        compose.onNodeWithText("Photo の説明").assertExists()
    }

    @Test
    fun `詳細のシートは入る分と、これまでの更新を分けて出す`() {
        showSheet(withChanges(ChangeNote(6, "0.6.0", "写真を回せる", "2026-12-14"), ChangeNote(5, "0.5.0", "暗い画面")))

        compose.onNodeWithText("この更新で変わること").performScrollTo().assertExists()
        compose.onNodeWithText("0.6.0 · 2026-12-14").performScrollTo().assertExists()
        compose.onNodeWithText("これまでの更新").performScrollTo().assertExists()
        compose.onNodeWithText("暗い画面").performScrollTo().assertExists()
    }

    @Test
    fun `これまでの更新は 5 件まで出し、残りは押すと開く`() {
        val changes = (1L..8L).map { ChangeNote(it, "0.$it.0", "変更 $it") }.reversed()
        showSheet(updatable("photo", label = "Photo").copy(
            status = com.noxitro.apkmanager.model.AppStatus.UpToDate(
                com.noxitro.apkmanager.model.InstalledInfo("com.noxitro.photo", "0.8.0", 8),
            ),
            changes = changes,
        ))

        compose.onNodeWithText("この更新で変わること").assertDoesNotExist()
        compose.onNodeWithText("変更 4").performScrollTo().assertExists()
        compose.onNodeWithText("変更 3").assertDoesNotExist()
        compose.onNodeWithText("さらに表示(3 件)").performScrollTo().performClick()
        compose.onNodeWithText("変更 1").performScrollTo().assertExists()
    }

    @Test
    fun `一括更新の最中は、詳細からも入れられない`() {
        showSheet(updatable("photo"), batchRunning = true)

        compose.onNodeWithText("更新").assertIsNotEnabled()
        compose.onNodeWithText("アンインストール").assertIsNotEnabled()
    }
}
