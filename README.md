# myfilmcamera

オリジナル設定のフィルム調カメラ（Android / Pixel 9a 向け）。

ハイライトを肩でなだらかに寝かせ、シャドウの黒を少し浮かせ、不要なダイナミックレンジは切り捨てて、
窓の中を単調で滑らかなトーンカーブ1本で描く。スマホ標準のローカルトーンマッピングは使わない。

仕様書：[フィルム調カメラアプリ 仕様書](https://claude.ai/artifact/SocjfLzTqozpCrNg2pBkH8)

## 現在の段階：フェーズ1

| 項目 | 内容 |
| --- | --- |
| プレビュー | Camera2 → SurfaceTexture → GLSLでトーン処理（撮影と同じ式） |
| 撮影 | YUV_420_888（最大4:3）→ CPUでトーン処理 → JPEG（8bit・ディザ済み） |
| トーン | プリセット4種（ソフトネガ／スタンダードネガ／プリント／モノクロ） |
| 露出 | P（AE）＋露出補正 ±3EV（1/3段） |
| 保存 | `DCIM/MyFilmCamera`。EXIF＋XMPにトーン設定を記録 |
| 機能確認 | 実機のトーンマップ・RAW・10bit・顔検出・AE領域数などを一覧表示（コピー可） |
| 操作 | 画面のシャッター、または音量下キー |

フェーズ2以降（FUNCメニュー・ホイール・半押し、顔・瞳検出、RAW経路、10bit HEIF、粒状）は未実装。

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

このコードはビルド環境のない場所で書いたため、まだ一度もコンパイルしていない。
同期やビルドでエラーが出たら、メッセージをそのまま貼ってもらえれば直す。
Android Studio がプラグインやライブラリの更新を提案した場合は、受け入れて構わない。

単体テスト（トーンカーブの単調性・18%グレーの出力）：`./gradlew test`

## 最初に確かめること

1. 起動して右下の「機能確認」→「コピー」。結果を貼ってもらえれば、YUV中心で進めるかRAW中心にするかを決める
2. 一覧の「→ 本アプリの選択」に「（トーンは近似）」と出ていたら、ISPのトーンを既知の曲線に固定できていない。その場合はプレビューと撮影の階調が仕様どおりにならない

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

**同じ式を2か所に書いている**：プレビューは `render/Shaders.kt`（GLSL）、撮影は `process/YuvToneProcessor.kt`（Kotlin）。
片方を変えたら必ず両方を揃えること。フェーズ3でRAW経路をGPUに移す際に一本化する。

## ファイル構成

```
app/src/main/java/com/myfilmcamera/
  MainActivity.kt            画面・権限・音量キー・ライフサイクル
  camera/CameraController.kt Camera2の制御、AF→撮影→処理→保存
  camera/IspConfig.kt        ISPのトーン・NR・シャープの選択、露出の割り振り
  camera/CapabilityReport.kt 実機の対応状況の一覧
  tone/ToneParams.kt         プリセット
  tone/ToneCurve.kt          トーンカーブ（単調3次エルミート）
  tone/Transfer.kt           sRGB・ガンマ2.2の変換
  render/PreviewRenderer.kt  GLSurfaceView のレンダラー
  render/Shaders.kt          プレビュー用シェーダ
  process/YuvToneProcessor.kt 撮影画像のトーン処理（CPU）
  save/PhotoSaver.kt         MediaStore保存、EXIF・XMP
  ui/CameraScreen.kt         撮影画面
  ui/CapabilityScreen.kt     機能確認画面
```
