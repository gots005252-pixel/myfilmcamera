# 仕上げ（finish）パイプライン監査 — 矛盾・無駄・重複・バグ

対象: app/src/main/java/com/myfilmcamera/scan3d/ （ScanEngine.refine ほか）。読むだけ、ソースは未変更。
根拠データ: 実機 Scan_20261215_201958 の diag.txt（segments 3 区切り・90 枚・width 576・総 485.3 s）と各ソース。
注意: その diag には "prior ..." 行が無く box size 0.200 のままなので、v0.79.0 より前のビルドの出力に見える（v0.79.0 の ScanPrior は未反映の可能性）。時間配分の議論は構造的に変わらない。

表記: file:line は読んだ時点の行。Effort S<0.5日 / M=1〜2日 / L>2日。Risk は形・精度が変わる危険。

## 0. 時間の内訳（diag より）と最大の発見

| 段階 | 秒 | 出典 |
|---|---|---|
| 特徴点 | 44.8 | diag:31 |
| 照合（guided+free） | 32.5 | diag:31 |
| BA | 11.3 | diag:31 |
| depth 90 枚 | 30.0 | diag:56 |
| 一致検査 | 1.9 | diag:57 |
| 掃除と補完 | 5.5 | diag:58 |
| 積み上げ | 2.1 | diag:59 |
| carve＋hull(GrabCut)＋field(GrabCut 再切り抜き)＋面 | 44.2 | diag:62（"carve" ラップ。carve 行に秒が出ずフィールド行に付く） |
| 面＋床カット | 0.3 | diag:63 |
| krig＋smooth＋recolor | 0.6 | diag:65 |
| simplify | 2.4 | diag:66 |
| texture | 82.0 | diag:68 |
| 合計 | 485.3 | diag:31 |

ログに出ている段階の合計は 88.6 + 169.0 = 257.6 s。残り約 227 s（総時間の 47%）はログに時間が出ない区間で、
ScanEngine.kt:813-835 の 1 本のループ（写真の読み直し・静止画の特徴点・照合・RANSAC・歪み取り）と 837-863 の準備（gains、床、ScanPrior）。
ここが最大の無駄（A1）。

---

## 1. ランキング（価値の高い順）

### A1 [無駄/重複] 静止画の補正ループが直列で、約 227 s が無記録（最大）
- 場所: ScanEngine.kt:813-835（`for ((i, rec) in recs.withIndex())`）、中で ScanStillFix.fix（ScanStillFix.kt:41-59）が `ScanMatch.extract`（静止画に SIFT）→ `mutual`（総当たり）→ RANSAC `register` → `toneLut` を毎枚 1 スレッドで実行。
- 何: 特徴点フェーズ（ScanEngine.kt:765-777）は threads=6 で 90 枚 44.8 s（約 3 s/枚の CPU）。同じ重さの SIFT を静止画 77〜90 枚に直列でもう一度かけている。log に lap が無いので 227 s が見えない。
- なぜ: 総時間の約半分。各枚は独立（feats[i]、ba.obs3d[i]、pp、sp のみ参照、fixes[i] と imgs[i] と cols[i] に書く）。
- 修正: (1) 先に lap を足して実測（stillfix / undistort / gains / floor+prior）。(2) ループを threads 並列に（fixes は arrayOfNulls、imgs と cols は配列に index で書く。ArrayList の `+=` は順序が崩れるので `arrayOfNulls` に変える）。同時に持つ画像は 1 スレッドあたり プレビュー 8 MB + 静止画（1/4 読み）3 MB + SIFT 作業 ≒ 20 MB。(3) 続けて `ScanSift.detect` の記述子を maxFeatures で切ってから計算（A24）。
- 見込み: 227 s → 50〜70 s（-150 s 前後）。
- Effort S〜M / Risk 低（結果は同じ。乱数は seed=i で決定的）。

### A2 [無駄] 貼り付け 82 s の大半は「写真 1 枚ぶんを全面で歪み取りして 5% しか使わない」
- 場所: ScanEngine.kt:849-859（texHi）→ ScanRefine.undistortImg（ScanRefine.kt:92-123）→ ScanPhoto.apply（ScanPhoto.kt:69-82）。使う側は ScanTexture.kt:204-232（切れ端の四角だけ読む）。
- 何: 静止画 約 940 万画素を (1) デコード (2) 全面を 4 点×3 色で双線形（`for (sh_ in intArrayOf(16, 8, 0))` を 1 画素 4 回で配列確保、ScanRefine.kt:110）(3) gain 適用で rgb・gray・spec をもう 1 組確保 (4) applyLut。その後 ScanTexture は切れ端の四角（atlasFill 0.37・rectFill 0.40、diag:67）だけ読む。75 枚を直列。
- 修正: texHi を「写真全体の Img」ではなく「(sx, sy) → 色」の関数にする。貼る画素ごとに歪み取りの逆写像で元写真を 1 回双線形、その場で LUT と gain を掛ける。全面コピー・gray・spec は作らない。デコードは 1 枚ずつ（必要なら 2 並列）。`scale == 1` のときは 4 点平均を使わない。
- 副次: 同時確保が 約 245 MB（px 37 + undistort rgb/gray/spec 85 + apply 85）で、ヒープ 512 MB・refine 後 324 MB（diag:32）と合わせると OOM 直前（ScanEngine.kt:850-852 は空き 240 MB 未満で半分読みに逃げる）。逆写像方式なら 40 MB（px のみ）。
- 見込み: 82 s → 15〜25 s。Effort M / Risk 低〜中（画素値は ±1 で一致するはず。backtest で確認）。

