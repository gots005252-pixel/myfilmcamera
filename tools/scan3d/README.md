# scan3d の手元での再現

利用者の zip（Scan_<日時>/：scan.json、photos/）から、実機と同じ順に仕上げを流す JVM の main。

```
L=/opt/gradle-8.14.3/lib
CP=$L/kotlin-compiler-embeddable-2.0.21.jar:$L/kotlin-stdlib-2.0.21.jar:$L/kotlin-reflect-2.0.21.jar:$L/trove4j-1.0.20200330.jar:$L/annotations-24.0.1.jar:$L/kotlinx-coroutines-core-jvm-1.6.4.jar
S=app/src/main/java/com/myfilmcamera/scan3d
java -cp $CP org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-reflect -no-stdlib -nowarn -module-name app \
  -cp $L/kotlin-stdlib-2.0.21.jar -d /tmp/s3d $S/Geometry.kt $S/Tsdf.kt $S/SurfaceNets.kt $S/ScanExport.kt $S/ScanParams.kt \
  $S/ScanGuide.kt $S/ScanBA.kt $S/ScanRefine.kt $S/ScanSil.kt $S/ScanSift.kt $S/ScanMatch.kt $S/ScanFloor.kt $S/ScanCut.kt $S/ScanSimplify.kt $S/ScanTexture.kt $S/ScanPhoto.kt $S/ScanShutter.kt $S/ScanStillFix.kt $S/ScanKrig.kt tools/scan3d/Harness.kt
java -Xmx5g [-Ds3d.still=transfer|fix] -cp /tmp/s3d:$L/kotlin-stdlib-2.0.21.jar com.myfilmcamera.scan3d.HarnessKt <Scan_dir> <out_dir> [floor|nofloor] [baonly|x] [balanced|uniform] [gain|nogain]
```

出力：textured.glb・atlas.png（v0.67.0 の保存形式）、model.glb・model.ply（世界の座標のまま）、ba.bin（調整の 3D 点、float32 の x,y,z）、poses.txt（調整後の姿勢）。2 コアで約 2 分。

## バックテスト（v0.76.8）

仕上げに使わなかった写真（取り置き）に、できた模型を描いて重ね、ずれを測る。Harness の出力ごとに：

```
python3 -I tools/scan3d/backtest.py <Scan_dir> <out_dir> 40 [--save] [--also=<比べる別の出力>...]
```

指標（中央値）：edge_px（輪郭と写真のエッジの距離 px@960）、dE_raw / dE_gain（色の差、明るさ合わせ前後）、ncc（模様の相関）、crush / clip（黒つぶれ・白とびの割合）。
比べるときは --also で互いの使用写真を外し、同じ取り置きで測る。--save で 写真｜模型｜重ね の画像を out_dir/backtest/ に出す。
Harness の 5 番目の引数は既定が uniform（撮った順に等間隔、アプリと同じ）、balanced で旧方式。

## 静止画（v0.77.0）

`-Ds3d.still=transfer` は v0.76.8 の実機と同じ（ARCore の差で姿勢を移す）、`fix` は ScanStillFix（姿勢・色を直し、直せなければプレビュー）。無しはプレビューだけ。zip の stills.json・stills/ を使う。

## mm の評価（v0.77.1）

`python3 -I tools/scan3d/eval_mm.py <Scan_dir> <out> 200 --split=odd`（Harness の出力に obs.txt・intr.txt が要る）。試作：sdfhull.py（連続値の交わり）、krig.py（クリギング）。

## v0.80.0：同時の調整・高解像度の輪郭・実測で削る

- Harness の切り替え：`-Ds3d.joint=0`（同時の調整を使わない）、`-Ds3d.edge=0`（高解像度の輪郭と実測で削るのを使わない）、
  `-Ds3d.dumpst=<file>`（ステレオの標本）、`-Ds3d.dumpmesh=<glb>`（合わせ直した交わりの面）、`-Ds3d.stopafterstill=1`（静止画の補正まで）。
  `srcposes.txt`（形に使った画像と姿勢）を書き出す
- 実寸との比較（箱の形の物）：`python3 eval_box.py <model.glb> <floorY> [--front=x,z] [--recess=mm] [--W --D --H --r]`
  実寸（幅×奥行×高さ、角の丸み r）の箱を当てはめ、面ごとの符号つき距離（+ が外）と、前面を除いた |誤差|、箱→模型の距離（REV）を出す。
  `--front` は前面の向き（世界の x, z）。前面（突起）と裏板の縁の帯は評価から外す
- `fitfree.py <model.glb> <floorY>`：寸法を自由にした箱の当てはめ（幅・奥行・高さ）
- `proto/`：Python の試作（sfm.py＝全部の組の照合と Schur の LM、esvh.py＝輪郭の合わせ直しと交わり、mvs_refine.py＝法線に沿ったステレオ、
  heightcap.py・pointcap.py＝実測で削る、boxfit2d.py・edgeres.py＝実寸の箱と写真の輪郭の残差を写真・区切り・画像の位置ごとに見る）
