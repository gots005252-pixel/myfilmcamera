# HANDOFF（3D スキャン）— 2026-12-20 v0.87.1（AF・ブリージング・シャッター速度。実機の確認待ち）

経緯：notes/history_scan3d.md（v0.77〜v0.80）、v0.81〜v0.86 の詳細はこのファイルの git 履歴、監査は notes/audit_*.md。
進め方：main に push → CI（build.yml）→ release debug-latest の APK を gh api で取り、チャットにファイルで添付。
手元の再現：`tools/scan3d/build.sh` → Harness（tools/scan3d/README.md、実機と同じ ScanFinish.run）。試験データは利用者の zip（Scan_20261220_091358）。

## 現状
- 目標：1990 年代 CG 程度、許容 3 mm。Pixel 9a の ARCore＋フォトグラメトリ。試験の物：黒いスピーカー 136×114.5×189 mm
- v0.86.0：形は 6 面の箱（ScanPlanes）＋前面の凹凸（ScanRelief）。数値は良いが、前面がくしゃくしゃ・網の模様がねじれる（見た目は v0.85.0 より悪い）
- 利用者の方針：三角形を極限まで増やして形を出す。平らな面が凹凸に見えるならセンサー・レンズ・反射の原因を潰す

## 平らな面が凹凸に見える原因（notes/flat_error_091358.md、道具 tools/scan3d/relief/pairs.py・faces.py・faceana.py・floor.py・bares.py）
- 姿勢：同じ組を床で測ると 0.03〜0.7 px（1〜2 mm）でそろう → 主因ではない
- レンズ k1・k2 の残り ≤0.1 px、ローリングシャッター p90 0.36 px → 小さい
- 主因：照合の取り違え。前面は映り込みと網の繰り返し模様（見る向きの差が大きい組ほど悪い）、側面・天面は無地
- 面ごと（模様の強さ≥6 の画素だけ）：背面 37% で 0.7 mm、側面 7〜11% で 0.7〜1.3 mm（他は 25〜33 mm）、天面 41% で 1.0 mm（p90 12 mm、天井の照明の映り込み）
- 方針案（利用者の承認待ち）：模様のある画素だけ照合で 1 mm 間隔の細かい面、無地は輪郭の平面のまま、前面・天面は映り込みの画素を外す

## v0.87.1（実機の確認待ち）※v0.87.0 のピント固定は撮影に支障があり利用者が却下
- プレビュー：中央 30% だけを見る連続 AF（CONTINUOUS_VIDEO）。露出は自動で測って 1/333 s 以下に固定してから ARCore を始める（lockPreview）
- 静止画：距離から決めたピント（見えている面の手前〜中心のディオプター平均）を手動で送り、captureBurst の 2 枚目を本番に。LENS_STATE が MOVING なら数える
- ブリージング：ScanBreath（仕上げの Source を包み、画像ごとに主点中心で 1/(1−f·D) の比に拡大縮小。基準は写真のピントの中央値）。f は端末の焦点距離（shutter の lensMm）、Harness は -Ds3d.breath=f[m]（0 で切る）
- 静止画のぶれ見積もりが FHD 1.5 px を超えるときは撮らない
- 確認：scan.json の shutter（moving の数）、photos の focusD、stills の focusDiopter のばらつき、仕上げの log の breath 行、faceana.py の誤差を 091358 と比べる
- 未検証：静止画の主点がプレビューと同じ割合か、係数 f が実機に合うか（BA の fx と focusD の相関で確かめる）

## 前回の調べ（ピントの精度と手ぶれ、2026-12-20）
データ（091358）：
- ピント：ScanSharedCamera.common() が CONTROL_AF_MODE_CONTINUOUS_PICTURE、ARCore も Config.FocusMode.AUTO（ScanActivity.kt:244）。
  静止画のピント位置 0.26〜0.60 m（p10〜p90、最短 0.12・最長 0.80 m）、隣の写真との差 p90 1.34 D。物までは 0.42〜0.46 m。
  ピントが動くと画角も変わる（調整では fx を全写真で 1 つに固定）。BA では位置と区別できない（±1% ≒ 距離 ±4 mm）
- 手ぶれ：プレビューの露出 10 ms、blurPx p50 3.4・p90 3.8（scan.json）。回転 p50 7.9°/s・p90 12.6°/s、移動 p50 5 cm/s。静止画は 4 ms・ISO 770〜1900
やること（案）：
1. AF：撮影の開始時に物（箱の中心）へ 1 回合わせて固定（CONTROL_AF_MODE_OFF＋LENS_FOCUS_DISTANCE、または AF_TRIGGER 後に固定）。
   ARCore は Config.FocusMode.FIXED を試す。固定した値を scan.json に記録。ピントの合う距離の目安（0.30〜0.40 m）と案内を合わせる
2. シャッター速度：プレビュー・静止画とも上限を決める（目安：ぶれ ≤1 px@960 → 8°/s で 2 ms 前後）。ISO の上限とノイズの兼ね合いを
   ScanShutter.split で調整。ぶれ（ScanGuide.blurPx）が大きい写真は撮らない・案内で止める
3. 確認：実機で 1 回撮り、stills.json の focusDiopter のばらつき・blurPx・ノイズ、faceana.py の誤差を前と比べる

## 決定事項（理由）
- 形はプレビュー（同時調整の姿勢）で作る。静止画は貼り付けと輪郭の合わせ直しだけ（静止画で形は悪化した）
- 黒い面は深度が出ない → 形は輪郭の交わり＋実測で削る。区切り（追跡の飛び）は捨てずに同時の調整でつなぐ
- HDR・LED の ToF・マイクの反響・ピント位置の距離は却下。ChArUco 板（ノート PC 表示、1 マス 24.2 mm）は採用・検出に OpenCV
- 場を彫って面を作り直す案は不採用（減らし 3000 で前面ががたがた）

## 未解決
- v0.86.0 の見た目の破綻（前面のとげ・網のねじれ・縁の緑の筋）。上の「方針案」で作り直す予定
- 仕上げの写真 90 枚は番号順に均等。側面は正面寄りの写真が 8〜10 枚で組が 4〜9 しか取れない
- 仕上げ時間（実機 680 s）。効率化は精度の後