### A3 [無駄] MVS 深度〜TSDF〜carve は最終面に使われない（「初期値」だけのために約 60〜90 s）
- 事実（HULL_SHAPE=true、FIELD_SHAPE=true）: 最終面は ScanSil.field が書く TSDF（`writeField` が `t.blocks.clear()` して書き直す、ScanRefine.kt:433-444）。深度・TSDF・carve の結果は次の 3 つにしか効かない。
  1. `init = solid0 | seenObj`（ScanRefine.kt:490-491）＝ GrabCut の「確かな物」の芯（ScanSil.kt:203 `core = morph(init, -d)`）と手がかり
  2. `ScanSil.columnFill(init)`（ScanSil.kt:261）＝ prior
  3. `r.kept`（ScanEngine.kt:872 の採否）
- 費用: depth 30.0 + 一致検査 1.9 + 掃除と補完 5.5 + 積み上げ 2.1 + carve（90 枚 × 格子全体の掃引と、深度のある画素ごとの光線 約 190 歩）＋ sliceHull ＋ mergeCarve の seeds/near 前処理。44.2 s のラップの中身は carve 分が不明（A26 で分ける）。
- 無駄な小物: `fillDepth`（ScanRefine.kt:674-707、全画素 R=6 の窓・nccAt）は補完が全画素の 1.5%（diag:58 filled 0.015）で、TSDF に conf 0.35 で入るだけ。carve の `free` にも効くが hull 経路では芯の判定が主。
- 修正案（安い順）:
  a. fillDepth を外す／planes 64→32、neighbors 4→3（A/B は Harness の eval_mm で）。S。
  b. carve を外し、`init = sliceHull(seeds0)`（既に作っている `hull` 変数、ScanRefine.kt:484）＋ ScanPrior の足跡×高さ（`extra`）にする。`mergeCarve` の occ 依存が消える。M。形の A/B 必須（芯が広がり過ぎると背景を物にする）。
  c. 深度を使う写真を 30 枚に間引く（芯には十分）。S〜M。
  d. 最終案: 深度と TSDF をやめ、BA の 3D 点（obs3d/xyz、11K 点）＋ ScanPrior だけで芯を作る。L・高リスク。
- Effort a=S, b=M, c=S, d=L / Risk 中（形が変わる）。b と c の組み合わせで -40〜60 s 見込み。

### A4 [無駄] field/hull が格子全体（約 350 万ボクセル）を写真ごとに掃引
- 場所: ScanSil.kt:271-283（`votes`: full 66 枚、さらに rejected があれば good 54 枚でもう 1 回）、ScanSil.kt:366-385（field: 54 枚 × 全ボクセル）。ScanRefine.carve（ScanRefine.kt:292-330）も 90 枚 × 全格子。
- なぜ: writeField が書くのは |値| < 3 ボクセル（約 4.5 mm、ScanRefine.kt:433-436）の帯だけ。物の内部・遠い外側の 90% 以上は結果に効かない。
- 修正: hull0（または init）を 4〜5 ボクセル膨らませた帯＋床上の箱だけ評価。帯の外は ±10 mm の定数。`votes` も同じ帯だけ。投影は `project()` で内部ボクセルを全部描かず、表面ボクセル（6 近傍に非中身がある）だけ描く（ScanSil.kt:27-41。現在 `prior`＝columnFill が 約 120 万ボクセル × 3×3 の描画 × 90 枚）。
- 見込み: 44.2 s のラップのうち GrabCut 以外が数分の 1 に。Effort M / Risk 低（帯を十分広く取れば同一）。

### A5 [重複] GrabCut を写真ごとに 2 回（＋広げ直しで最大 6 回ずつ）
- 場所: ScanSil.hull（ScanSil.kt:262-264）と ScanSil.field（ScanSil.kt:360-363）。`cutMask` 内でさらに `GROW_TRIES = 6`（ScanSil.kt:187, 206-224）まで GrabCut（4 反復）を繰り返す。`lastGrow`（ScanSil.kt:190, 225）は書き込みのみで誰も読まない＝何回回ったか不明。
- 設計の問題（A18 参照）と合わせ、2 回目は 1 回目の結果を温めずゼロから。
- 修正: (1) lastGrow を diag に出す（試行回数の分布を見る）。(2) 2 回目は iters=2 にして GMM を使い回す、または 1 回目のマスクが hull 投影の内側にほぼ収まる写真は再切り抜きしない。(3) 広げ直しは物が背景帯に接したときだけで、201958 では効果ゼロ（HANDOFF v0.79.0）。通常は 1 回で止まるが、止まらない写真が 6 回回る。
- Effort S（ログ）〜M（温め）/ Risk 低〜中。

