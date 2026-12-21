package com.myfilmcamera.scan3d

/**
 * 3D スキャンの定数（引継書「3D スキャン機能の仕様」）。値は実機で決め直す前提の初期値。
 *
 * 対象ごとに範囲の箱・ボクセル・深度の遠さを変える。v0.55 で使うのは OBJECT だけ。
 * ROOM・GARDEN は、物体で精度を詰めたあとに広げるための置き場所（まだ画面から選べない）。
 */
enum class ScanTarget { OBJECT, ROOM, GARDEN }

data class ScanParams(
    val target: ScanTarget,
    /** 範囲の箱の一辺 [m] の下限・上限・既定 */
    val boxMinM: Float,
    val boxMaxM: Float,
    val boxDefaultM: Float,
    /** ボクセル＝箱の一辺 ÷ VOXEL_DIV を、この範囲に収める [m] */
    val voxelMinM: Float,
    val voxelMaxM: Float,
    /** 使う深度の範囲 [m]（近すぎ・遠すぎは誤差が大きい） */
    val depthMinM: Float,
    val depthMaxM: Float,
    /** 前に使ったコマからこれ以上動くか回ったコマだけ使う */
    val keyMinMoveM: Float,
    val maxVoxels: Int,
    /** 撮るときの距離の目安 [m]。深度は横 160 画素なので、1 画素の大きさ ≈ 距離 ÷ 117 */
    val bestDistMinM: Float,
    val bestDistMaxM: Float,
) {
    fun voxelFor(boxM: Float): Float = (boxM / VOXEL_DIV).coerceIn(voxelMinM, voxelMaxM)
    fun clampBox(boxM: Float): Float = boxM.coerceIn(boxMinM, boxMaxM)

    companion object {
        /** ぶれの上限 [px]。深度と色のずれをボクセル以下に抑える */
        const val BLUR_MAX_PX = 2.0f
        /**
         * ARCore の上向きと重力センサーの食い違いの上限 [°]。
         * v0.56.2 の実機で平均 1.56°・最大 9.2°、2° では 400 コマ中 74 コマを捨てた。
         * 重力センサーは動いている間に遅れて追いつくので 4° にする（追跡の破綻はもっと大きく食い違う）
         */
        const val GRAVITY_MAX_DEG = 4.0f
        /** v0.56.4：積み上げは 1 コマ 14 ms と速いので、間隔を 3 cm・5° から 1.5 cm・3° に詰めてコマを増やす */
        const val KEY_MIN_ROT_DEG = 3.0f
        const val VOXEL_DIV = 256f
        /** 切り捨て幅（ボクセル数）。深度の揺れを吸収する */
        const val TRUNC_VOXELS = 4f
        /** 深度の確からしさ（0〜1）がこれ未満の画素は使わない */
        const val CONF_MIN = 0.5f
        /** 面への入射角の cos の下限（斜めから見た画素も少しは使う） */
        const val COS_MIN = 0.2f
        /** 1 ボクセルの重みの上限。古い観測に縛られすぎない */
        const val WEIGHT_MAX = 64f
        /** 隣の画素と深度がこれ以上違う画素は、物の縁の「浮いた点」として捨てる（割合と、ボクセル数の大きい方） */
        const val EDGE_JUMP_RATIO = 0.03f
        const val EDGE_JUMP_VOXELS = 3f
        /**
         * 面を取り出すときの重みの下限。重み＝確からしさ × 入射角の cos の和なので、1.5 はおおむね 2 回以上見えた所。
         * v0.58.0 の実機（黒いスピーカー）で、1 回しか見えていない誤った面が箱の中を雲のように埋めていた
         */
        const val EXTRACT_MIN_WEIGHT = 1.5f
        /** 写真を撮るときのぶれの上限 [px]（FHD の画素で）。端末がほぼ止まった瞬間だけ撮る */
        /** 写真のぶれの上限 [px、横 1920]、回転と移動の両方（v0.63.1：模擬で、横 1280 で 1.6 px 以下なら照合の数がほぼ最大、3 px で約 6 割） */
        const val PHOTO_BLUR_MAX_PX = 2.4f
        /** 三角形の数が全体のこの割合未満の塊は捨てる */
        const val SMALL_PART_RATIO = 0.01f
        /** v0.91.0：プレビューの流れを preview.mp4 に記録（試験用。部品の検出を手元で再生して確かめる） */
        const val RECORD_PREVIEW = true
        /** 撮った方向の升目：方位 12 × 仰角 5 */
        const val COVER_AZ = 12
        const val COVER_EL = 5
        /**
         * 仰角の段ごとに 1 升（30°）で欲しい写真の枚数（v0.86.0）。091358 は 73% が 20° 超の見下ろしで、前・背を正面寄りに写す写真が
         * 各 9 枚しかなく、凹凸の視差が取れなかった。0〜20° は 5 枚（1 つの面 90° に 15 枚）、20〜40° は 2 枚。0 は欲しい枚数なし
         */
        val COVER_NEED = intArrayOf(0, 5, 2, 0, 0)

        val OBJECT = ScanParams(ScanTarget.OBJECT, boxMinM = 0.2f, boxMaxM = 1.5f, boxDefaultM = 0.6f,
            voxelMinM = 0.003f, voxelMaxM = 0.008f, depthMinM = 0.15f, depthMaxM = 2.5f,
            keyMinMoveM = 0.015f, maxVoxels = 2_000_000, bestDistMinM = 0.30f, bestDistMaxM = 0.40f)
        val ROOM = ScanParams(ScanTarget.ROOM, boxMinM = 1.5f, boxMaxM = 6f, boxDefaultM = 4f,
            voxelMinM = 0.01f, voxelMaxM = 0.02f, depthMinM = 0.3f, depthMaxM = 5f,
            keyMinMoveM = 0.05f, maxVoxels = 4_000_000, bestDistMinM = 0.8f, bestDistMaxM = 2.5f)
        val GARDEN = ScanParams(ScanTarget.GARDEN, boxMinM = 4f, boxMaxM = 20f, boxDefaultM = 10f,
            voxelMinM = 0.02f, voxelMaxM = 0.05f, depthMinM = 0.5f, depthMaxM = 12f,
            keyMinMoveM = 0.10f, maxVoxels = 4_000_000, bestDistMinM = 1.5f, bestDistMaxM = 5f)
        /** 速さの目安：これを超えると追跡が切れやすい（角速度 [rad/s]・移動 [m/s]） */
        const val FAST_OMEGA = 0.6f
        const val FAST_SPEED = 0.30f

        // 追跡が外れたとき（v0.63.0）
        /** 戻ってから姿勢が落ち着くまで、深度も写真も使わない時間 */
        const val QUARANTINE_MS = 1000L
        /** 戻ったときの回転の食い違い（姿勢の差とジャイロの積分の角度の差）がこれを超えたら区切る */
        const val SEG_ROT_DEG = 15f   // v0.80.0：3 → 15（ARCore の小さな位置の補正で区切りすぎていた。区切りどうしは同時の調整でつなぐ）
        /** 1.5 s 以内に戻ったのに位置がこれ以上跳んだら区切る */
        const val SEG_MOVE_M = 0.08f
        /** これより長く外れていたら、確かめようがないので区切る */
        const val SEG_GAP_MS = 5000L

        fun of(t: ScanTarget) = when (t) { ScanTarget.OBJECT -> OBJECT; ScanTarget.ROOM -> ROOM; ScanTarget.GARDEN -> GARDEN }
    }

}
