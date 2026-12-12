# HANDOFF（3D スキャン）— v0.69.0（998c612）2026-12-12

詳しい引継書：https://claude.ai/artifact/2c3WdZC1xWtQoW1ZWnKgmq（Claude Doc）

## 現状
- 目標：1990 年代の CG 程度（数千ポリゴン＋写真のテクスチャ）。LiDAR は使わず、Pixel 9a の写真だけで作る
- 仕上げの流れ：特徴点 → 照合 → ScanBA → 床（ScanFloor）→ 露出補正（ScanPhoto）→ 深度 → 輪郭の交わり（ScanSil.hull＋ScanCut の GrabCut）→ 面 → 減らす（ScanSimplify、3000 三角形）→ 貼る（ScanTexture）→ model.glb（テクスチャ付き）
- 撮影：向きの升目（12×5＋下）ごとに 6 枚を残し、ぶれの大きい写真を随時入れ替える（v0.69.0、実機未確認）
- 手元の再現：tools/scan3d/Harness.kt（README に手順。2 コアで約 2 分）
- 動く：前回の撮影データ（Scan_20261211_225242）でスピーカーの形・ウーファー・背面のラベルが出る
- 動かない／未確認：v0.69.0 の実機、アプリ内表示のテクスチャ（今は頂点色）

## 決定事項
- 黒い面は深度が出ない（画素の 11%）→ 形は輪郭の交わりで決め、測った面は使わない（HULL_SHAPE）
- 床は ARCore の平面でなく ScanBA の点から（ARCore は約 3 cm 浮いた）
- 露出は自動のまま。明るさだけ写真ごとの倍率でそろえる（色ごとは黒い面が青くなった）
- 誤った切り抜きは、強めた条件の交わりとの重なり 80% 未満で外す
- 仕上げの 60 枚は升目が偏らないように選ぶ（ScanGuide.selectBalanced）

## 未解決
- 実機の仕上げ 291 s（v0.67.0）。ScanSimplify が 48 s（手元 4 s）
- 輪郭の交わりの面のゆるい波打ち、写真の切れ端の境目（前面の縁のずれ）
- 写真のない向きは輪郭で削れず欠ける・膨らむ（撮影の案内で補う）
- 入れ替えで同じ升目の写真が近い位置に寄る可能性

## 次の一手
1. v0.69.0 の実機の zip で diag.txt の refine 先頭（photos kept/taken/replaced）、photometric、hull、texture を確認し、Harness で作り直して見比べる
2. ScanSimplify の高速化（候補の入れ直しを減らす）
3. アプリ内表示をテクスチャ付きに（ScanGl・ScanLibrary.parseGlb で TEXCOORD_0 と画像を読む）
4. 面の平らにし（平面を当てはめて頂点を寄せる）