### A6 [失敗が遅い] 採否の判定（REFINE_MIN_KEPT）が全部終わってから
- 場所: ScanEngine.kt:872（`r.kept < REFINE_MIN_KEPT` で結果を捨てる）、定数 ScanEngine.kt:1104。
- 何: kept は深度の一致率（diag:57 の 0.36）だが、その直後 約 400 s（carve・hull・field・krig・simplify・texture）を使い切ってから判定し、捨てる。しかも hull 経路では形は深度で決まらないので、黒い物で kept が低くても形は作れる（深度は芯だけ）。
- 修正: ScanRefine.run の consistency 直後に判定して早期 return（または kept の代わりに BA の reproj と inlier 数で ScanEngine 側で判定）。閾値の意味も見直す（いまは姿勢の良さの指標としてのみ有効：定数のコメント「ARCore のままだと 0.08、詰めると 0.27〜0.33」）。
- Effort S / Risk 低。

### A7 [バグ/精度] クリギングの縁が 0 点のまま適用される（diag:64）
- 証拠: `krig rim 0, points 11 r med -6.02 |r| med 6.02 mm -> LOO |e| med 2.55 mm in3 0.55, mean move 3.26 mm`。
- 場所: ScanKrig.kt:106-123（`rimViews = max(3, round(RIM_FRAC * lastGood.size))`＝54 枚で 15、rimAt が 15 以上の頂点だけ縁）。縁 0 でも続行（ScanKrig.kt:98 の `n < 5` だけが門）。
- 何: RIM_FRAC=0.27 は 1 スキャン（58 枚）で決めた絶対割合（ScanKrig.kt:25-31）。今回 3 区切り・区切り間の飛び 17〜33 mm で、輪郭が 1 mm（RIM_MM、ScanSil.kt:312）以内に揃う写真が 15 枚に届かず縁が消えた。縁が無い 11 点（基準点）は 1 つの面の凹み（残差 -6 mm）だけで、これを RANGE 30 mm の GP で全体に広げて平均 3.26 mm 動かす。HANDOFF「どちらか一方だと A か B が 3 mm を超える」の状況そのもの。内向きの動きは CLAMP されない（ScanKrig.kt:136 `min(d, CLAMP_OUT_M)` は外向きだけ）。
- 修正: (1) 縁の数が 30 未満なら krig を適用しない（または基準点のみで動かす量を ±1.5 mm に制限）。(2) 縁のしきい値を絶対割合でなく順位に（rim の非 0 ボクセルの上位 15% など）、RIM_MM を 1 px 相当（mm = d·Z/f）に合わせる。(3) 適用前後の |動かした量| の最大値を log。
- Effort S / Risk 低（縁が十分あるスキャンでは動かない）。

### A8 [矛盾/バグ] 静止画 8 割で「静止画のない写真は足す」とコメントしながら捨てている
- 場所: ScanEngine.kt:735-743。コメント「ほかの区切りで静止画のない写真はプレビューのまま足す」(737)、コード `val all = if (useStill) withStill else got`(742)。HANDOFF v0.78.0 も「他の区切りはプレビュー」。
- 何: 静止画が 80% 以上あると、残り最大 20%（区切り丸ごとの可能性）が BA・形から外れる。`stillOk(i)`（ScanEngine.kt:802）は「写真単位でプレビューに退避」を既に実装しているので、`all = got` で足りる。
- 影響: 今回は 236/236 で出ないが、静止画の取りこぼし（072220: taken 0 は別、`withStill >= 0.8`）で形の被覆（方位のすき間）が悪化する。
- 修正: `val all = got`（`useStill` は色を静止画から取るかどうかだけに）。Effort S / Risk 低。

### A9 [性能バグ] クリギングの LOO が O(N⁴)
- 場所: ScanKrig.kt:128-135（`for (i in 0 until n)` ごとに `ScanBA.solve(C, e, nAll)`＝毎回 O(N³) のガウス消去、しかも行列を毎回コピー、ScanBA.kt:101-109）。
- 何: 縁点は RIM_GRID_M=10 mm 間引きで上限は表面積（約 1500 升）。N=350 で約 10 億演算 ×(n+1)、N=1500 だと 1000 倍。
- 修正: C をコレスキー分解 1 回し、LOO は e_i = w_i / (C⁻¹)_ii の対角（逆行列の対角）を一度に。Effort S / Risk 低。

