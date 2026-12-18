# HANDOFF（3D スキャン）— v0.81.0 2026-12-18

経緯の詳細は notes/history_scan3d.md（v0.77〜v0.80）、監査は notes/audit_*.md。

## 進め方
- 作業は main に push → CI（build.yml）→ release debug-latest の APK を gh api で取り、チャットにファイルで添付
  （v0.80.0 は枝 floor-fix-0.79.2 にだけあり main は 0.79.1 のままだった。v0.81.0 で main に戻した）
- 手元の再現：`tools/scan3d/build.sh` → Harness（tools/scan3d/README.md）。**実機と Harness は同じ ScanFinish.run を通る**（v0.81.0）
- 評価：形は `eval_box.py`（実寸の箱）・`fitfree.py`、面の壊れは `MeshToolKt`（縁の辺・3 枚以上の辺・向き・面積）

## 目標と現状
- 目標：1990 年代 CG 程度（数千ポリゴン＋写真テクスチャ）、許容 3 mm。Pixel 9a の ARCore＋フォトグラメトリ（LiDAR なし）
- 試験の物：黒いスピーカー 136×114.5×189 mm（角の丸み約 4 mm、前面に突起、裏にケーブル）
- 仕上げ（ScanFinish）：特徴点→照合→ScanBA→同時の調整（ScanJointBA）→歪み取り・静止画の補正→明るさ合わせ→床・おおよその形→
  ScanRefine.run（深度・carve は初期値→輪郭の交わり ScanSil.hull/field→高解像度の合わせ直し ScanEdgeHull→ステレオで削る ScanCap→
  場をならす→Surface Nets→減らし 3000 三角形→貼り付け）

## v0.81.0（2026-12-18）
### 実機 Scan_20261218_201239（v0.80.0）の破綻の原因
形の寸法はほぼ前と同じ（幅 132〜133・高さ 188 mm）だったが、模型の面に穴・裏返り・しわが出た。原因は面の作り方の 3 つの不具合：
1. **穴**：writeField が |値| ≥ 3 ボクセル（4.5 mm）のボクセルを書かなかった。v0.80.0 の削り（ScanCap の min）・合わせ直し（ScanEdgeHull の max）で
   場が急に変わる所では面の両側が欠け、Surface Nets がその升を飛ばした → 側面全体に穴（縁の辺 2723、高さ 5〜200 mm）
2. **裏返り**：Surface Nets が三角形の向きを「頂点の勾配」で三角形ごとに決めていた → 勾配の乱れる所で隣と向きが食い違う
3. **しわ**：輪郭の交わりの筋・削りの円盤の境で、符号が 1 ボクセルおきに入れ替わる所が多く、3 枚以上が共有する辺が 796。
   減らし（ScanSimplify）がその周りを縮められず 3000 三角形に届かず（7588）、折れた三角形が残って面積が +23%、裏向きが面積の 8%
### 修正
- writeField：符号が変わるボクセルとその 26 近傍は必ず書く（±0.998）。面の前に場をガウス σ 1 ボクセルでならす（FIELD_SIGMA_VOX）
- Surface Nets：向きは「中→外の辺の向き」で決める（全体で一貫）。四角形は短い対角で切る。球と空洞の自己試験（MeshToolKt sphere）で確認
- 結果（Harness、201239）：縁の辺 2723→0、3 枚以上の辺 796→11、向きの食い違い 0、減らし 3000 三角形（面積 ±1%）。
  寸法は変わらない（前面を除く |誤差| p90 6.7→6.9 mm、幅 132.9・奥行 118.6・高さ 188.0）
### 整理（矛盾・重複・無駄）
- ScanFinish.kt を新設：実機（ScanEngine.refine）と Harness が別々に持っていた仕上げの手順を 1 つに。読み込みだけ Source で差し替え。
  これまでのずれ：Harness は静止画を常に半分で読む（貼り付けの解像度が実機と違う）、記述子を残す組が違う、床の余白の定数が別
- 定数を ScanFinish に集約（上限 90 枚が MAX_REFINE_PHOTOS と _MULTI で二重だった）。ScanEngine から仕上げの定数を削除
- 到達しない分岐を削除：HULL_SHAPE・FIELD_SHAPE・REFINE_MASKS（常に true）、ScanSil.lastGrow（書くだけ）。writeSolid は writeField を通す
- Harness の古い切り替え（transfer・balanced・nogain など）を廃止。tools/scan3d/build.sh でコンパイル（README の手書きのファイル一覧は古かった）
- tools/scan3d/__pycache__ をリポジトリから外し .gitignore に

## 決定事項（理由）
- 形はプレビュー（同時調整の姿勢）で作り、静止画は貼り付けと輪郭の合わせ直しだけ（静止画で形は 2.25 mm と悪化）
- 黒い面は深度が出ない → 形は輪郭の交わり＋実測（調整の点・法線に沿ったステレオ）で削る
- 区切り（追跡の飛び）は捨てずに全部を同時の調整でつなぐ
- HDR は足さない（黒つぶれは誤差の主因でない）。LED の ToF・マイクの反響・ピント位置の距離は却下

## 未解決・次の一手
1. **幅が両側で 1〜1.6 mm 細い**（201239：+W −1.1、−W −1.6 mm、幅 132.9／136）。v0.80.0 の 233852・213327 も 134 前後で同じ向き。
   どの段（GrabCut の交わり／ScanEdgeHull／ScanCap）で細るかを -Ds3d.edge=0 と比べて切り分ける
2. 前面（突起・網）の面がでこぼこ（ScanCap の局所の平面の円盤）。評価からは外しているが見た目に出る
3. 仕上げ時間：実機 680 s（ScanEdgeHull 209 s、貼り付け 103 s、BA 96 s）。効率化は精度の後
4. 撮影の案内：天面の高さから物全体が画面に入る写真を促す。床の傾き 0.3〜0.6°
