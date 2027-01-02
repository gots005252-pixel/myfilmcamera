# myfilmcamera：分担と共通ルール（全担当が最初に読む）

始め方：利用者が「myfilmcamera 4 画像認識の続き」のように番号を言う。読むのはこのファイルと、枝 `team` の自分の担当メモだけ：
`git fetch origin team && git show origin/team:roles/4.md`（番号がなければ 1 統括）。古い HANDOFF.md と notes/ は、メモが指す節だけ grep で読む。

担当はアルゴリズム毎（2027-01-02 に工程毎から変更。旧番号との対応は各メモの 1 行目）。

| 担当 | 範囲 | 持ち場（app/src/main/java/com/myfilmcamera/） |
|---|---|---|
| 1 統括・共通の計算 | 統合・仕様と役割の変更・採点と合否・main 反映・APK、共通の計算（ベクトル・凸包・補間・ぼかし・縮小・OpenCV の入口） | scan3d の ScanRefine ScanFinish ScanParams Geometry ScanImg ScanWorkService、CI、tools/scan3d の Harness・backtest.py |
| 2 撮影基本 | 写真・動画・手ブレ・音声・編集・ギャラリー | scan3d 以外の全部 |
| 3 3D 撮影の操作と表示 | ARCore・AF・シャッター・案内・表示・画像審査 | ScanEngine ScanActivity ScanGl ScanSharedCamera ScanGuide ScanShutter ScanFocus ScanDiag ScanLibrary YuvCopy |
| 4 形の当てはめ | 線・楕円・平面・床・回転体・円柱・箱（撮影中も仕上げも） | ScanLive ScanLiveMap ScanArcs ScanAxis ScanSpine ScanFace ScanSurf ScanForms ScanLathe ScanCylinder ScanBox ScanOuter ScanRound ScanFront ScanPlanes ScanFloor |
| 5 特徴点・照合・位置決め | 特徴点の抽出（撮影中も仕上げも）・照合・追従・三角点網・位置の調整・最小二乗 | ScanSift ScanOrb ScanMatch ScanTri ScanTrack ScanBA ScanJointBA ScanGrade ScanNet ScanStillFix ScanIsland ScanBreath ScanBoard ScanBoardDetect |
| 6 写真どうしの相関 | 奥行き・凹凸・透ける層・地面の見通し | ScanStereo ScanDepth ScanCap ScanRelief ScanDetail ScanVeil ScanGround |
| 7 領域分け・輪郭 | 切り抜き・輪郭の交わり・色の見分け・膜・札・網・反射と影 | ScanCut ScanSil ScanEdgeHull ScanHue ScanPeel ScanObject ScanCard ScanLattice ScanGloss |
| 8 立体・貼り付け・出力 | 場・面の取り出し・三角形の削減・写真の貼り付け・色・札の絵・出力 | Tsdf SurfaceNets ScanField ScanKrig ScanSimplify ScanTexture ScanPlate ScanBake ScanPaint ScanSign ScanPhoto ScanExport |

## 守ること
1. 持ち場の外のファイルは直さない。必要なら相手のメモの「依頼」に 1 行書く（何を・なぜ・根拠の数値）。急ぐ 1〜2 行の修正だけは統括の了解で可
2. 担当どうしの受け渡し（公開関数の引数・型、ScanRefine の工程の順番、ScanImg・Mesh・Tsdf・Pose）を変えるのは統括だけ
3. 1 担当 1 枝（例 `r4-角柱`）。main から切り、main へは入れない。終わったらメモの「統括へ」に、枝名・何が良くなるか・自分で測った前後の値を書く
4. 合否は統括が決める。統括は全記録（F・R・A・S・M）で前後を比べ、NCC の 0.01 前後の差は判断に使わない。結果を変えない整理は出力のバイト比較
5. 計算を新しく書く前に、共通（Geometry・ScanImg）・同じ担当の範囲・OpenCV（APK に 4.10）の順で同じ物がないか見る。重複の一覧は枝 `team` の notes/algo/algo.md。効果のない案は入れない。やめた理由をメモに 1 行残し、くり返さない
6. 同時に動かすのは 2 担当まで。つながりの強い 6・7・8 と、4・5 は、できるだけ同時に動かさない
7. 引き継ぎメモは 40 行以内で上書き（追記しない）。数値の表・経緯は枝 `team` の notes/ に置いて指すだけにする。`team` への push は文書だけなので直接でよい（push の前に pull --rebase）
8. 512 MB で落ちないこと。CI の dex 検査と ART の検証を必ず通す
9. この公開リポジトリに室内の写る写真を置かない。記録は非公開の 1tokan/scan-data（README に取り方）

## 目標
Pixel 9a だけで、許容誤差 3 mm・1990 年代の CG 程度。点群ではなく、認識しやすいプリミティブと連続面（ベクタ）へ。