### A10 [デッドコード] 定数で到達しない枝（何が最終面に効かないか）
定数: ScanRefine.kt:425 `HULL_SHAPE = true`、:430 `FIELD_SHAPE = true`、ScanSil.kt:315 `REFINE_MASKS = true`。
- ScanRefine.mergeCarve ScanRefine.kt:506-590（carve 掃引、votes の消し込み、ならし、near、hullBand、穴埋め）は `ScanSil.hull` が null を返したときだけ。hull が null になるのは full/good が MIN_FULL(6) 枚未満のとき（ScanSil.kt:270, 296）のみで、その場合に走る別アルゴリズム（深度の TSDF を直接なめらかにする）は 30 行の注釈どおり v0.64 の古い方式で最近のテストが無い。
- ScanSil.carve / segment / project の一部 / ERODE / DILATE / FG_PRIOR / VOTES（carve 内）/ lastVotes（ScanSil.kt:18-21, 71-176）は上の枝専用。
- ScanRefine.writeSolid（ScanRefine.kt:446-472）は到達不能（field は lastMasks が非 null のとき必ず値を返す：ScanSil.kt:300 で代入直後）。ScanRefine.kt:503 の `return writeSolid(...)` と、ScanRefine.kt:879 の `if (FIELD_SHAPE) -0.001f else 0.001f` の else も不到達。
- ScanSil.kt:361 の `else masks[k]!!`（REFINE_MASKS=false）も不到達。
- ScanSil.lastGrow（:190, :225）書き込みのみ。ScanPrior.Shape.floorY / count（ScanFloor.kt:99）はログ以外未使用。
- System.getProperty の調整用つまみ（s3d.grow/fieldk/fieldskip/rim/rimv/nosmooth/maxclip：ScanSil.kt:187, 313, 314、ScanRefine.kt:659, 882、ScanKrig.kt:108、ScanStillFix.kt:23）は端末では設定されず実質定数。Harness 専用なら `internal var` に。
- 修正: 到達不能分を削除し、hull が null のときの扱いを決める（形ができない＝TSDF の面のまま返す、または仕上げを失敗扱いにして ARCore の面を残す）。もしくは fallback を残すなら一度 Harness で走らせて壊れていないことを確認。Effort S（不到達の削除）〜M（fallback の整理）/ Risk 低〜中。

### A11 [バグ] ScanPhoto.apply が gain 後の画素から白とび判定 spec を作り直す
- 場所: ScanPhoto.kt:81 → `ScanRefine.Img.init` の spec（ScanRefine.kt:29、SPEC_LEVEL 245）。
- 何: gain は x0.83〜x1.26（diag:53）。gain>1 の写真では 195〜245 の画素が「白とび」になり深度の窓から除外され、gain<1 では本当の白とびが消える。しかも texHi 側の Img（ScanEngine.kt:855-858）でも同様。深度（ZNCC）・貼り付けの白飛び判定（ScanTexture.kt:117,121）の基準が写真ごとに変わる。
- 修正: apply で元の spec をコピーして引き継ぐ（Img にコンストラクタ引数を足す）。Effort S / Risk 低（深度の kept が少し変わる）。

### A12 [矛盾] 照合の最小枚数・しきい値が単位も値もバラバラ
- ScanMatch.kt:85 `out.size >= 60`（out は ia,ib を交互に入れた配列なので 30 組）／ScanBA.kt:172 `ok.size >= 30`（同じく 15 組）／ScanMatch.kt:97,109,111 FREE_MIN=40（`m.size / 2` なので 40 組）。単位が 配列長 と 組数 で混在。
- ScanMatch.EPI_PX=16（探索、ScanMatch.kt:25）と ScanBA.run epiPx=12（絞り込み、ScanBA.kt:141）。意図が両者とも 12 px なら探索を広げる意味が不明、16 px で拾ったものを 12 px で捨てている。
- 白とび・暗部のしきい値: ScanStillFix CLIP_LEVEL 250（:22）、toneLut の a は 250 / b は 245（:155-156）、ScanRefine.SPEC_LEVEL 245（:32）、ScanPhoto LO 20 / HI 240（:14）。
- 修正: 組数に統一して 1 か所（ScanMatch か ScanParams）にまとめる。Effort S / Risk 低〜中（枚数の効き方が変わる、15→30 組なら BA の組が減る）。

### A13 [バグ] スレッドプールがキャンセル・例外で止まらない
- 場所: ScanRefine.run `pool.shutdown()` が try/finally の外（ScanRefine.kt:828, 841, 848-854）。ScanMatch.match / matchFree も同様（ScanMatch.kt:75-89, 104-115）。ScanRefine.recolor（:761, 812）も。ScanEngine.kt:777 は finally だが `shutdown()` は待機中の仕事を捨てない。
- 何: 利用者が中止すると progress ラムダの checkCancel() が BuildCancelled を投げる→future.get() で ExecutionException→外側で BuildCancelled に変換（OK）。でもプールの残りタスク（深度 90 枚＝30 s、特徴点 90 枚）は走り切り、スレッドも残る。深度中の中止が 30 s 効かない。
- 修正: すべて `try { ... } finally { pool.shutdownNow() }`、タスク内は `Thread.interrupted()` と cancel フラグを細かく確認。Effort S / Risk 低。

