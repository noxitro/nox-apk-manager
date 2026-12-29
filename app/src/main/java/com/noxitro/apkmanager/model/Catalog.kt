package com.noxitro.apkmanager.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** ビルドの種別。ファイル名の末尾 `-debug.apk` / `-release.apk` に対応する。 */
enum class Variant(val fileSuffix: String) {
    DEBUG("debug"),
    RELEASE("release");

    companion object {
        fun fromSuffix(s: String): Variant? = entries.firstOrNull { it.fileSuffix == s }
    }
}

/**
 * Drive の builds/<project>/meta.json。PC 側の scripts/publish-apk.ps1 か、CI の .github/actions/publish-apk が書く。
 * 無いフォルダもあり得る(古い配布)ので、無ければファイル名からの推定にフォールバックする。
 */
@Serializable
data class ProjectMeta(
    val schema: Int = 1,
    val project: String,
    val packageName: String,
    val label: String? = null,
    val description: String = "",
    val builds: List<BuildMeta> = emptyList(),
    /**
     * 版ごとの「この版で変わること」。APK と別に持つので、古い APK を消しても残る。
     * 置くときに `publish-apk.ps1 -Notes`(CI は `notes-file`)で足す。新しい順とは限らない。
     * 手で直されることもあるので型を決めずに受け、`collectChanges` で 1 件ずつ読む
     * (1 件の書き損じで meta.json ごと読めなくなり、行から package 名や版が消えるのを避ける)。
     */
    val history: JsonElement? = null,
    val updatedAt: String? = null,
)

@Serializable
data class BuildMeta(
    val file: String,
    val variant: String,
    val versionName: String,
    val versionCode: Long,
    val size: Long = 0,
    val sha256: String? = null,
    val builtAt: String? = null,
    /**
     * `history` ができる前に、行へ手で足していた紹介文。`history` に同じ版があればそちらを使う。
     * 文字列以外が書いてあっても meta.json ごと落とさないよう、型を決めずに受ける。文字列は [notesText]。
     */
    val notes: JsonElement? = null,
) {
    val notesText: String? get() = notes.textOrNull()
}

private val metaJson = Json { ignoreUnknownKeys = true }

/** meta.json の中身を読む。手で直して付いた BOM は落とす。JSON として読めなければ null。 */
fun parseProjectMeta(text: String): ProjectMeta? = try {
    metaJson.decodeFromString<ProjectMeta>(text.trimStart('\uFEFF'))
} catch (e: IllegalArgumentException) {
    // SerializationException もこの型
    null
}

/** JSON の文字列ならその中身。数値・null・配列などは null。 */
private fun JsonElement?.textOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

/** 1 つの版の紹介文。利用者向けの短い文。 */
data class ChangeNote(
    val versionCode: Long,
    val versionName: String,
    val notes: String,
    val date: String? = null,
)

/**
 * meta.json から紹介文を集め、新しい版から並べる。
 * `history` を正とし、そこに無い版だけ各行の `notes` で補う。空の文は落とす。
 */
fun collectChanges(meta: ProjectMeta): List<ChangeNote> {
    val byCode = LinkedHashMap<Long, ChangeNote>()
    (meta.history as? JsonArray).orEmpty().forEach { item ->
        readChangeNote(item)?.let { byCode.putIfAbsent(it.versionCode, it) }
    }
    meta.builds.forEach { b ->
        val text = b.notesText
        if (!text.isNullOrBlank()) {
            byCode.putIfAbsent(b.versionCode, ChangeNote(b.versionCode, b.versionName, text, b.builtAt?.take(10)))
        }
    }
    return byCode.values.map { it.copy(notes = it.notes.trim()) }.sortedByDescending { it.versionCode }
}

/** `history` の 1 件。versionCode か空でない文が無ければ捨てる。版名が無ければ code で代える。 */
private fun readChangeNote(item: JsonElement): ChangeNote? {
    val o = item as? JsonObject ?: return null
    val code = (o["versionCode"] as? JsonPrimitive)?.longOrNull ?: return null
    val text = o["notes"].textOrNull()?.takeIf { it.isNotBlank() } ?: return null
    val name = o["versionName"].textOrNull()?.takeIf { it.isNotBlank() } ?: "code $code"
    return ChangeNote(code, name, text, o["date"].textOrNull())
}

/**
 * 更新すると入る版の紹介文(入っている版より新しく、入れる版まで)。新しい順。
 * 同じ文が続く版(直しだけの版に前の文を写したもの)は、一番新しい版の 1 つにまとめる。
 * 更新が無い行では空。
 */
fun AppEntry.pendingChanges(): List<ChangeNote> {
    val s = status as? AppStatus.UpdateAvailable ?: return emptyList()
    // meta.json の行に無い APK は versionCode が分からず、どの版までが入るか決められないので出さない
    val upper = s.latest.versionCode ?: return emptyList()
    return changes
        .filter { it.versionCode > s.installed.versionCode && it.versionCode <= upper }
        .distinctBy { it.notes }
}

/**
 * 「これまでの更新」: 入っている版まで(入っていなければ入れる版まで)の紹介文。新しい順。
 * それより新しい版(別の variant にだけある版、APK を消した版)は、まだ入れられないので出さない。
 * 更新で入る分と同じ文の版は除き、同じ文は一番新しい版の 1 つにまとめる。
 * 上限が分からない(入っておらず、入れる版の versionCode も無い)ときは全部出す。
 */
