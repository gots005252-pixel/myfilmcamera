# リリース版は R8 で縮める（build.gradle.kts の isMinifyEnabled）。今のところ追加の keep は要らない。

# v0.124.0：R8 が分けた関数を 1 つに戻すと、2 つ組（double）のレジスタを崩した命令になり、実機で VerifyError になる。中へ展開させない
-keep,allowobfuscation,allowshrinking class com.myfilmcamera.scan3d.ScanImg$Companion$Warp { *; }