### A14 [矛盾] 画素単位の定数が「横 720」前提なのに、実際の幅は 480〜720（実機 576）
- 場所: ScanEngine.kt:756-762（refW はヒープで決まる）。画素定数: ScanSil ERODE=4 / DILATE=12（"横 720"、:18-19）、HULL_FG_FRAC の 6〜30 px（:202）、GROW_TOUCH_MIN=8（:188）、ScanCut.ROI_MARGIN=24、ScanRefine.cleanDepth minPix=60（:604）、fillDepth R=6/2 画素おき（:676）、ZNCC 窓 radius=3（Options）、ScanSil.project の半径（`0.4f` 固定 m、:31）。
- 何: 端末のヒープ次第で同じ写真でも切り抜きの帯や穴埋めの大きさが変わる（576 は 720 の 0.8 倍）。結果が再現しにくい。ScanSil.project の 0.4 m は撮影距離の目安（0.25〜0.40 m）と一致しない。
- 修正: 基準幅（720）に対する比 `w/720f` で全部スケール（または 1 か所に `PixScale`）。project の半径は voxel と実際の Z から。Effort S〜M / Risk 低〜中（Harness の幅 560/720 比較で確認済みの ±0.5 mm を守れば良い）。

### A15 [矛盾] 床・箱の余白がばらばら（1〜10 mm の 7 通り）
- 床からの余白: carve の中身判定 +6 mm（ScanRefine.kt:327）、floor component +10 mm（:329）、seeds / sliceHull +8 mm（:484）、hull の yMin +3 mm（:493, :509）、ScanKrig の基準点と縁 +8 mm（ScanKrig.kt:90, 112）、ScanPrior.ABOVE_M +8 mm（ScanFloor.kt:93）、ScanFloor.cut：床 −1 mm（FIELD）／+4 mm（CUT_ABOVE_M、ScanFloor.kt:57）、箱の下余白 FLOOR_MARGIN_M 6 mm（ScanEngine.kt:1102）、計測 `tableY + 3·voxel`（ScanEngine.kt:999）。床の推定自体が ±2 mm のばらつき（ScanFloor.kt:57 コメント）。
- 箱: 照合の奥行きは「撮影時の箱 × 1.3」（ScanEngine.kt:783）、深度の掃引は「床と ScanPrior で広げた箱」（ScanRefine.depthRange、:63）、Tsdf は `params.clampBox`（0.2〜1.5 m、Tsdf.kt:16）でさらに丸める。ScanPrior は照合の後にしか作れないのでズレは構造的だが、1.3 倍の根拠が経験則。
- 修正: 床関連は `ScanFloor` に定数をまとめて名前を付ける（FLOOR_BAND / OBJECT_MIN_ABOVE など 3 つ程度）。Effort S / Risk 低（値は変えず参照を統一→必要なら統一値を A/B）。

### A16 [矛盾] 古い／食い違うコメント・docstring
- ScanEngine.kt:723「最大 60 枚」・:1088「最大 60 枚…横 720」→ 実際は 90 枚・480〜720。:798「歪みを取って 640 幅に（写真は 960 幅で読み…）」→ 実際は refW、読みは max(1, ck.width/1000)＝1920 の全解像度（:815）。
- ScanTexture.kt:18「色の段差は直さない」→ 実際は :173-195 で切れ端ごとの倍率を掛けている（HANDOFF の ScanPhoto.gains と二重の明るさ補正：ScanPhoto は写真ごと、ScanTexture は切れ端ごとに中央値へ。どちらを残すか決める）。
- ScanSil.kt:8-14 の説明は carve（旧方式）の手順で、hull / field（現行）の説明が :256, :347 に分かれている。
- 宙に浮いた KDoc: ScanRefine.kt:261-262（carve の説明の下に別関数の doc）、:355-356、:427-431（writeSolid の doc が writeField の前に）。
- ScanRefine.kt の冒頭「アプリでは 640×360・64 面」→ 実際 576×324、64 面。
- 修正: コメントを現行に合わせる。Effort S / Risk 無。

