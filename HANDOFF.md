# HANDOFF（3D スキャン）— 2026-12-22 v0.100.0

コードは `main`（b8fa5e5）、このメモと notes は枝 `handoff-20261221b`。前版の全文（前面の凹凸・ホーン・反射・各版の詳細）は notes/handoff_full_20261222.md。

## 現状
- 撮影中にプレビューから部品（直線・円弧・曲面）を見いだし、積み上げて画面に出すところまで実装。CI は成功。**v0.91.0 以降の実機の記録（撮影フォルダ）は未入手**で、精度・所要時間は模擬だけ
- 見いだした部品は**表示と記録だけ**。仕上げの模型にはまだ使っていない
- 流れ（app/src/main/java/com/myfilmcamera/scan3d/）
  - ScanLive.kt：カメラの輝度だけから 2D 検出（LSD の直線、Canny→角で切って楕円の弧。約 110° 以上）。AR の表示は入らない
  - ScanLiveMap.kt：3D に積み上げ（多視点の交会、5 回で確定、画角の外・陰では捨てない）
  - ScanSurf.kt：TSDF の頂点に平面・球・円柱・円錐・回転体・放物面・鞍面を当て、consolidate で重なりを統合
  - ScanEngine.kt：liveFrame・fitSurfaces・drawLive、プレビューの記録（recordPreview）
- 撮影フォルダに出る記録：preview.mp4、rec_poses.txt（`# live` 行に所要 ms と候補・確定の数）、surfaces.txt（1 行目に所要時間）

## v0.100.0（撮影中のフリーズ・追跡外れ・AF の迷い。CI 成功、実機の確認待ち）
原因はコードを読んでの推定（実機の記録はまだ無い）。
- AF：静止画のたびに手動ピントを送る 3 枚＋本番でレンズを動かし、連続 AF がやり直しになっていた。その間 ARCore に映像も届かない → 静止画はいまの AF のまま 1 枚だけ
- ピントの補助（v0.90.0、ARCore 動作中の setRepeatingRequest）は外した。diag の `focus off` は外れの回数を数えるだけ
- 4K の画像を持ったまま JPEG にしていて、毎コマ流れる面が詰まりえた → YuvCopy で写してすぐ返し、JPEG は scan3d-still スレッド
- ARCore は UpdateMode.BLOCKING（30 fps）。同じコマの画像・撮影情報・姿勢は 1 回だけ取る。点は VBO。OpenCV の中の並列は切
- preview.mp4 は画面の「解析用の動画」が入のときだけ（既定は切）。rec_poses.txt は常に残す
- 確認：diag.txt の camGapMs・over100ms、glMs、liveMs、surfMs、focus off、静止画の frameGap・moving
- 黒い無地の側面で AF がまだ迷うなら、ここが残りの課題（補助を戻すのでなく、近くの模様に合わせる等）。静止画のピントが前より甘くないかも見る
- 道具：tools/scan3d/LoadBench.kt（積み上げ・取り出し・曲面の所要と面の指紋）

## 決定事項（利用者の指定）
- 部品はプレビューから見いだす（静止画ではない）。AR の表示は観測に使わない
- 表示：特徴点＝半透明の灰、直線＝緑、円弧＝赤、曲面＝黄、平面＝青。線は細く、物陰・裏側は点線。精度の低い部品は出さない
- 画角を外れても積み上げを失わない。曲面は閉じていなくてよく、関数は多様に。重なった像は続けて整理・統合する
- 仕上げの形は TIN でなく部品の集合（平面・押し出し・回転体、空洞は負の部品）。仕様は notes/spec_capture_primitives.md（Gate 0〜5）

## 未解決
- **近い平行線（鉛筆の稜）は姿勢の揺れに弱い**。ParallelTest（稜の間隔 4・8 mm、各 3 回）で 3 本とも復元：揺れ 0.3 mm で 6/6、0.6 mm で 5/6、1 mm で 2/6（ずれた線も計 23 本）。リポジトリの値は 0.3 mm。実機の揺れは未測定
  - 試して不採用：MIN_SPREAD を 0.008・0.02 に上げる（復元が減った）
- 角丸の四角形：模擬の画像では辺の直線は出て、誤った楕円は出なかった＝利用者の見た混乱は再現できていない。角の 90° の弧は MIN_COVER 0.3 で拾わない。曲面側（ScanSurf）では未検証
- 鉛筆の六角の面は 3 mm のボクセルでは分けられず、円柱になりうる（未検証）
- 9 mm 以内で平行な同じ向きの面は 1 つにまとまりうる（ScanSurf.same は 3×tol）
- v0.99.0 は見えるのに見つからない回数が多い確定線・円も捨てる。検出が途切れやすい実機で消えすぎないか要確認
- 曲面は ARCore の深度が元なので、黒い面では位置が偏りうる

## 次の一手
1. （撮影前に「解析用の動画」を入にすると preview.mp4 も出る）実機の画面と撮影フォルダ（rec_poses.txt・surfaces.txt・preview.mp4）をもらい、混乱が直線側か曲面側かを分ける。姿勢の揺れと所要時間も測る
2. 揺れが大きければ ScanLiveMap：同じコマの平行線を束ごと対応づける（1 本ずつの照合をやめる）
3. 角丸・六角柱を SurfTest.kt に足して ScanSurf の当てはまりを確かめる。角の弧は両側の直線に接する円弧として当てる
4. preview.mp4 を手元で再生して L1・L2 を確かめ（Gate 1）、部品を仕上げに使う（Gate 2 以降）

## 進め方
- main に push → CI → release `debug-latest` の APK を `gh api`（REST）で取り、チャットにファイルで添付。versionCode も上げる
- 模擬：main で `tools/scan3d/build.sh /tmp/s3d` → `java -cp /tmp/s3d:<kotlin-stdlib.jar> com.myfilmcamera.scan3d.LiveTestKt`（ほかに SurfTestKt・ParallelTestKt）
- 仕上げの試験データ：Scan_20261220_231930（146 枚、黒いスピーカー 136×114.5×189 mm）
