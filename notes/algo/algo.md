# アルゴリズムの重複と OpenCV の点検（2027-01-02、r1-plants ef197cf で確認。アプリは未変更）

## 1. OpenCV（4.10.0、APK に入っている）の使われ方
- 使う：撮影中だけ。ScanLive（LSD・Canny・findContours・goodFeaturesToTrack・cornerSubPix・ORB）、ScanOrb（ORB）、ScanBoardDetect（ChArUco）
- 使わない：仕上げの全部（特徴点・照合・プリミティブ・奥行き・切り抜き・貼り付け）
- 理由は v0.61.0 で APK 21 MB を削るために外したこと。v0.82.0 で戻したので、この理由はもう無い。残る理由は手元の試験（Harness）が OpenCV 無しの JVM で動くこと

### 特徴点の実測（5 記録 × 6 枚、幅 1280、contrast 0.02、PC 1 スレッド。SiftBench.kt・cmp.py・more.py）
隣の写真 5 組の合計。一致＝比率 0.8 の相互一致、正しい組＝MAGSAC 1 px
| 記録 | 自前 正しい組/一致 | OpenCV（2 倍拡大の段なし） | OpenCV（既定＝2 倍拡大あり、上限 5000 点） |
|---|---|---|---|
| F | 1714/1920 (89 %) | 1937/2157 (90 %) | 3326/3415 (97 %) |
| M | 525/631 (83 %) | 533/645 (83 %) | 961/1129 (85 %) |
| S | 395/468 (84 %) | 387/458 (84 %) | 704/811 (87 %) |
| R | 7367/7856 (94 %) | 7923/8404 (94 %) | 8905/9356 (95 %) |
| A | 1451/1743 (83 %) | 1665/1902 (88 %) | 2080/2231 (93 %) |
- 自前の SIFT は正しく作られている（拡大の段を除けば OpenCV とほぼ同じ）。差は 2 倍拡大の段
- PC の時間：自前 123〜324 ms、OpenCV 217〜325 ms（中央値。拡大で 4 倍の画素を扱う）。ガウスぼかし 1 回は 6〜14 → 約 2 ms
- 実機の自前：特徴点 47.0 s（S）・78.8 s（M）／90 枚・6 スレッド（当時の版、読み込み・弱い点を含む）。実機の OpenCV は未測定
- 照合は自前のまま：三角網とエピポーラ線で範囲を絞るので、総当たりの BFMatcher より理にかなう（総当たり 1 組 83〜1497 ms）
- 未確認：正しい組が増えて撮影位置・模型が良くなるか。点が増えると照合と調整の時間も増える

## 2. 同じ種類の計算（実装の数）
| 計算 | 今ある所 | まとめ方 |
|---|---|---|
| 特徴点 | ScanSift（仕上げ）、ScanOrb（追従）、ScanLive.features（代表コマ） | 撮影中の 2 つを 1 回の検出に。仕上げは SIFT |
| 線分 | LSD（ScanLive）、ScanCylinder.segments（自前の LSD 風） | LSD に |
| ぼかし | ScanSift・ScanLathe・ScanVeil・ScanLattice・ScanHue・ScanForms・ScanPlate・ScanRelief（8） | 端の扱いが違う物がある。GaussianBlur／boxFilter。穴のある表（ScanPlate・ScanRelief）は残す |
| 補間・半分の縮小 | bil×3・bilinear・sample・lin、half×2 | 1 つに |
| 広げる・縮める、塗りつぶし | ScanSil、ScanVeil | morphologyEx・connectedComponents |
| 切り抜き | ScanCut（grabCut の移植、314 行） | Imgproc.grabCut |
| 写真どうしの相関で高さを探す | ScanStereo・ScanDepth・ScanCap・ScanRelief・ScanDetail・ScanVeil・ScanGround（7） | 「面と向きと高さの列を渡すと相関を返す」核を 1 つ。OpenCV に同じ物は無い（SGBM は 2 枚用で、前に不採用） |
| 姿勢の計算 | ScanStillFix.register・ScanIsland.fit・ScanTrack.solve | 前の 2 つは solvePnPRansac（USAC）の候補。ScanTrack は重力を使う 4 自由度なので残す |
| 平面 | ScanSurf・ScanPlanes・ScanCap・ScanGround・ScanFloor・ScanForms（6） | 最小二乗の核を 1 つ |
| 回転体・円柱 | 撮影中：ScanAxis・ScanForms・ScanSurf、仕上げ：ScanLathe・ScanCylinder・ScanRelief.revolve・ScanFront | 輪郭との一致は ScanLathe.sample で共通化済み。軸の候補出しを 1 つに |
| 凸包 | ScanFloor・ScanForms・ScanFloorHull（ScanLathe の中） | 1 つに |

