# テスト方針と一覧 — nox-apk-manager

対象コミット `b81ace1` / 生成 2026-12-31
この文書は **テストコードから機械的に生成** している。手で数えた値は 1 つも無い。

## この文書の使い方

**何が保証されているかの正本**。「テストが通った」を判断するときは、ここに書かれた
層・件数・下限と、実際の CI 結果を突き合わせる。

判断の材料はこの 3 つで、順に強い。

| 材料 | 取り方 | 何が分かる |
|---|---|---|
| 結果 XML の `tests=` | `app/build/test-results/` と `app/build/outputs/androidTest-results/` | **実際に何件走ったか**。唯一の証明 |
| CI の結論 | `gh run list -R noxitro/nox-apk-manager --limit 1` | 直近の push が緑か赤か |
| この文書 | 本ファイル | 走ったものが何を守っているはずか |

**`BUILD SUCCESSFUL` を根拠にしてはいけない。** `connectedAndroidTest` も
`testDebugUnitTest` も、**テストが 0 件でも成功で返る**。ランナークラスの指定漏れや
フィルタの書き間違いで 1 件も走らなくても緑になる。実際に兄弟プロジェクトで
「計装テストが 1 件も走らずに緑」が起きている(`docs/IMPLEMENTATION.md`)。
CI は `.github/scripts/check-test-results.py` で結果 XML の `tests=` を数え、
下限を下回れば落とす。**緑ではなく件数を見ること。**

この文書自体がコードとずれていないかは CI が毎回検査する
(`.github/scripts/verify-testing-doc.py`)。テストを増減したらこの文書も更新する。
更新は生成なので手書きしない。

## 層の分担

| 層 | 走る場所 | 何を守るか | 見ないもの |
|---|---|---|---|
| 単体テスト (JVM) | ランナー上、端末不要。1〜3 分 | 解析と計算。HTML パーサ、URL 組み立て、絞り込み、集計 | 画面の描画、DB の実体、DI の組み立て |
| 計装テスト (エミュレータ) | Android 上。6〜18 分 | Room の実体とマイグレーション、Compose の描画と操作、経路の引数 | 実サイトの応答(既定で除外) |
| 起動スモーク | 計装テストの後 | **入れて開いて落ちないこと**。DI の組み立て、初回マイグレーション、権限要求 | 機能の正しさ |

起動スモークを別に持つのは、**計装テストが全部緑でも起動時に落ちる不具合が素通りする**
ため。テストは自分が名指しした物しか守らない。

## 単体テスト(80 件)

| 領域 | 何を守るか | テストクラス | 件数 |
|---|---|---|---|
| `ui` | ホームの行と「更新あり」の板(Robolectric で JVM 上に描く)。失敗した行に次の一手(アンインストール / 再試行)が出ること、自分自身が「全て更新」に含まれないことが件数とボタンで分かること。接続方法の画面の「今の状態」。分からないもの(共有の可否など)を未と決めつけず、違う手順に誘導しないこと。更新のある行に説明の代わりに紹介文が出て(ほかの件数は本文と別の行で、長い文でも切れない)、詳細では「この更新で変わること」と「これまでの更新」(5 件まで、残りは開く)に分かれること。端末の方が新しいアプリを最新版と一致した数に入れないこと。一括更新の最中は詳細からも入れられないこと | `UpdateBoardTest`<br>`ChangeNotesScreenTest`<br>`SetupStatusTest`<br>`JobStateTest` | 28 |
| `auth` | Drive の認証と鍵の取り込み。サービスアカウントの JWT の署名と中身、送られた・選ばれた鍵の検査(文字コード、OAuth クライアント JSON との取り違え)と、弾いた理由が出ること | `PushedKeyTest`<br>`ServiceAccountAuthTest` | 15 |
| `model` | 配布ファイル名の解釈と版の比較。`<名前>-<版>-<debug|release>.apk` の規約から外れた名前を弾き、versionCode があればそれを、無ければ版名を数値で比べる。版ごとの紹介文(meta.json の history と各行の notes)を集め、更新で入る分(入っている版より新しく入れる版まで、同じ文はまとめる)と、これまでの分(入っている版まで。まだ入れられない版は出さない)に分ける。書き損じの項目は 1 件ずつ捨て、meta.json の残りは読めること | `ChangeNotesTest`<br>`CatalogTest` | 14 |
| `install` | インストールの頼み方と、結果の読み取り。確認画面を省いた更新を断る端末(Xiaomi の MIUI / HyperOS など)では確認画面を出して入れ、利用者が取り消したときはやり直さないこと。OS が中止を返したとき、理由を捨てずに次の一手(確認画面で取り消した / セッションの破棄 / 端末の保護機能 など)が分かる文にし、知らない理由も OS の文のまま出すこと。並行して入れても、確認画面の要求を別の行と取り違えないこと | `AbortReasonTest`<br>`ApkInstallerTest`<br>`InstallEventsTest` | 12 |
| `drive` | Drive のエラーの見分け。Drive API が無効な 403 を「builds/ が未共有」と取り違えないこと。混雑の失敗は待ってやり直し、認証の失敗は 1 回だけトークンを取り直すこと。ダウンロードを途中で中止できること | `DriveApiTest`<br>`DriveExceptionTest` | 7 |
| `data` | 配布フォルダの読み取り。meta.json の取得に失敗したら「無い」と見なさず失敗として伝え、消えた・壊れているときだけファイル名から読むこと。差し替えられたアイコンを取り直すこと | `CatalogRepositoryTest` | 4 |

