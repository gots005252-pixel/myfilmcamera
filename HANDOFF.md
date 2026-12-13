# HANDOFF（3D スキャン）— v0.77.0 2026-12-13
（旧い長い版は git の履歴。詳しい引継書：https://claude.ai/artifact/2c3WdZC1xWtQoW1ZWnKgmq）
作業は main に直接 push → CI（build.yml）→ release debug-latest の APK を gh api で取り、チャットにファイルで添付

## 現状
- 目標：1990 年代 CG 程度（数千ポリゴン＋写真テクスチャ）。LiDAR なし、Pixel 9a の ARCore＋フォトグラメトリ
- 仕上げ：特徴点→照合→ScanBA→床(ScanFloor)→露出補正(ScanPhoto)→輪郭の交わり(ScanSil)→面→減らし(ScanSimplify)→貼り付け(ScanTexture)
- 手元の再現：tools/scan3d/Harness.kt（README に手順、2 コアで約 2 分）。debug は -Ds3d.debug=<dir>
- 動く（実機）：撮影、形（v0.76.0 で下半分欠けを解消、黒い面でも箱になる）、パネルのボタン固定・停止/破棄の 2 度押し・仕上げ中止（v0.76.1）、
  「速い」でカメラが動く・落ちない（v0.76.5、静止画 YUV 3840×2160 を 291 枚撮り失敗 0）
- v0.77.0：静止画は使われるようになった（v0.76.8 実機 Scan_20261213_203446：used 196/197）が、姿勢が 3〜10°・28〜68 mm ずれ、
  露出 +4 EV で 70〜90% 白とび → 輪郭の交わりで全部削られ（hull kept 0）面なし。対策：ScanStillFix で 1 枚ずつ
  姿勢（プレビューの 3D 点と照合して RANSAC＋再調整）と色（対応点から色ごとのトーン曲線）を直し、直せなければ捨てずにプレビューへ置き換え。
  手元：transfer（旧）kept 0 → fix で 127k 三角形。照合できた 3 枚を入れると edge_px 3.69→3.28、ncc +0.005、dE ±0。
  撮影側：静止画の上げ幅を「箱の範囲の Y の 90% 点が 225 を超えない」までに抑える（ScanStill.boxHighLuma）。実機未確認
- （旧）静止画が使われない。v0.76.7 実機（Scan_20261213_184253）で noPose 173（old 0 gap 173）、届く遅れ avg 327 max 1049 ms
  → 撮る間プレビューのコマが止まると推測。v0.76.8 で前後の間 1.5 s まで補間、diag に frameGap avg/max・near を出す。実機未確認
- バックテスト：tools/scan3d/backtest.py（README）。取り置きの写真に模型を重ねて edge_px・dE・ncc を測る
  → 写真の選び方を「升目で均等」から「撮った順に等間隔」に（v0.76.8。2 スキャンとも色・模様が改善）

## 決定事項（理由）
- 黒い面は深度が出ない → 形は輪郭の交わりで決め、輪郭の「物かもしれない」は床まで伸ばす（ScanSil.columnFill）
- 床は ARCore の平面でなく ScanBA の点から（ARCore の平面は約 3 cm 浮く）
- 静止画は JPEG でなく YUV で受けてアプリで JPEG に（JPEG を足すとカメラの誤り 4）。毎コマ流れるので撮った 1 枚（onCaptureStarted の時刻）だけ変換
- 静止画の段：YUV4096→YUV1920→静止画なし→自動（still_tier2）。5 秒コマが来なければ次の段へ
- 静止画の姿勢は camera2 の時刻で補間（Seen.camTs = frame.androidCameraTimestamp）。ARCore の frame.timestamp とは基準が違う
- HDR は今は足さない（バックテスト：黒つぶれは模型範囲の中央 5〜10%、つぶれの多い写真ほど色の差は小さく（相関 −0.5〜−0.65）、誤差の主因でない）。旧理由：黒つぶれしない写真では物の中の明暗差が中央 3.4 EV・最大 4 EV で、物に合わせた静止画 1 枚で収まる見込み

## 未解決（調べた事実）
- 静止画が使われない原因は時刻基準の違いと推測（未測定）。v0.76.6 の diag に stillTs-camTs と camTs-arTs を出す
- 黒つぶれ（Scan_20261213_143352、プレビュー露出 1/100 s）：黒い面の 30〜43% が 12 以下。静止画が使われれば改善する見込み
- 撮影者の影：同じ床の場所が、撮影者がその側にいると 0.74、横だと 0.96（約 −0.4 EV）。写真ごとの全体倍率だけでは局所の影を補正できない
- 物のまわりの床が 0.4〜0.6 と暗い（物自体の影か床の色か未判別）
- 輪郭の交わりの面の波打ち、写真の切れ端の境目、写真のない向きの欠け・膨らみ
- 実機の仕上げは 150〜250 s

## 次の一手
- v0.77.0 で同じ物を撮り、diag の stillfix used/preview と理由（clip/few/inl/color）を見る。白とびが減って used が増えたかを Harness（-Ds3d.still=fix）＋backtest で確認
0. 改善案は Harness＋backtest.py で A/B してから入れる。残る誤差の主因は黒い光沢面の映り込み（上面が青・茶に）→ ScanTexture で色を写真の中央値／暗い側で混ぜる案を A/B
1. v0.76.6 で「速い」で同じ物を撮り zip を受け取る。diag の stills used/not used を見る（used なら黒つぶれが減ったかを Harness で確認）
2. not used なら diag の old（履歴より古い→遅れ max を見て seen を延ばす）/ gap（撮る間プレビューが抜ける→STILL_MAX_GAP_NS）で原因を切り分ける
3. used でも黒い面が残るときだけ、露出違いの追加撮影（静止画 1 枚ごとに −1〜2 EV の 2 枚目）を ScanSharedCamera.takeStill に足す。停止（メモリ）に注意：1 枚ずつ変換・保存
4. 撮影者の影：ScanPhoto の倍率を、写真ごとの全体 1 つから「床の見える部分で局所に」へ（要検討）
