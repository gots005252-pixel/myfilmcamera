# myfilmcamera

キヤノンのコンデジのように操作できる Android カメラ（Pixel 9a 向け）。

絵作りは「ピクチャースタイル」で選ぶ。推奨（初期値）はスタンダード。フィルム調のプリセットも残してある。
どの絵作りも、窓の中を単調で滑らかなトーンカーブ1本で描き、スマホ標準のローカルトーンマッピングは使わない。

仕様書：[フィルム調カメラアプリ 仕様書](https://claude.ai/artifact/SocjfLzTqozpCrNg2pBkH8)

## 現在の段階：0.7.0

| 項目 | 内容 |
| --- | --- |
| 絵作り | スタンダード（推奨）／ポートレート／風景／ビビッド／ノーマルモノクロ／ハードモノクロ／ソフトネガ／スタンダードネガ／プリント。プレビュー・写真・動画で同じ式。白点・黒点は場面に合わせて狭める：ネガ系は画面の5%（白・黒それぞれ）まで白飛び・黒つぶれを許してダイナミックレンジを絞り、黒を浮かせ白を抑える。それ以外は0.5%だけはみ出させ、白と黒をはっきり出す |
| 撮影モード | P／Tv（絞り固定のためAvなし）／動画、▶再生ボタン。ISO AUTO・固定、シャッター速度1/3段 |
| 動画 | FHD（1920×1080）24p・30p、H.264 20Mbps＋AAC。画面と同じ絵作りで記録。露出は P＋露出補正 |
| 露出 | アプリ側の測光（評価／中央重点／スポット）で明るさを決める。Mは露出メーター表示 |
| ノイズ処理 | ISPのノイズリダクションは切る（切れない端末では最小） |
| WB | オート／晴天／日陰／くもり／電球／蛍光灯 |
| AF | コンティニュアス、タッチAF（長押しで解除）、半押しでAF・AEロック |
| ドライブ | 1枚／セルフタイマー2秒・10秒 |
| 縦横比 | 3:2／4:3／16:9／1:1（動画は16:9） |
| 保存 | 写真は `DCIM/MyFilmCamera` にJPEG（XMPに設定を記録）、動画は `Movies/MyFilmCamera` にMP4 |
| 画面 | 左は映像だけ。右に操作部：右上に露出表示、その下に設定の状態、モード・シャッター・ホイール、DISP・✱・MENU |
| ダイヤル・キー | P：ダイヤル・音量キーとも露出補正。Tv：ダイヤル・音量キーともシャッター速度。露出補正は右上のゲージをタッチ・ドラッグ（±3段、1/3段刻み）。FUNC中はどちらも値 |
| MENU | 動画（コマ数・画質20/40Mbps・H.264/H.265）、音声（録音・マイク 自動/内蔵/外部・処理なし）、タイムコード（時刻/レックラン・ネットワーク時刻に同期）、写真・動画の閲覧と編集 |
| 手ぶれ補正 | 光学（レンズ）は常にオン。動画は電子補正（PREVIEW_STABILIZATION、16:9のプレビューで受ける）を重ねられる |
| 画素数 | 写真は標準でセンサー全面のYUV最大サイズ。端末が高画素出力を出していればMENUで選べる。MENUの「カメラの情報」に実機の値 |
| 水準器・測光 | DISPの詳細で電子水準器。タッチAFの位置で測光（AF枠と連動） |
| ズーム | シャッター下のW/Tレバー（押している間ズーム）、プレビューのピンチ。CONTROL_ZOOM_RATIO |
| Bluetooth同期 | 1台を親機（発信）、ほかを子機（受信）に。子機は親機の時計に合わせ、つながっている間30秒ごとに合わせ直す（BLE GATT、往復の短い回の中点で計算） |
| タイムコード | MP4にtmcdトラックを書き足す（ffmpeg の -timecode と同じ形）。DaVinci Resolve・Premiere などで読める |
| 閲覧・編集 | 一覧・拡大・再生・共有・削除。写真：明るさ・コントラスト・彩度・白黒・回転・切り抜き。動画：再圧縮なしの切り出し（タイムコードも引き継ぐ）。どちらも新しいファイルとして保存 |

未実装：顔・瞳検出、RAW経路、10bit HEIF、粒状、ハイライト／シャドウ／コントラストの個別調整。

## ビルド

1. Android Studio で、このリポジトリのフォルダを開く（Gradle の同期が自動で走る）
2. Pixel 9a を USB デバッグで接続し、Run

| 使用バージョン | |
| --- | --- |
| Gradle | 8.14.3（wrapper 同梱） |
| Android Gradle Plugin | 8.11.1 |
| Kotlin | 2.2.0 |
| compileSdk / targetSdk / minSdk | 36 / 36 / 33 |
| JDK | 17 |

GitHub Actions が push のたびにリリース版（R8で縮小、デバッグ鍵で署名）をビルドし、APK を「最新デバッグ版」リリースに置く。
Android Studio がプラグインやライブラリの更新を提案した場合は、受け入れて構わない。

単体テスト（トーンカーブの単調性・18%グレーの出力）：`./gradlew test`

## 検証のしかた（仕様書「開発フェーズと検証方法」）

- **カーブ**：グレースケールチャートを撮り、各段の出力値を `ToneCurve.outputEncoded()` の計算値と比べる
- **階調**：晴れた空や白壁を撮り、画像編集ソフトでレベル補正を極端にかけてバンディングを探す
- **比較**：Pixel 標準カメラと同じ場面を撮り、ハイライトの粘りと暗部の浮きを見比べる
- **速度**：保存後に画面右上へ出る処理時間（目標 1.5 秒以内）

## 仕組みのメモ

**ヘッドルーム**：YUVは8bitで、ISPの出力は線形で1.0（18%グレーの約+2.5EV）を超えられない。
そこでISPの露出補正を「ユーザー補正 − 1EV」にして暗めに撮り、アプリ側で2倍のゲインをかけて戻す。
これで白点 H（+3EV前後）までの情報が残る。量は `CameraController.headroomEv`。

**ISPのトーン**：アプリ側で正確に線形へ戻せるよう、ISPのトーンを既知の曲線に固定する。
`PRESET_CURVE(sRGB)` → `CONTRAST_CURVE`（sRGB相当を自作）→ `GAMMA_VALUE(2.2)` の順に、使えるものを選ぶ（`IspConfig`）。

**動画**：プレビューで仕上げた絵を、同じGLコンテキストで MediaRecorder の入力サーフェスにも描く。
4:3 の映像の上下を切り落として 16:9 にする。録画中もカメラのセッションは組み替えない。

**同じ式を2か所に書いている**：プレビューは `render/Shaders.kt`（GLSL）、撮影は `process/YuvToneProcessor.kt`（Kotlin）。
片方を変えたら必ず両方を揃えること。フェーズ3でRAW経路をGPUに移す際に一本化する。

## ファイル構成

```
app/src/main/java/com/myfilmcamera/
  MainActivity.kt            画面・権限・音量キー・ライフサイクル
  camera/CameraController.kt Camera2の制御、AF→撮影→処理→保存
  camera/IspConfig.kt        ISPのトーン・NR・シャープの選択、露出の割り振り
  tone/ToneParams.kt         プリセット
  tone/ToneCurve.kt          トーンカーブ（単調3次エルミート）
  tone/Transfer.kt           sRGB・ガンマ2.2の変換
  render/PreviewRenderer.kt  GLSurfaceView のレンダラー（動画の録画先にも描く）
  record/VideoRecorder.kt    動画の書き出し（MediaRecorder）、外部マイク
  record/Mp4Timecode.kt      MP4へのタイムコードトラックの書き足し・読み出し
  record/Timecode.kt         タイムコードの計算、SNTPでの時刻合わせ
  record/BleTimecodeSync.kt  Bluetooth（BLE）での親機・子機の時刻合わせ
  gallery/                   写真・動画の一覧、写真の編集、動画の切り出し
  render/Shaders.kt          プレビュー用シェーダ
  process/YuvToneProcessor.kt 撮影画像のトーン処理（CPU）
  save/PhotoSaver.kt         MediaStore保存、EXIF・XMP
  ui/CameraScreen.kt         撮影画面
  ui/MenuScreen.kt           MENU画面
  ui/GalleryScreen.kt        閲覧・編集画面
```