## 計装テスト(0 件)

CI では起動スモークだけを走らせる。

(このリポジトリにはまだ計装テストが無い)

## CI が何をいつ走らせるか

`.github/workflows/ci.yml`。

| ジョブ | 契機 | 内容 | 下限件数 |
|---|---|---|---|
| 単体テストとビルド | **push のたび**(全ブランチ)・PR・手動 | `testDebugUnitTest` と `assembleDebug` | 17 |
| 起動スモーク | **main への push**・PR・手動 | 起動スモーク | — |

計装テストを push のたびに走らせないのは、private リポジトリでは実行時間が課金対象で、
エミュレータのジョブが 6〜18 分かかるため。手元の作業ブランチでは単体テストだけが走る。
**任意のタイミングで全部走らせたいときは Actions タブの Run workflow から手動実行する。**

下限件数は実測の約 7 割。数件の増減で赤くせず、「0 件で緑」だけを確実に捕まえる値。

## 成功の判定

次が全部成立したときだけ「問題なし」と言える。1 つでも欠けたら言えない。

1. 単体テストの実行件数が 17 件以上で、失敗もエラーも 0
2. (計装テストは未整備)
3. 起動スモークで logcat に `FATAL EXCEPTION` が無く、プロセスが生きている
4. この文書とコードがずれていない(`verify-testing-doc.py` が緑)

件数は Actions のサマリに出る。失敗したテスト名も一覧で出る。

## 分かっていない範囲

- **実サイトの応答は CI で見ていない。** 構造が変わればパーサのテストは緑のまま実機で壊れる。
  fixture は取り直しが要る。
- **エミュレータ 1 機種でしか見ていない**(API 34 / pixel_6)。画面サイズや API レベルの差は未検証。
- **性能と実機固有の挙動は見ていない。** ジェスチャー、リフレッシュレート、メーカー独自の制約。

<!-- ここから下は機械可読。verify-testing-doc.py が読む。手で書き換えない。 -->
```json
{
  "schema": 1,
  "repo": "nox-apk-manager",
  "generatedAt": "2026-12-31",
  "commit": "b81ace1",
  "unit": {
    "total": 80,
    "classes": {
      "auth/PushedKeyTest": 8,
      "auth/ServiceAccountAuthTest": 7,
      "data/CatalogRepositoryTest": 4,
      "drive/DriveApiTest": 5,
      "drive/DriveExceptionTest": 2,
      "install/AbortReasonTest": 6,
      "install/ApkInstallerTest": 5,
      "install/InstallEventsTest": 1,
      "model/CatalogTest": 6,
      "model/ChangeNotesTest": 8,
      "ui/ChangeNotesScreenTest": 8,
      "ui/JobStateTest": 5,
      "ui/SetupStatusTest": 6,
      "ui/UpdateBoardTest": 9
    }
  },
  "instrumented": {
    "total": 0,
    "liveExcludedFromCi": 0,
    "runInCi": 0,
    "classes": {}
  },
  "ciFloors": {
    "unit": 17,
    "instrumented": null
  }
}
```
