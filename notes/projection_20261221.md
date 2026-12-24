# 部品の模型に写真を投影（2026-12-21 夜）
道具 tools/scan3d/primitive/project/、表示 notes/speaker_projected_20261221.html
1. `dump.js`（node、three 0.128）：speaker_primitives_3d の模型を parts.json（模型座標 mm、x 右・y 上・z 手前、前面 0）に書き出す
2. `bake.py`：xatlas で UV（2213×2257）→ 各画素の 3D 点 → Harness の精密姿勢 91 枚ごとに zbuf.c で奥行き画像、遮り・輪郭 20 px・6 mm 超の段のそばを除外、重み cos²×近さで上位 24 標本
3. `finish.py`：明るさ順で累積 25〜55% ＝拡散色、75〜95% − 拡散＝映り込み、黒い樹脂の面で 1 次の球面調和の照明を当てて割る（残差 sd 0.86 と大きい→弱め、0.5〜2 に制限）
- 座標の対応：模型 x → 箱の u0 + x（鏡写しではない。写真と並べて確認 notes/projected_vs_photo_20261221.jpg）
- 映り込み÷拡散：箱・円弧・金具 2.5〜5、ラベル・背板 0.7〜1.2 → 艶の有無が部品で分かれる。網のドームに照明の点（notes/projected_spec_20261221.jpg）
- 残り：背面の黒い V はケーブル（模型にない遮り）。ホーンの口・網の縁は形の誤差で色がにじむ。どの写真にも写らない面は部品の中央値で埋めた