fun AppEntry.pastChanges(): List<ChangeNote> {
    val upper: Long? = when (val s = status) {
        is AppStatus.UpdateAvailable -> s.installed.versionCode
        is AppStatus.UpToDate -> s.installed.versionCode
        is AppStatus.LocalNewer -> s.installed.versionCode
        AppStatus.NotInstalled, AppStatus.Unknown -> selected?.versionCode
    }
    val pendingTexts = pendingChanges().mapTo(HashSet()) { it.notes }
    return changes
        .filter { (upper == null || it.versionCode <= upper) && it.notes !in pendingTexts }
        .distinctBy { it.notes }
}

/** Drive 上の 1 つの APK。meta.json 由来なら versionCode が入る。 */
data class ApkBuild(
    val driveFileId: String,
    val fileName: String,
    val variant: Variant,
    val versionName: String,
    /** meta.json が無いと分からない。無ければ versionName の比較にフォールバックする。 */
    val versionCode: Long?,
    val sizeBytes: Long,
    val sha256: String?,
    val modifiedTime: String?,
)

/** 端末に入っている側の情報。 */
data class InstalledInfo(
    val packageName: String,
    val versionName: String?,
    val versionCode: Long,
)

sealed interface AppStatus {
    /** 端末に無い。 */
    data object NotInstalled : AppStatus

    /** Drive の方が新しい。 */
    data class UpdateAvailable(val installed: InstalledInfo, val latest: ApkBuild) : AppStatus

    /** 同じ版。 */
    data class UpToDate(val installed: InstalledInfo) : AppStatus

    /** 端末の方が新しい(手元で直接入れた等)。 */
    data class LocalNewer(val installed: InstalledInfo, val latest: ApkBuild) : AppStatus

    /** package 名が分からず端末と突き合わせられない(meta.json 無し・未ダウンロード)。 */
    data object Unknown : AppStatus
}

/** 一覧の 1 行。 */
data class AppEntry(
    /** builds/ 直下のフォルダ名。 */
    val project: String,
    val folderId: String,
    val packageName: String?,
    val label: String,
    val description: String,
    val builds: List<ApkBuild>,
    /** 表示・インストール対象に選んだビルド(設定の variant 優先度で決める)。 */
    val selected: ApkBuild?,
    val status: AppStatus,
    val hasMeta: Boolean,
    val iconFileId: String?,
    /** icon.png の更新時刻。差し替えられたら取り直すために見る。 */
    val iconModifiedTime: String? = null,
    /**
     * この行がマネージャ自身か。自己更新は OS がプロセスを落とすので、
     * 一括更新には混ぜず、行から明示的に実行させる。
     */
    val isSelf: Boolean = false,
    /** 版ごとの紹介文。新しい順(`collectChanges`)。 */
    val changes: List<ChangeNote> = emptyList(),
) {
    val isUpdateAvailable: Boolean get() = status is AppStatus.UpdateAvailable
    val isInstalled: Boolean get() = status !is AppStatus.NotInstalled && status !is AppStatus.Unknown
}

/**
 * `<name>-<version>-<debug|release>.apk` を分解する。
 * version は「最初に数字で始まるトークン」から variant の手前まで(`0.1.0-phase0` のような版を許す)。
 * 規約外なら null。
 */
fun parseApkFileName(fileName: String): ParsedApkName? {
    if (!fileName.endsWith(".apk", ignoreCase = true)) return null
    val stem = fileName.dropLast(4)
    val tokens = stem.split('-')
    if (tokens.size < 3) return null
    val variant = Variant.fromSuffix(tokens.last().lowercase()) ?: return null
    val body = tokens.dropLast(1)
    val versionStart = body.indexOfFirst { it.firstOrNull()?.isDigit() == true }
    if (versionStart <= 0) return null
    return ParsedApkName(
        name = body.subList(0, versionStart).joinToString("-"),
        versionName = body.subList(versionStart, body.size).joinToString("-"),
        variant = variant,
    )
}

data class ParsedApkName(val name: String, val versionName: String, val variant: Variant)

/**
 * versionName の比較。数値トークンは数値で、それ以外は文字列で比べる。
 * `0.1.0` < `0.2` < `0.10.0`、`0.1.0-phase0` < `0.1.0`(サフィックス付きは先行版扱い)。
 */
fun compareVersionNames(a: String, b: String): Int {
    fun split(v: String): Pair<List<Int>, String> {
        val main = v.substringBefore('-').substringBefore('+')
        val suffix = v.drop(main.length)
        val nums = main.split('.').map { it.toIntOrNull() ?: 0 }
        return nums to suffix
    }
    val (na, sa) = split(a)
    val (nb, sb) = split(b)
    val len = maxOf(na.size, nb.size)
    for (i in 0 until len) {
        val x = na.getOrElse(i) { 0 }
        val y = nb.getOrElse(i) { 0 }
        if (x != y) return x.compareTo(y)
    }
    // 同じ数字列なら、サフィックス無しが新しい
    return when {
        sa.isEmpty() && sb.isEmpty() -> 0
        sa.isEmpty() -> 1
        sb.isEmpty() -> -1
        else -> sa.compareTo(sb)
    }
}

/** 2 つのビルドのどちらが新しいか。versionCode が両方あればそれを優先する。 */
fun compareBuilds(a: ApkBuild, b: ApkBuild): Int {
    if (a.versionCode != null && b.versionCode != null && a.versionCode != b.versionCode) {
        return a.versionCode.compareTo(b.versionCode)
    }
    return compareVersionNames(a.versionName, b.versionName)
}
