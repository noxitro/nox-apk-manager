package com.noxitro.apkmanager.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 版ごとの紹介文(meta.json の history と各行の notes)の読み方と、更新で入る分の選び方。 */
class ChangeNotesTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `history も notes も無い古い meta_json はそのまま読めて紹介文は空`() {
        val meta = json.decodeFromString<ProjectMeta>(
            """{"schema":1,"project":"x","packageName":"p","builds":[{"file":"x-1.0-release.apk","variant":"release","versionName":"1.0","versionCode":1}]}"""
        )
        assertEquals(emptyList<ChangeNote>(), collectChanges(meta))
    }

    @Test
    fun `history を正とし、無い版だけ行の notes で補って新しい順に並べる`() {
        val meta = json.decodeFromString<ProjectMeta>(
            """
            {"schema":1,"project":"x","packageName":"p",
             "builds":[
               {"file":"x-1.0-release.apk","variant":"release","versionName":"1.0","versionCode":10,"notes":"行の文","builtAt":"2026-10-30T17:06:48Z"},
               {"file":"x-1.1-release.apk","variant":"release","versionName":"1.1","versionCode":11,"notes":"行の古い文"}
             ],
             "history":[
               {"versionCode":11,"versionName":"1.1","notes":"履歴の文","date":"2026-12-01"},
               {"versionCode":12,"versionName":"1.2","notes":"  APK はもう無い版  "},
               {"versionCode":13,"versionName":"1.3","notes":" "}
             ]}
            """
        )
        val changes = collectChanges(meta)
        assertEquals(listOf(12L, 11L, 10L), changes.map { it.versionCode })
        assertEquals("履歴の文", changes[1].notes)
        assertEquals("APK はもう無い版", changes[0].notes)          // 前後の空白は落とす
        assertEquals("2026-10-30", changes[2].date)                 // 行の notes は builtAt の日付を使う
    }

    @Test
    fun `更新で入るのは入っている版より新しく入れる版までで、同じ文はまとめる`() {
        val latest = ApkBuild("id", "x-1.3-release.apk", Variant.RELEASE, "1.3", 13, 1, null, null)
        val entry = entry(
            status = AppStatus.UpdateAvailable(InstalledInfo("p", "1.0", 10), latest),
            changes = listOf(
                ChangeNote(14, "1.4", "まだ置いていない版"),
                ChangeNote(13, "1.3", "直し"),
                ChangeNote(12, "1.2", "直し"),
                ChangeNote(11, "1.1", "新しい機能"),
                ChangeNote(10, "1.0", "入っている版"),
            ),
        )
        assertEquals(listOf(13L, 11L), entry.pendingChanges().map { it.versionCode })
    }

    @Test
    fun `更新が無い行では更新で入る分は空`() {
        val entry = entry(
            status = AppStatus.UpToDate(InstalledInfo("p", "1.1", 11)),
            changes = listOf(ChangeNote(11, "1.1", "新しい機能")),
        )
        assertTrue(entry.pendingChanges().isEmpty())
    }

    private fun entry(status: AppStatus, changes: List<ChangeNote>) = AppEntry(
        project = "x", folderId = "f", packageName = "p", label = "X", description = "説明",
        builds = emptyList(), selected = null, status = status, hasMeta = true, iconFileId = null,
        changes = changes,
    )
}