### A17 [重複] 同じ処理の複数実装（共通化の候補）
| 処理 | 場所 | 提案 |
|---|---|---|
| 「世界点 → 画素（centerOffset 込み、四捨五入）」約 30 か所 | ScanRefine.kt:139,150,170,193,251,256,289,319,582,634,636,768,792 / ScanSil.kt:34,164,279,373 / ScanTexture.kt:72,73,220,223,275 / Tsdf.kt:62,63,93,94,111,112,141 / ScanExport.kt:184 / ScanEngine.kt:782 | `Intrinsics.project(pose, x, y, z, out)`、Tsdf だけ +0.5 の floor 版が別。S |
| 頂点法線 | ScanRefine.smoothMesh（:743-757）、ScanSimplify.vertexNormals（:155-170）、ScanKrig.apply（:62-75、向きは重心で決める）、ScanTexture（:48-56 は三角形法線）、SurfaceNets（勾配）| 面積重み法線は ScanSimplify.vertexNormals に統一（smoothMesh の末尾と krig の先頭は呼び出しに）。S |
| 連結成分（BFS） | ScanRefine.keepFloorComponent / sliceHull / cleanDepth、ScanSil.flood / largest、ScanFloor.cut（union-find）、SurfaceNets.dropSmallParts（union-find）、ScanTexture.charts | 2 つ（3D 格子と 2D 画像）に。M |
| 凸包 | ScanPrior.convexHull（ScanFloor.kt:181）と ScanRefine.sliceHull の中（:393-402） | sliceHull は ScanPrior.convexHull を呼ぶ。S |
| 相対姿勢（参照→近傍の M, b） | ScanRefine.depthMapAll（:166-174）、ScanMatch.guided（:233-237）、ScanBA.run（:152-160）、ScanStill.transfer（ScanShutter.kt:132） | `Pose.relativeTo(other)`。S〜M |
| 箱の 8 隅の z・投影範囲 | ScanMatch.zRange（:206）、ScanRefine.depthRange（:63）、ScanRefine.depthMap の u0..v1（:136-147） | 1 つにして (zmin, zmax, rect) を返す。S |
| 回転ベクトル・ステップ | ScanBA.step/perturb（private、:395-409）と ScanStillFix.gn の中の同式（:75-79） | ScanBA.step を internal に。S |
| 輝度 | ScanMatch.kt:57（整数 77/150/29）、ScanRefine.kt:120、ScanPhoto.kt:46,79,86、ScanRefine.kt:799、ScanTexture.kt:187（0.299/0.587/0.114） | 関数 1 つ。S |
| 中央値の `sorted()[n/2]` | ScanKrig.kt:97,143、ScanPhoto.kt:47,87、ScanFloor.kt:41 | `median()` |
| 近い写真の選択 | ScanRefine.neighbors（4〜30°、12° に近い 4 枚、:51）と ScanBA.selectPairs（2〜40°、8 枚、:50-64） | 目的が違うので残してよいが同じヘルパーに |
| 「床から物の上の面を作る prior」 | ScanSil.columnFill（深度の足跡、:398）と ScanPrior.Shape（BA 点の凸足跡）。hull の prior は両者の和（ScanSil.kt:261）| どちらかに寄せる（A3-b と一緒に） |

### A18 [設計の矛盾] 2 回目の切り抜きが「交わり（上限）」を確かな物の芯にする
- 場所: ScanSil.kt:358-362（`pr = project(hull0)`、`cutMask(imgs[k], pr, pr)`）→ cutMask の `core = morph(init, w, h, -d)`（:203）が確かな FGD。
- 何: hull0 は輪郭の交わり＝物の上限で、膨らむ（HANDOFF: 幅 +4〜25 mm）。その各写真への投影から 6〜30 px 縮めたものを「確かな物」にすると、膨らんだ部分が d より浅いと背景なのに前景に固定され、2 回目の切り抜きは交わりを縮めにくい（縮める方向に動かないが、背景帯の誤りは直す）。
- 修正案: 芯は「1 回目のマスク ∩ hull 投影」を縮めたもの（確かな物は GrabCut 1 回目が認めた画素のみ）。prior（物かもしれない）は hull 投影のまま。A/B は E 指標・実寸の断面で（HANDOFF の評価の盲点参照）。Effort S / Risk 中（形が変わる）。

### A19 [バグ/不整合] 貼り付け解像度の見積もりと実際の読み込みサイズ
- 場所: ScanEngine.kt:849（`hiW = stills[...].s.w`）→ ScanRefine.run の `hiScale = hiW / refW`（:863）→ ScanTexture.kt:156-159, 206-211（scale、アトラスの大きさ）。実際の読みは ScanEngine.kt:850-852 で空きが 240 MB 未満なら半分（`inSampleSize 2`）。
- 何: texHi が半分で読んだ写真があっても scale は全解像度前提（diag:67 `scale 6.67`、hi 75 枚）なので、元のサンプルより 2 倍に伸ばした画素をアトラスに敷き詰める（面積・PNG のサイズだけ増える）。空き判定は gc 前のゴミを使用中に数える（:851）ので半読みに逃げやすい。
- 修正: texHi が実際の幅比を返し、scale を写真ごとにアトラスの幅へ（同じ切れ端は同じ写真だけから貼るので写真ごとに固定でよい）。または全写真で同じ読みに揃える。アトラス自体の fill 0.37 は 2048 でも足りる可能性（A2 とあわせて確認、Deflater(6) の PNG 4096² と glb サイズも）。Effort S〜M / Risk 低。

### A20 [共有状態] `@Volatile var lastXxx` のグローバル
- 一覧: ScanSil.lastLog / lastVotes / lastGrow / lastMasks / lastGood / lastRim / lastRimGrid / lastRimVoxel / dumpHook（ScanSil.kt:23, 176, 190, 191, 302-308）と ScanRefine.lastHull（ScanRefine.kt:426）。
- 問題:
  1. 段階間の受け渡しを静的変数でしている：field は lastMasks/lastGood（hull が書く、ScanSil.kt:300）、ScanKrig は ScanSil.lastGood.size（ScanKrig.kt:108）と ScanSil.lastRim（rimLookup、ScanRefine.kt:658-670）、ScanRefine.run は lastHull（:879, :883）。hull が null だったスキャンの後は、前のスキャンの lastRim・lastMasks が残る。現状 lastHull（mergeCarve 冒頭で false、ScanRefine.kt:490）が門になっているため表には出ないが、門が 1 つ外れると前のスキャンの縁で krig が動く。
  2. 終了後も保持（lastMasks 約 17〜26 MB、lastRim 350 万 B、lastVotes 350 万 B）。ヒープ 512 MB の端末で次の仕上げの余裕を食う（ScanEngine.kt:757 の `System.gc()` では解放されない）。
  3. 同時に 2 つの仕上げ（Harness の並列実行、将来のバッチ）で競合。`lastGrow`・`lastLog` は複数スレッドから書く（cutMask がプール内）。