## 3. いちばん大きな重複：撮影中のプリミティブが仕上げに渡っていない
- ScanLiveMap・ScanForms・ScanSurf・ScanAxis・ScanFace・ScanSpine の結果は、画面の表示と surfaces.txt だけ。ScanFinish.Input に入れる所が無い
- 仕上げは ScanOuter（箱）・ScanLathe（回転体）・ScanCylinder（円柱）が写真から探し直す。仕上げが使うのは ScanSurf の unit・crossD と ScanForms.Bar の型だけ
- 仕様（notes/spec_capture_primitives.md）の狙いは撮影時点で見いだすことなので、軸・円・面を仕上げの候補（最初の仮説）として渡すのが筋。採否は今の検査（輪郭・陰影・地面）で決める

## 4. アルゴリズム毎の区分（2027-01-02 に利用者の承認で決定。正は CLAUDE.md）
| 番号 | 区分 | ファイル |
|---|---|---|
| 1 | 統括・共通の計算 | ScanRefine ScanFinish ScanParams Geometry ScanImg ScanWorkService ＋新しい共通（ぼかし・縮小・補間・形態・最小二乗） |
| 2 | 撮影基本 | scan3d 以外 |
| 3 | 3D 撮影の操作と表示 | ScanEngine ScanActivity ScanGl ScanSharedCamera ScanGuide ScanShutter ScanFocus ScanDiag ScanLibrary YuvCopy |
| 4 | 形の当てはめ（線・楕円・平面・回転体・箱） | ScanLive ScanLiveMap ScanArcs ScanAxis ScanSpine ScanFace ScanSurf ScanForms ScanLathe ScanCylinder ScanBox ScanOuter ScanRound ScanFront ScanPlanes ScanFloor |
| 5 | 特徴点・照合・位置決め | ScanSift ScanOrb ScanMatch ScanTri ScanTrack ScanBA ScanJointBA ScanGrade ScanNet ScanStillFix ScanIsland ScanBreath ScanBoard ScanBoardDetect |
| 6 | 写真どうしの相関（奥行き・凹凸） | ScanStereo ScanDepth ScanCap ScanRelief ScanDetail ScanVeil ScanGround |
| 7 | 領域分け・輪郭 | ScanCut ScanSil ScanEdgeHull ScanHue ScanPeel ScanObject ScanCard ScanLattice ScanGloss |
| 8 | 立体・貼り付け・出力 | Tsdf SurfaceNets ScanField ScanKrig ScanSimplify ScanTexture ScanPlate ScanBake ScanPaint ScanSign ScanPhoto ScanExport |

## 5. 進める順（案。2027-01-02 の結果は roles/1.md・4.md・5.md）
1. 結果を変えない統合：補間・凸包・縮小・平面の核（出力のバイト比較）
2. SIFT を OpenCV に：2 倍拡大あり・なしを 5 記録で採点。実機の時間とメモリ（拡大した段は Java の 512 MB の外だが、1 枚あたりが大きいので同時に動かす数を絞る）も測る
3. 切り抜き・線分・ぼかしを OpenCV に（記録ごとに前後を採点）
4. 撮影中の軸・円・面を仕上げの候補に渡す
5. 相関の核を 1 つに（時間の大半なので最後に慎重に）
- 前提：手元の Harness で OpenCV を動かす手段。この環境からは Maven Central が遮断。CI なら取れる見込み（未確認）

## 6. 進み（2027-01-02）
- ① 済み（枝 r1-algo）：ベクトルの計算（cross・unit・len・dist）・凸包 3→1・補間 bil 2→1 を Geometry に、最小固有ベクトル 4→1 を ScanBA.minEigen に
- ① でまとめなかった物：ぼかし・半分の縮小・広げる縮める（端の扱い・丸めが違い、結果が変わるので ③ で）、ScanPlanes.smallestEig（逆反復。まとめると末尾の桁が変わる）、ScanField の凸包（整数の升）
- 比べ方：notes/run/five.sh で 5 記録を前後とも流し、cmpr.sh
