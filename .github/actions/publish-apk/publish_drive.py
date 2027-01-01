#!/usr/bin/env python3
"""ビルド済みの APK を Google Drive の builds/<project>/ に置く(GitHub Actions の CD 用)。

nox-apk-manager の scripts/publish-apk.ps1 と同じ規約で置く:

    builds/<project>/<project>-<versionName>-<variant>.apk
    builds/<project>/meta.json   … package 名・版・variant・sha256・説明・版ごとの紹介文(history)
    builds/<project>/icon.png    … 任意。未インストールの行に出す

publish-apk.ps1 はフォルダの APK を全部読み直して meta.json を作るが、CI では古い APK を
ダウンロードしたくないので、Drive にある meta.json に新しい版を足して書き直す。
Drive の容量節約のため、同じ variant の古い版は meta.json から落として Drive のゴミ箱へ移す(--keep-old で残す)。
Drive へのアクセスは rclone(リモートの場所は --remote か環境変数 NOX_DRIVE_BUILDS)。
"""

from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

# builds/ 直下のフォルダ名。Drive のパスと APK のファイル名に使うので、区切り文字などは許さない
PROJECT_NAME = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]*$")


def fail(message: str) -> None:
    print(f"::error::{message}", file=sys.stderr)
    sys.exit(1)


def find_build_tool(name: str) -> str:
    """Android SDK の build-tools から一番新しいものを選ぶ(環境変数 AAPT2 / APKSIGNER で指定もできる)。"""
    if os.environ.get(name.upper()):
        return os.environ[name.upper()]
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk:
        fail(f"ANDROID_HOME が設定されていない({name} を探せない)")
    tools = sorted(
        (p for p in (Path(sdk) / "build-tools").iterdir() if (p / name).exists()),
        key=lambda p: [int(x) if x.isdigit() else 0 for x in re.split(r"[.-]", p.name)],
    )
    if not tools:
        fail(f"{name} が build-tools に無い: {sdk}")
    return str(tools[-1] / name)


def read_badging(apk: Path) -> dict:
    """APK 自身から package 名・版・既定のアプリ名を読む(引数で嘘を書けない)。"""
    out = subprocess.run(
        [find_build_tool("aapt2"), "dump", "badging", str(apk)], capture_output=True, text=True, encoding="utf-8"
    )
    if out.returncode != 0:
        fail(f"aapt2 dump badging に失敗: {apk}\n{out.stderr}")
    package = next((line for line in out.stdout.splitlines() if line.startswith("package:")), None)
    if package is None:
        fail(f"package 行が無い: {apk}")

    def attr(key: str) -> str | None:
        m = re.search(rf"\b{key}='([^']*)'", package)
        return m.group(1) if m else None

    label = re.search(r"^application-label:'([^']*)'", out.stdout, re.MULTILINE)
    return {
        "packageName": attr("name"),
        "versionCode": int(attr("versionCode") or 0),
        "versionName": attr("versionName"),
        "label": label.group(1) if label else None,
    }


def signer_sha256(apk: Path) -> str:
    """署名の証明書の SHA-256。署名されていない APK は端末に入れられないので止める。"""
    out = subprocess.run(
        [find_build_tool("apksigner"), "verify", "--print-certs", str(apk)],
        capture_output=True, text=True, encoding="utf-8",
    )
    digest = re.search(r"certificate SHA-256 digest: ([0-9a-fA-F]+)", out.stdout)
    if out.returncode != 0 or digest is None:
        fail(f"APK が署名されていない(端末に入れられない): {apk}\n{out.stderr or out.stdout}")
    return digest.group(1).lower()


def normalize_digest(value: str) -> str:
    return re.sub(r"[\s:]", "", value).lower()


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def rclone(*args: str, check: bool = True) -> subprocess.CompletedProcess:
    cmd = [os.environ.get("RCLONE", "rclone"), *args]
    result = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8")
    if check and result.returncode != 0:
        fail(f"rclone {' '.join(args)} に失敗:\n{result.stderr}")
    return result


def list_remote(remote_dir: str) -> set[str]:
    """フォルダのファイル名。まだフォルダが無ければ空。"""
    result = rclone("lsjson", "--files-only", "--no-modtime", "--no-mimetype", remote_dir, check=False)
    if result.returncode == 3:  # directory not found
        return set()
    if result.returncode != 0:
        fail(f"Drive のフォルダを読めない: {remote_dir}\n{result.stderr}")
    return {entry["Name"] for entry in json.loads(result.stdout or "[]")}


def iso(timestamp: float | None = None) -> str:
    when = dt.datetime.fromtimestamp(timestamp, dt.timezone.utc) if timestamp else dt.datetime.now(dt.timezone.utc)
    return when.isoformat()