- 修正: `ScanSil.Result(mask, good, rim, grid, log)` を返す形に（hull→field→krig の引数）。debug 用 dumpHook は Options へ。Effort M / Risk 低。

### A21 [BA] 最後の三角測量・内部パラメータの更新が結果に反映されない／k1・k2 が収束しない
- 場所: ScanBA.kt:336-345。各ラウンドは「triangulate → refinePose → refineIntrinsics」の順で、最後のラウンドの refinePose・refineIntrinsics の後に triangulate を行わずに `P`（xyz、obs3d、ScanBA.kt:386-398）を出す。出した点・K は更新前の姿勢・内部パラメータの組（同じラウンドで揃っていない）。reproj 0.62 の水準では mm 以下だが、krig の基準点（obs3d、σ 0.5〜2 mm）と ScanStillFix の 3D→2D の基準になる。
- diag:42-48: ラウンド 13〜15 は thr 2.0 が 3 回（0.64→0.63→0.62）。k1 0.0361→0.0412、k2 −0.0714→−0.0819 は最後まで動き続けている（1 ラウンドの refineIntrinsics は LM 6 反復×5 試行）。k1 r² + k2 r⁴ は画像端（r²≈0.47）でほぼ打ち消し合い（+0.019 − 0.018）、実質 1 自由度の過剰パラメータ。
- 修正: (1) 最後に triangulate を 1 回。(2) 収束（Δreproj < 1%、または k の変化 < 1e-4）で打ち切り、同一しきい値の繰り返しを省く（約 1〜2 s）。(3) k2 を固定（0）にするか、端末ごとに保存した内部パラメータを初期値に使って refineIntrinsics は最後の確認だけにする。ここは A/B（E 指標）が必要。Effort S〜M / Risk 中（(3)）。

### A22 [無駄] 照合の二重実行と総当たり
- ScanEngine.kt:788-790: guided（姿勢の線の近く）と free（記述子の総当たり `mutual`、ScanMatch.kt:142-166）を全ペアに対して実行し、同じ (a,b) が両方のリストに入る（`pairs = guided + free`）。diag:33 `free 204 pairs 22329` / 全体 49784。ScanPhoto.gains（:34-50）、BA の組み合わせ（ScanBA.kt:176-188）で二重計上。
- `mutual` は 1052 点どうし 128 次元の全距離 約 1.4 億回 × 496 ペア。RootSIFT は単位長なので dist² = 2 − 2 dot で足りるが、いまの差の 2 乗の和と同コスト。早期打ち切りも無い。
- ScanStillFix.fix の `mutual`（記述子を keepMatched で絞ったプレビュー側 × 静止画の全点）では比率検査（FREE_RATIO 0.8）の「2 位」が絞った集合の中の 2 位になり、検査が甘くなる（RANSAC で吸収はされる）。
- 修正: free は guided が 60 組未満だった組（または区切りをまたぐ組）だけに。ScanBA の free フラグで別の組を足す形は残す。Effort S / Risk 低〜中。

### A23 [座標・規約] 画素の約束の混在（実害は小さいが確認が必要）
1. ScanEngine.kt:782 `k0 = (ck.cx - ck.centerOffset + 0.5) * sc - 0.5`（ck の centerOffset を使う）に対し、仕上げ後の Img は常に既定の centerOffset=0.5（ScanRefine.kt:122）。ARCore の約束が 0.5 以外と判明して Intrinsics を変えると、BA の k0 だけが追随し undistort の出力は 0.5 のままで、0.5 画素ずれる（幅 576 で 約 0.5 mm）。
2. sc = WORK_WIDTH / ck.width（:781）は「写真の幅 == ck.width」前提。特徴点は実際の写真幅から WORK_WIDTH に正規化している（ScanMatch.extract 末尾）ので、写真が 1920 でなければ k0 がずれる。`require` を足す。
3. 静止画は同じ画角（16:9、約 940 万画素）と仮定して uniform scale（s2 = w / WORK_WIDTH、ScanEngine.kt:830, 856）。画角・主点が違うと姿勢を補正する RANSAC が距離の誤差に吸収する。stillfix の reproj RMS をログに（A26）。
4. ScanTexture.kt:210-211 と :255-262: sx = r.x0 + xx/scale の添字空間と UV の `+0.5 * scale` で、scale≠1 のとき最大 0.5(1−1/scale) 低解像度画素（約 0.3 mm）の位置ずれ。無視可能だがコメントで確認。
5. ScanRefine.undistortImg（:92）の s は幅比のみで、高さは `Math.round(refW*h/w)`（ScanEngine.kt:831）。refW が 8 の倍数で 584 などのとき縦が 0.5 画素ずれる。refW を 16 の倍数にする（1080/1920 = 9/16 のため 16 の倍数なら縦も整数）。
6. Tsdf.integrate は `+0.5f` の floor、他は `Math.round`（等価だが負の側で端の挙動が異なる）。
- Effort S / Risk 低。

