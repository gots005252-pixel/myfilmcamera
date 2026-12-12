# scan3d の手元での再現

利用者の zip（Scan_<日時>/：scan.json、photos/）から、実機と同じ順に仕上げを流す JVM の main。

```
L=/opt/gradle-8.14.3/lib
CP=$L/kotlin-compiler-embeddable-2.0.21.jar:$L/kotlin-stdlib-2.0.21.jar:$L/kotlin-reflect-2.0.21.jar:$L/trove4j-1.0.20200330.jar:$L/annotations-24.0.1.jar:$L/kotlinx-coroutines-core-jvm-1.6.4.jar
S=app/src/main/java/com/myfilmcamera/scan3d
java -cp $CP org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-reflect -no-stdlib -nowarn -module-name app \
  -cp $L/kotlin-stdlib-2.0.21.jar -d /tmp/s3d $S/Geometry.kt $S/Tsdf.kt $S/SurfaceNets.kt $S/ScanExport.kt $S/ScanParams.kt \
  $S/ScanGuide.kt $S/ScanBA.kt $S/ScanRefine.kt $S/ScanSil.kt $S/ScanSift.kt $S/ScanMatch.kt $S/ScanFloor.kt $S/ScanCut.kt $S/ScanSimplify.kt $S/ScanTexture.kt $S/ScanPhoto.kt tools/scan3d/Harness.kt
java -Xmx5g -cp /tmp/s3d:$L/kotlin-stdlib-2.0.21.jar com.myfilmcamera.scan3d.HarnessKt <Scan_dir> <out_dir> [floor|nofloor] [baonly|x] [balanced|uniform] [gain|nogain]
```

出力：textured.glb・atlas.png（v0.67.0 の保存形式）、model.glb・model.ply（世界の座標のまま）、ba.bin（調整の 3D 点、float32 の x,y,z）、poses.txt（調整後の姿勢）。2 コアで約 2 分。