def build_history(existing: dict | None, entry: dict, notes: str | None) -> list[dict]:
    """版ごとの紹介文。APK と別に持ち、APK が消えても落とさない(publish-apk.ps1 の Write-ProjectMeta と同じ規則)。

    既存の history を正とし、そこに無い版は各行に手で書いてあった notes から移す。
    notes があれば、置く版の紹介文として足す(同じ版があれば置き換える)。新しい順に並べる。
    """
    history: dict[int, dict] = {}
    for h in (existing or {}).get("history") or []:
        # 手で直した項目に versionCode が無い・数でないなら、版に結び付けられないので捨てる
        code = h.get("versionCode") if isinstance(h, dict) else None
        if isinstance(code, bool) or not isinstance(code, int):
            continue
        if h.get("notes") and code not in history:
            history[code] = h
    for b in (existing or {}).get("builds") or []:
        code = int(b.get("versionCode") or 0)
        if b.get("notes") and code not in history:
            history[code] = {
                "versionCode": code,
                "versionName": b.get("versionName"),
                "notes": b["notes"],
                "date": (b.get("builtAt") or "")[:10] or None,
            }
    if notes:
        history[entry["versionCode"]] = {
            "versionCode": entry["versionCode"],
            "versionName": entry["versionName"],
            "notes": notes,
            "date": dt.datetime.now(dt.timezone.utc).date().isoformat(),
        }
    return [history[code] for code in sorted(history, reverse=True)]


def build_meta(project: str, info: dict, entry: dict, existing: dict | None, remote_files: set[str],
               description: str | None, keep_old: bool = False, notes: str | None = None) -> tuple[dict, list[str]]:
    """既存の meta.json に新しいビルドを足す。Drive から消えたファイルの行は落とす(紹介文は history に残す)。

    keep_old でなければ、同じ variant の古い版も落とし、そのファイル名を 2 つめの戻り値で返す(呼び出し側が消す)。
    """
    old_builds = (existing or {}).get("builds") or []
    builds = [b for b in old_builds if b.get("file") in remote_files and b.get("file") != entry["file"]]
    stale = [] if keep_old else [
        b["file"] for b in builds
        if b.get("variant") == entry["variant"] and int(b.get("versionCode") or 0) <= entry["versionCode"]
    ]
    builds = [b for b in builds if b["file"] not in stale]
    builds.append(entry)
    builds.sort(key=lambda b: b["file"].lower())

    known = {b["file"] for b in builds} | set(stale)
    for name in sorted(remote_files):
        if name.lower().endswith(".apk") and name not in known:
            # manager はファイル名から版を推定して一覧に出すので、ここでは載せないだけにする
            print(f"::warning::meta.json に無い APK は載せない(ファイル名から推定される): {name}")

    return {
        "schema": 1,
        "project": project,
        "packageName": info["packageName"],
        "label": info["label"] or (existing or {}).get("label"),
        "description": description if description else (existing or {}).get("description") or "",
        "builds": builds,
        "history": build_history(existing, entry, notes),
        "updatedAt": iso(),
    }, stale


def existing_file(value: str | None, what: str) -> Path | None:
    if not value:
        return None
    path = Path(value)
    if not path.is_file():
        fail(f"{what}が無い: {path}")
    return path


