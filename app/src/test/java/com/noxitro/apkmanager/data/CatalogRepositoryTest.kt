package com.noxitro.apkmanager.data

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.noxitro.apkmanager.drive.DriveApi
import com.noxitro.apkmanager.drive.DriveException
import com.noxitro.apkmanager.drive.DriveSource
import com.noxitro.apkmanager.model.AppStatus
import com.noxitro.apkmanager.model.Variant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException

/** 配布フォルダの読み取り。Drive は偽物にして、失敗したときの扱いを見る。 */
@RunWith(RobolectricTestRunner::class)
class CatalogRepositoryTest {

    private class FakeDrive(var iconTime: String = "2026-01-01T00:00:00Z", val readMeta: () -> String) : DriveSource {
        var iconDownloads = 0
        private val folder = DriveApi.DriveFile("dir", "photo", DriveApi.FOLDER_MIME)
        override suspend fun findBuildsFolder() = DriveApi.DriveFile("root", "builds", DriveApi.FOLDER_MIME)
        override suspend fun listChildren(folderId: String) = if (folderId == "root") listOf(folder) else listOf(
            DriveApi.DriveFile("apk", "photo-0.2.0-release.apk", "application/octet-stream", 10),
            DriveApi.DriveFile("meta", "meta.json", "application/json"),
            DriveApi.DriveFile("icon", "icon.png", "image/png", modifiedTime = iconTime),
        )
        override suspend fun downloadText(fileId: String) = readMeta()
        override suspend fun downloadToFile(fileId: String, dest: File, expectedSize: Long?, onProgress: (Float) -> Unit) {
            iconDownloads++
            dest.parentFile?.mkdirs()
            dest.writeText(iconTime)
        }
    }

    private val meta = """{"project":"photo","packageName":"com.example.photo","label":"写真","builds":[
        {"file":"photo-0.2.0-release.apk","variant":"release","versionName":"0.2.0","versionCode":2}]}"""

    private fun repo(drive: DriveSource): CatalogRepository {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return CatalogRepository(context, drive, Prefs(context))
    }

    private fun load(drive: DriveSource) = runBlocking { repo(drive).loadCatalog(Variant.RELEASE).single() }

    @Test
    fun `meta_json の取得に失敗したら、無いことにせず失敗として伝える`() {
        val errors = listOf(IOException("timeout"), DriveException(503, "busy"))
        for (error in errors) {
            val thrown = runCatching { load(FakeDrive { throw error }) }.exceptionOrNull()
            assertTrue("$error が握りつぶされた", thrown is IOException)
        }
    }

    @Test
    fun `一覧の後に meta_json が消えたときと、中身が壊れているときは、ファイル名から読む`() {
        for (drive in listOf(FakeDrive { throw DriveException(404, "") }, FakeDrive { "{ 書きかけ" })) {
            val entry = load(drive)
            assertFalse(entry.hasMeta)
            assertEquals(AppStatus.Unknown, entry.status)
            assertEquals("0.2.0", entry.selected?.versionName)
        }
    }

    @Test
    fun `BOM の付いた meta_json も読める`() {
        assertEquals("写真", load(FakeDrive { "\uFEFF$meta" }).label)
    }

    @Test
    fun `差し替えられたアイコンは取り直し、同じなら取り直さない`() = runBlocking {
        val drive = FakeDrive { meta }
        val repo = repo(drive)
        suspend fun icon() = repo.downloadIcon(repo.loadCatalog(Variant.RELEASE).single())?.readText()

        icon()
        assertEquals("2026-01-01T00:00:00Z", icon())
        assertEquals(1, drive.iconDownloads)

        drive.iconTime = "2026-02-02T00:00:00Z"
        assertEquals("2026-02-02T00:00:00Z", icon())
        assertEquals(2, drive.iconDownloads)
    }
}
