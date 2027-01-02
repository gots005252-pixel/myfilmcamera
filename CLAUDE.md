# myfilmcamera：分担と共通ルール（全担当が最初に読む）

始め方：利用者が「myfilmcamera 4 画像認識の続き」のように番号を言う。読むのはこのファイルと、枝 `team` の自分の担当メモだけ：
`git fetch origin team && git show origin/team:roles/4.md`（番号がなければ 1 統括）。古い HANDOFF.md と notes/ は、メモが指す節だけ grep で読む。

| 担当 | 範囲 | 持ち場（app/src/main/java/com/myfilmcamera/） |
|---|---|---|
| 1 統括 | 統合・仕様と役割の変更・採点と合否・main 反映・APK | scan3d の ScanRefine ScanFinish ScanImg ScanParams Geometry、CI、tools/scan3d の Harness・backtest.py |
| 2 撮影基本 | 写真・動画・手ブレ・音声・編集・ギャラリー | scan3d 以外の全部 |
| 3 3D 撮影 | ARCore・追従・AF・シャッター・撮影中の表示・画像審査 | ScanEngine ScanActivity ScanGl ScanSharedCamera ScanTrack ScanOrb ScanGuide ScanShutter ScanFocus ScanLive ScanLiveMap ScanDiag ScanLibrary ScanWorkService YuvCopy |
| 4 画像認識 | プリミティブ・反射と影・層分け・領域分け | ScanArcs ScanAxis ScanSpine ScanFace ScanSurf ScanForms ScanLathe ScanCylinder ScanBox ScanOuter ScanRound ScanFront ScanCard ScanLattice ScanVeil ScanGloss ScanCut |
| 5 特徴点・撮影位置 | 抽出・照合・三角点網・位置の調整・床 | ScanSift ScanMatch ScanTri ScanBA ScanJointBA ScanGrade ScanNet ScanStillFix ScanIsland ScanBreath ScanFloor ScanBoard ScanBoardDetect |
| 6 面づくり・ベクタ化 | 奥行き・輪郭・穴埋め・ポリゴン・連続面 | ScanDepth ScanStereo ScanField Tsdf SurfaceNets ScanSil ScanEdgeHull ScanKrig ScanCap ScanGround ScanPeel ScanObject ScanDetail ScanRelief ScanPlanes ScanSimplify |
| 7 仕上げ | 写真の貼り付け・色・札の絵・出力 | ScanTexture ScanPlate ScanBake ScanPaint ScanSign ScanPhoto ScanExport |

## 守ること
1. 持ち場の外のファイルは直さない。必要なら相手のメモの「依頼」に 1 行書く（何を・なぜ・根拠の数値）。急ぐ 1〜2 行の修正だけは統括の了解で可
2. 担当どうしの受け渡し（公開関数の引数・型、ScanRefine の工程の順番、ScanImg・Mesh・Tsdf・Pose）を変えるのは統括だけ
3. 1 担当 1 枝（例 `r4-角柱`）。main から切り、main へは入れない。終わったらメモの「統括へ」に、枝名・何が良くなるか・自分で測った前後の値を書く
4. 合否は統括が決める。統括は全記録（F・R・A・S・M）で前後を比べ、NCC の 0.01 前後の差は判断に使わない。結果を変えない整理は出力のバイト比較
5. 効果のない案は入れない。やめた理由をメモに 1 行残し、くり返さない
6. 同時に動かすのは 2 担当まで。同じ工程でつながる 4 と 6 は、できるだけ同時に動かさない
7. 引き継ぎメモは 40 行以内で上書き（追記しない）。数値の表・経緯は枝 `team` の notes/ に置いて指すだけにする。`team` への push は文書だけなので直接でよい（push の前に pull --rebase）
8. 512 MB で落ちないこと。CI の dex 検査と ART の検証を必ず通す
9. この公開リポジトリに室内の写る写真を置かない。記録は非公開の 1tokan/scan-data（README に取り方）

## 目標
Pixel 9a だけで、許容誤差 3 mm・1990 年代の CG 程度。点群ではなく、認識しやすいプリミティブと連続面（ベクタ）へ。