def summary(lines: list[str]) -> None:
    path = os.environ.get("GITHUB_STEP_SUMMARY")
    if path:
        with open(path, "a", encoding="utf-8") as f:
            f.write("\n".join(lines) + "\n")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--project", required=True, help="builds/ 直下のフォルダ名。APK のファイル名にも使う")
    parser.add_argument("--apk", required=True, help="置く APK")
    parser.add_argument("--variant", default="release", choices=["release", "debug"])
    parser.add_argument("--description-file", help="meta.json の description にする文章(UTF-8)。省くと Drive の説明を残す")
    parser.add_argument("--notes-file", help="この版で変わること(利用者向けの短い文、UTF-8)。meta.json の history に版ごとに残る")
    parser.add_argument("--icon", help="一覧に出すアイコンの PNG")
    parser.add_argument("--expect-cert", help="署名の証明書の SHA-256。APK の署名がこれと違えば置かない")
    parser.add_argument("--remote", default=os.environ.get("NOX_DRIVE_BUILDS", "gdrive:builds"),
                        help="rclone で見た builds/ の場所(既定: gdrive:builds)")
    parser.add_argument("--force", action="store_true", help="同じ versionCode の版が Drive にあっても置き直す")
    parser.add_argument("--keep-old", action="store_true", help="同じ variant の古い版を消さずに残す")
    parser.add_argument("--dry-run", action="store_true", help="meta.json を表示するだけで Drive には書かない")
    args = parser.parse_args()

    project = args.project
    if not PROJECT_NAME.match(project):
        fail(f"--project に使えない名前(英数字と . _ - だけ): {project}")
    apk = Path(args.apk)
    if not apk.is_file():
        fail(f"APK が無い(ビルドの出力先を確かめる): {apk}")
    description_file = existing_file(args.description_file, "説明文のファイル")
    notes_file = existing_file(args.notes_file, "紹介文のファイル")
    icon = existing_file(args.icon, "アイコン")

    info = read_badging(apk)
    if not info["packageName"] or not info["versionName"] or re.search(r"[\\/]", info["versionName"]):
        fail(f"APK の package 名か versionName が読めない(ファイル名にできない): {info}")
    signer = signer_sha256(apk)
    if args.expect_cert and normalize_digest(args.expect_cert) != signer:
        fail(f"APK の署名が違う(端末の版に上書きできない): APK {signer} / 期待 {normalize_digest(args.expect_cert)}")

    dest_name = f"{project}-{info['versionName']}-{args.variant}.apk"
    remote_dir = f"{args.remote.rstrip('/')}/{project}"
    remote_files = list_remote(remote_dir)

    existing = None
    if "meta.json" in remote_files:
        # Windows で手直しした BOM は落とす。空のファイルは無いものとして扱う
        text = rclone("cat", f"{remote_dir}/meta.json").stdout.lstrip("\ufeff")
        if text.strip():
            try:
                existing = json.loads(text)
            except json.JSONDecodeError as e:
                # 作り直すと、APK から作り直せない history(版ごとの紹介文)と説明が消える。置く前に止める
                fail(f"Drive の meta.json が JSON として読めないので置かない(作り直すと版ごとの紹介文と説明が消える)。"
                     f"手で直してから置き直す: {remote_dir}/meta.json ({e})")

    if existing and existing.get("packageName") not in (None, info["packageName"]):
        fail(f"同じフォルダに別 package の APK は置けない: {existing.get('packageName')} / {info['packageName']}")

    published = [
        b for b in (existing or {}).get("builds") or []
        if b.get("variant") == args.variant and b.get("file") in remote_files
        and int(b.get("versionCode") or 0) >= info["versionCode"]
    ]
    if published and not args.force:
        latest = max(published, key=lambda b: int(b.get("versionCode") or 0))
        message = (f"{project} {info['versionName']}(versionCode {info['versionCode']})は置かない: "
                   f"Drive に versionCode {latest['versionCode']} の {latest['file']} がある。"
                   "配布するときは versionCode を上げる")
        print(message)
        summary([f"### {project}: 置かなかった", "", message])
        return 0

    entry = {
        "file": dest_name,
        "variant": args.variant,
        "versionName": info["versionName"],
        "versionCode": info["versionCode"],
        "size": apk.stat().st_size,
        "sha256": sha256(apk),
        "builtAt": iso(apk.stat().st_mtime),
    }
    # Windows で書いたファイルの BOM は落とす
    description = description_file.read_text(encoding="utf-8-sig").strip() if description_file else None
    notes = (notes_file.read_text(encoding="utf-8-sig").strip() or None) if notes_file else None
    meta, stale = build_meta(project, info, entry, existing, remote_files | {dest_name}, description, args.keep_old, notes)
    # 説明は版をまたいで残るので、版の話を書くと更新のたびに古びて、一覧に別の版の番号が出続ける
    if re.search(r"(?<![\d.])\d+\.\d+(\.\d+)?\s*[::]", meta["description"]):
        print(f"::warning::説明に版の番号がある。何のアプリかを書き、この版で変わることは notes-file に書く: {meta['description']}")
    meta_text = json.dumps(meta, ensure_ascii=False, indent=2) + "\n"

    if args.dry_run:
        print(meta_text)
        for name in stale:
            print(f"would remove: {remote_dir}/{name}")
        return 0

    # APK を先に置く(meta.json が無いファイルを指さないように)
    rclone("copyto", str(apk), f"{remote_dir}/{dest_name}")
    with tempfile.TemporaryDirectory() as tmp:
        meta_path = Path(tmp) / "meta.json"
        meta_path.write_text(meta_text, encoding="utf-8")  # BOM 無し(manager は BOM があると読めない)
        rclone("copyto", str(meta_path), f"{remote_dir}/meta.json")
    if icon:
        rclone("copyto", "--checksum", str(icon), f"{remote_dir}/icon.png")
    # meta.json が指さなくなってから消す。Drive ではゴミ箱に入る(rclone の drive は既定で use_trash)
    removed, failed = [], []
    for name in stale:
        if rclone("deletefile", f"{remote_dir}/{name}", check=False).returncode == 0:
            removed.append(name)
            print(f"removed: {remote_dir}/{name}")
        else:
            failed.append(name)
            # meta.json からは外れたので、次の回でも自動では消えない。手で消すか PC の prune-apks.ps1 で片付ける
            print(f"::warning::古い版を消せなかった(meta.json には載せていない。手で消す): {remote_dir}/{name}")

    print(f"placed: {remote_dir}/{dest_name} ({info['packageName']} v{info['versionName']} code {info['versionCode']})")
    summary([
        f"### {project}: {info['versionName']}(versionCode {info['versionCode']})を置いた",
        "",
        f"- `{remote_dir}/{dest_name}`({entry['size'] / 1_000_000:.1f} MB)",
        f"- sha256 `{entry['sha256']}`",
        (f"- 古い版 {len(removed)} 件をゴミ箱へ移した" if stale else "- 古い版は無かった")
        + (f"(消せなかった {len(failed)} 件: {', '.join(failed)})" if failed else ""),
        f"- 署名 SHA-256 `{signer}`",
        "- nox-apk-manager を開くと更新として出る",
    ])
    return 0


if __name__ == "__main__":
    sys.exit(main())