### A24 [無駄] ScanSift
- ScanSift.kt:92-100: 全キーポイントで方向と記述子（128 次元）を作ってから上位 maxFeatures に切る。静止画（コントラスト 0.02 で数万点になりうる）では捨てる記述子を大量に作る。応答順で先に切ってから記述子を作る。
- ScanSift.kt:32-49 `blur` は内側ループで毎回 `coerceIn`。内部（r 〜 w-r）は境界処理なしで約 2 倍。
- Effort S / Risk 低（上位の選び方が応答の順なら同一）。

### A25 [小さな不具合・無駄]
- ScanPhoto.gains（ScanPhoto.kt:43-50）: 3 チャンネル同じ `med` を持ち、解く側（:56-65）も 3 回同じ計算。1 チャンネル化（約 3 倍の 200 反復）。
- ScanEngine.kt:847 `tableY = floorY` を仕上げの途中で代入。直後に仕上げの結果が REFINE_MIN_KEPT で捨てられても tableY は新しい床のままで、計測（:999, :1008）と書き出しの原点（:1021）が ARCore の面（TSDF のまま）と床がずれる。結果が採用されたときだけ更新。
- ScanRefine.kt:882 smoothMesh → ScanKrig（法線再計算）→ simplify（vertexNormals）→ ScanTexture（vertexNormals）で法線を 4 回作る（A17）。
- ScanRefine.recolor（:759-815）: 約 27K 頂点 × 90 枚の可視判定。結果は静的な頂点色（points.ply と、貼り付け失敗時の glb、未貼り付け 11 三角形の灰色）のみ。貼り付けが成功したら省いてよい（0.6 s と小さい）。
- ScanPrior.fit（ScanFloor.kt:109-145）は `pts.count` を点ごとに全点へ（O(P²)）。P≦数千なので現状許容だが、BA の点が 2 万を超えるスキャンで 4 億演算。格子（NEAR_M で 1 升目）に。
- ScanEngine.kt:782-783 の `zr` の箱 1.3 倍は経験則（A15）。
- Effort S / Risk 低。

### A26 [可観測性] 診断の穴（次の最適化に必須）
- 追加するログ: stillfix の合計時間・1 枚あたり、undistort・gains・floor・prior、carve の掃引時間と hull / field の時間を分ける（いま carve のラップに hull と field の時間が混ざる：diag:60-62）、`lastGrow` の分布、GrabCut の呼び出し回数、krig の縁しきい値と点数、texture の読み込み / 貼り付け / PNG の内訳、texHi が半読みした枚数、stillfix の再投影 RMS。
- Effort S / Risk 無。A1〜A5 の前に入れる（効果の確認用）。

---

## 2. 実行順の提案（安全で効果が大きい順）

1. A26（ログ）と A8・A6・A7・A13（S、バグ。形はほぼ変わらない）
2. A1（直列 → 並列、-150 s 前後）
3. A2（貼り付けを逆写像にする、-60 s 前後）
4. A9・A11・A12・A25（S の整理）
5. A4・A5（帯だけ掃引、GrabCut の再利用）
6. A3-a/c（fillDepth・planes・枚数）→ A3-b（carve をやめる）は Harness の A/B（eval_mm の A/B/H/E と実寸の断面）後
7. A10（デッドコード削除）・A14・A15・A16・A17（整理。挙動不変を確認して）
8. A18・A21(3)（形が変わる設計変更。HANDOFF の「評価の盲点（交わりは定義上どの輪郭とも合う）」に従い断面と実寸で判断）

見込み: A1+A2+A6 だけで 485 s → 約 240 s（-50%）、A3-b・A4・A5 を足すと約 170 s。

## 3. 静止画・動画の撮影との関係（用途の違いの確認）

- 仕上げは静止画のアルゴリズムを形に使っていない（HANDOFF の決定どおり形はプレビューの BA、静止画は貼り付けだけ）。この監査もその決定は崩さない。
- 例外として静止画が関わるのは ScanStillFix（姿勢の補正と LUT）と texHi（貼り付けの高解像度）で、A1・A2・A8・A19 は静止画の取り込み側の効率と取りこぼしの話。
- 動画（プレビューのコマ）側: Tsdf と depth/ScanRefine は撮影中と仕上げの両方で使う（Tsdf.integrate は撮影中 14 ms/枚、仕上げは別の Tsdf を作る）。仕上げの TSDF を A3-b で消しても、撮影中の TSDF と publishPoints（点群の色分け）には影響しない。
- 撮影中の点（160×90 の ARCore 深度）と仕上げの深度（ZNCC）は目的が違う（前者は被覆の目安、後者は芯）。A3-d まで行く場合のみ撮影中の点を仕上げの芯に使う案が出るが、cm 級の誤差（HANDOFF「未対応」）で不採用が妥当。
