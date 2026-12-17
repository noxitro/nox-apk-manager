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
    fun `history の書き損じは 1 件ずつ捨て、meta_json の残りは読める`() {
        val meta = json.decodeFromString<ProjectMeta>(
            """
            {"schema":1,"project":"x","packageName":"p",
             "builds":[
               {"file":"x-1.0-release.apk","variant":"release","versionName":"1.0","versionCode":10,"notes":["配列の notes"]},
               {"file":"x-0.9-release.apk","variant":"release","versionName":"0.9","versionCode":9,"notes":42}
             ],
             "history":[
               {"versionCode":13,"notes":"版名の無い項目"},
               {"versionCode":"abc","versionName":"1.2","notes":"数でない versionCode"},
               {"versionName":"1.1","notes":"versionCode の無い項目"},
               {"versionCode":11,"versionName":"1.1","notes":null},
               "文字列だけの項目",
               {"versionCode":"12","versionName":"1.2","notes":"文字列の versionCode"}
             ]}
            """
        )
        assertEquals("p", meta.packageName)
        assertEquals(listOf(10L, 9L), meta.builds.map { it.versionCode })
        val changes = collectChanges(meta)
        assertEquals(listOf(13L, 12L), changes.map { it.versionCode })
        assertEquals("code 13", changes[0].versionName)
    }

    @Test
    fun `history が null や配列でなくても meta_json は読める`() {
        for (history in listOf("null", "{}", "\"文\"")) {
            val meta = json.decodeFromString<ProjectMeta>(
                """{"schema":1,"project":"x","packageName":"p","builds":[],"history":$history}"""
            )
            assertEquals("p", meta.packageName)
            assertTrue(collectChanges(meta).isEmpty())
        }
    }

    @Test
    fun `入れる版の versionCode が分からないときは、更新で入る分を出さない`() {
        val latest = ApkBuild("id", "x-1.3-release.apk", Variant.RELEASE, "1.3", null, 1, null, null)
        val entry = entry(
            status = AppStatus.UpdateAvailable(InstalledInfo("p", "1.0", 10), latest),
            changes = listOf(ChangeNote(14, "1.4", "別の variant の版"), ChangeNote(11, "1.1", "新しい機能")),
        )
        assertTrue(entry.pendingChanges().isEmpty())
    }

    @Test
    fun `これまでの更新は入っている版までで、入れられない新しい版は出さない`() {
        val latest = ApkBuild("id", "x-1.3-release.apk", Variant.RELEASE, "1.3", 13, 1, null, null)
        val changes = listOf(
            ChangeNote(14, "1.4", "まだ置いていない版"),
            ChangeNote(13, "1.3", "直し"),
            ChangeNote(12, "1.2", "前の版と同じ文"),
            ChangeNote(11, "1.1", "前の版と同じ文"),
            ChangeNote(10, "1.0", "入っている版"),
            ChangeNote(9, "0.9", "古い版"),
            ChangeNote(8, "0.8", "古い版"),
        )
        // 更新あり: 入っている版(10)まで。更新で入る分と同じ文、同じ文の続きはまとめる
        val updatable = entry(AppStatus.UpdateAvailable(InstalledInfo("p", "1.0", 10), latest), changes)
        assertEquals(listOf(10L, 9L), updatable.pastChanges().map { it.versionCode })
        // 最新: 入っている版(13)まで。14 は出さない
        val upToDate = entry(AppStatus.UpToDate(InstalledInfo("p", "1.3", 13)), changes)
        assertEquals(listOf(13L, 12L, 10L, 9L), upToDate.pastChanges().map { it.versionCode })
        // 未導入: 入れる版(13)まで
        val notInstalled = entry(AppStatus.NotInstalled, changes).copy(selected = latest)
        assertEquals(listOf(13L, 12L, 10L, 9L), notInstalled.pastChanges().map { it.versionCode })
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
