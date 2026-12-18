# scan3d の手元での再現

利用者の zip（Scan_<日時>/：scan.json、photos/、stills.json、stills/）から、実機と**同じ関数**（ScanFinish.run）で仕上げを流す。
v0.81.0 から実機（ScanEngine.refine）と Harness は ScanFinish を共有し、違うのは画像の読み込み（Bitmap／ImageIO）だけ。

```
tools/scan3d/build.sh /tmp/s3d          # Android に依存しない scan3d と tools/scan3d/*.kt をコンパイル（約 30 s）
L=/opt/gradle-8.14.3/lib
java -Xmx5g -Ds3d.width=576 -cp /tmp/s3d:$L/kotlin-stdlib-2.0.21.jar com.myfilmcamera.scan3d.HarnessKt <Scan_dir> <out_dir>
```

- `-Ds3d.width=N`：仕上げの画像の幅。実機の diag の segments 行の `width` に合わせる（実機はヒープから 480〜720 を選ぶ）
- 出力：model.glb（減らす前の面、世界の座標）、textured.glb・atlas.png、floor.txt（床の高さ）、ba.bin、obs.txt・intr.txt（eval_mm 用）、poses.txt、srcposes.txt、used.txt。2 コアで約 5〜7 分
- 切り替え（端末では設定されない）：`-Ds3d.joint=0`（同時の調整なし）、`-Ds3d.edge=0`（高解像度の輪郭・実測で削るのをやめる）、`-Ds3d.prior=0`、`-Ds3d.ehskip=0`（合わせ直しで最小の 1 枚も使う＝v0.80.0）、`-Ds3d.max=N`（写真の上限）、
  `-Ds3d.still=0`（静止画を使わない）、`-Ds3d.dump=<dir>`（切り抜きの画像）、`-Ds3d.dumpst=<file>`（ステレオの標本）、`-Ds3d.dumpmesh=<glb>`（合わせ直した交わりの面）、
  `-Ds3d.dumpfield=<file>`（最終の場。MeshTool で面の取り出し〜減らしだけを数秒でやり直せる）
- v0.81.0 で廃止した引数：floor/nofloor・baonly・balanced・nogain・nofree・lowtex、`-Ds3d.still=transfer|fix`（常に fix）、`-Ds3d.shape=still`、`-Ds3d.seg=big`、`-Ds3d.keepdes`、`-Ds3d.krig=0`

## 面の品質（v0.81.0）

```
java -cp /tmp/s3d:$L/kotlin-stdlib-2.0.21.jar com.myfilmcamera.scan3d.MeshToolKt <field.bin> [out.glb]   # 取り出し→床→なめらか→減らし の各段
java -cp ... com.myfilmcamera.scan3d.MeshToolKt sphere                                                   # Surface Nets の向きの自己試験（球と空洞）
```
数えるもの：縁の辺（穴）、3 枚以上が共有する辺、隣と向きが食い違う辺、面積（減らしで増えたら折れ・しわ）。`-Ds3d.fsig=σ` で場のならしを変える。

## バックテスト（v0.76.8）

仕上げに使わなかった写真（取り置き）に、できた模型を描いて重ね、ずれを測る。Harness の出力ごとに：

```
python3 -I tools/scan3d/backtest.py <Scan_dir> <out_dir> 40 [--save] [--also=<比べる別の出力>...]
```

指標（中央値）：edge_px（輪郭と写真のエッジの距離 px@960）、dE_raw / dE_gain（色の差、明るさ合わせ前後）、ncc（模様の相関）、crush / clip（黒つぶれ・白とびの割合）。
比べるときは --also で互いの使用写真を外し、同じ取り置きで測る。--save で 写真｜模型｜重ね の画像を out_dir/backtest/ に出す。

## mm の評価（v0.77.1）

`python3 -I tools/scan3d/eval_mm.py <Scan_dir> <out> 200 --split=odd`（Harness の出力に obs.txt・intr.txt が要る）。試作：sdfhull.py（連続値の交わり）、krig.py（クリギング）。

## v0.80.0：同時の調整・高解像度の輪郭・実測で削る

- 実寸との比較（箱の形の物）：`python3 -I eval_box.py <model.glb> <floorY（floor.txt）> [--front=x,z] [--recess=mm] [--W --D --H --r]`
  実寸（幅×奥行×高さ、角の丸み r）の箱を当てはめ、面ごとの符号つき距離（+ が外）と、前面を除いた |誤差|、箱→模型の距離（REV）を出す。
  `--front` は前面の向き（世界の x, z）。前面（突起）と裏板の縁の帯は評価から外す
- `fitfree.py <model.glb> <floorY>`：寸法を自由にした箱の当てはめ（幅・奥行・高さ）
- `proto/`：Python の試作（sfm.py＝全部の組の照合と Schur の LM、esvh.py＝輪郭の合わせ直しと交わり、mvs_refine.py＝法線に沿ったステレオ、
  heightcap.py・pointcap.py＝実測で削る、boxfit2d.py・edgeres.py＝実寸の箱と写真の輪郭の残差を写真・区切り・画像の位置ごとに見る）
