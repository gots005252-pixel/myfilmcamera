# myfilmcamera

キヤノンのコンデジのように操作できる Android カメラ（Pixel 9a 向け）。

絵作りは「ピクチャースタイル」で選ぶ。推奨（初期値）はスタンダード。フィルム調のプリセットも残してある。
どの絵作りも、窓の中を単調で滑らかなトーンカーブ1本で描き、スマホ標準のローカルトーンマッピングは使わない。

資料（新しい順）：
- [MyFilmCamera 引継書（v0.54.1 時点・録音と露出）](https://claude.ai/artifact/N6PU9pubvLbPzJbvzFJsAm) — 最新。録音・AUTO 露出の設計、未解決の課題、3D スキャンの仕様（案）
- [MyFilmCamera 引継ぎ報告書（v0.46.2 時点）](https://claude.ai/artifact/NMy9t92HkoLFAqL7w26EtD) — 画像処理・露出・NR・動画・TC・編集
- [フィルム調カメラアプリ 仕様書](https://claude.ai/artifact/SocjfLzTqozpCrNg2pBkH8) — 初期設計（v0.12）

## 現在の段階：0.54.1（versionCode 120）

下の表は v0.12.2 時点の骨組みに、その後の主な変更を足したもの。細部は引継書を正とする。

| 項目 | 内容 |
| --- | --- |
| スタイル | ポートレート／スタンダード（推奨）／風景／ビビッド／プリント（柔らかい→強い順）。白点・黒点は固定（白飛びは評価測光のハイライト優先で防ぎ、暗部はsRGB並み） |
| ネガ・モノクロ | FUNCでスタイルを選んだとき、左のスライダー欄のボタンで、どのスタイルにも重ねられる（両方も可）。下の指標を満たすように決めている |
| 指標 | ①18%グレー→0.46（明るさは変えない） ②中間の傾き：カラーはsRGB並み、モノクロ+15%（色の差を明暗で補う）、ネガは元の−20%（場面で黒側の窓を狭めても変えない） ③はみ出し：カラーは窓を動かさない・モノクロは白黒とも1%・ネガは黒側だけ3%（白点は動かさない。ネガは露出オーバーに強い）、ネガは出力0.06〜0.94 ④ネガは彩度×0.85・白点を1EV広げる、モノクロは輝度をR0.30・G0.59・B0.11で混ぜる（パンクロ寄り） |
| 撮影モード | AUTO／P／Tv（絞り固定のためAvなし。AUTO は ISO とシャッター速度をプログラム線図で決める、v0.54.0）。動画はモードではなく録画ボタン（いつでも開始・停止）。再生ボタン。ISO AUTO・固定、シャッター速度1/3段 |
| 動画 | FHD・4K、24p・30p・60p（端末が流せる組だけ。v0.134.0）、H.264/H.265 20・40Mbps（4K は 2.5 倍、60p は 1.5 倍）。4K・60p は本体のノイズ処理だけ、MP4またはMOV。音は AudioRecord で別に録って書き足す（MOV は 24bit lpcm、MP4 は AAC 256kbps。主＝処理後、副＝処理前の 2 本）。録画中のジャイロ・加速度を Gyroflow 用の .gcsv（Documents/MyFilmCamera、動画と同じ名前）に記録。画面と同じ絵作りで記録。露出は P＋露出補正 |
| 露出 | アプリ側の測光（評価／中央重点／スポット）で明るさを決める。Mは露出メーター表示 |
| ノイズ処理 | ISPのノイズリダクションは切る（切れない端末では最小） |
| WB | オート／晴天／日陰／くもり／電球／蛍光灯 |
| AF | コンティニュアス、タッチAF（長押しで解除）、半押しでAF・AEロック |
| ドライブ | 1枚／セルフタイマー2秒・10秒 |
| 縦横比 | 3:2／4:3／16:9／1:1（動画は16:9） |
| 保存 | 写真は `DCIM/MyFilmCamera` にJPEG（XMPに設定を記録）、動画は `Movies/MyFilmCamera` にMP4 |
| 画面 | 映像の上の帯：絵作り・WB・測光・セルフ・縦横比・ズーム・FHD/コマ数・タイムコード・録画時間。下の帯：Tv・Av・ISO・露出補正（タップで音量キーの対象）。右の操作部はピクトグラムのボタンを中央付近に集める |
| ダイヤル・キー | P：ダイヤル・音量キーとも露出補正。Tv：ダイヤル・音量キーともシャッター速度。露出補正は右上のゲージをタッチ・ドラッグ（±3段、1/3段刻み）。FUNC中はどちらも値 |
| 録音（v0.47〜） | 内蔵 2 本のマイクでステレオ。校正・風・雑音除去・ハム除去・指向性（広がり・絞り）／MS・声の EQ・自動の音量・リミッター（−1 dBFS）。イヤホンで「録る音」「直接」を聞ける。USB マイク／聞く用の自動判別 |
| MENU | 行の名前はピクトグラム。動画（コマ数・画質・圧縮・電子手ぶれ補正）、音声の画面、タイムコード（方式・BT同期・ネット同期・レックラン）、写真の画素数、カメラの情報。閲覧は操作部の再生ボタン |
| 手ぶれ補正 | 光学（レンズ）は常にオン。動画は電子補正（PREVIEW_STABILIZATION、16:9のプレビューで受ける）を重ねられる |
| 画素数 | 写真は標準でセンサー全面のYUV最大サイズ。端末が高画素出力を出していればMENUで選べる。MENUの「カメラの情報」に実機の値 |
| 水準器・測光 | DISPの詳細で電子水準器。タッチAFの位置で測光（AF枠と連動） |
| ズーム | シャッター下のW/Tレバー（押している間ズーム）、プレビューのピンチ。CONTROL_ZOOM_RATIO |
| Bluetooth同期 | 1台を親機（発信）、ほかを子機（受信）に。子機は親機の時計に合わせ、つながっている間30秒ごとに合わせ直す（BLE GATT、往復の短い回の中点で計算） |
| タイムコード | MP4にtmcdトラックを書き足す（ffmpeg の -timecode と同じ形）。DaVinci Resolve・Premiere などで読める |
| 閲覧・編集 | 一覧・拡大・再生・共有・削除。写真：明るさ・コントラスト・彩度・白黒・回転・切り抜き。動画：再圧縮なしの切り出し（タイムコードも引き継ぐ）。どちらも新しいファイルとして保存 |

顔優先（v0.134.0）：端末の顔検出（STATISTICS_FACES）で主な顔を選び、評価測光（FaceMeter）と AF（両目の所）を合わせる。タッチ AF が優先。MENU で切れる。

未実装：RAW経路、10bit HEIF、粒状、ハイライト／シャドウ／コントラストの個別調整。

## ビルド

GitHub Actions（`.github/workflows/build.yml`）が push のたびに単体テストとリリース版ビルドを行い、APK を「debug-latest」リリースに置く（PC は使わない）。手元で作る場合は Android Studio でこのフォルダを開いて Run。

| 使用バージョン | |
| --- | --- |
| Gradle | 8.14.3（wrapper 同梱） |
| Android Gradle Plugin | 8.11.1 |
| Kotlin | 2.2.0 |
| compileSdk / targetSdk / minSdk | 36 / 36 / 33 |
| JDK | 17 |

リリース版は R8 で縮小し、固定のデバッグ鍵で署名する（上書きインストールできる）。

単体テスト：`./gradlew test`（トーンカーブ、録音の DSP `AudioChainTest`、2 本の音声トラック `Mp4AudioTest` など）

## 検証のしかた（仕様書「開発フェーズと検証方法」）

- **カーブ**：グレースケールチャートを撮り、各段の出力値を `ToneCurve.outputEncoded()` の計算値と比べる
- **階調**：晴れた空や白壁を撮り、画像編集ソフトでレベル補正を極端にかけてバンディングを探す
- **比較**：Pixel 標準カメラと同じ場面を撮り、ハイライトの粘りと暗部の浮きを見比べる
- **速度**：保存後に画面右上へ出る処理時間（目標 1.5 秒以内）

## 仕組みのメモ

**ヘッドルーム**：YUVは8bitで、ISPの出力は線形で1.0（18%グレーの約+2.5EV）を超えられない。
そこでISPの露出補正を「ユーザー補正 − 1EV」にして暗めに撮り、アプリ側で2倍のゲインをかけて戻す。
これで白点 H（+3EV前後）までの情報が残る。量は `CameraController.headroomEv`。

**なだらかな明暗（バンディング対策）**：YUVは8bitなので、後からデジタルゲインやコントラストで大きく引き伸ばすと段が出る。
アプリのゲインはヘッドルーム分（1EV）に固定し、明るさはISPの露出だけで決める（P・ISOオートはISPのAE＋測光からのゆっくりした露出補正、TvはアプリのISO制御）。2つの仕組みで追いかけると、暗い所から明るい所へ振ったときに明るさが行き過ぎる。ISPで色が飽和しかけている所は彩度を下げ、色相のずれ（橙→黄→白）を防ぐ。場面に合わせた窓は
ハイライト2.5EV・シャドウ5.0EVより狭めない（引き伸ばしは約1.3倍まで）。色差は線形補間で戻す。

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
  ui/AudioScreen.kt          音声の画面
  audio/dsp/AudioChain.kt    録音の DSP 本体（AudioParams・Fft・Filters・Pcm も同じ所）
  audio/AudioEngine.kt       AudioRecord の読み取り・処理スレッド・イヤホンで聞く
  audio/AudioWriter.kt       録った音を動画に書き足す（MOV は lpcm、MP4 は AAC）
  audio/AudioRoute.kt        USB マイク／聞く用の判別
  gallery/LpcmPlayback.kt    MOV の lpcm を再生画面で鳴らす
  record/GyroLogger.kt       録画中のジャイロ・加速度を Gyroflow 用 .gcsv に記録
```
