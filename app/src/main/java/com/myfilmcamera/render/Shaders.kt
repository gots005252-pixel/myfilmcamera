package com.myfilmcamera.render

/**
 * プレビュー用シェーダ。式は process/YuvToneProcessor.kt と同じ。片方を変えたら両方を揃えること。
 */
object Shaders {

    const val VERTEX = """#version 300 es
in vec2 aPos;
out vec2 vUv;
out vec2 vUv0;             // テクスチャ変換の前の座標（ノイズリダクションの中間画像を引く）
uniform mat4 uTexMatrix;   // SurfaceTexture.getTransformMatrix()
uniform float uRotation;   // センサーと画面の向きの差 [rad]
uniform vec2 uScale;       // 描く四角形の拡大率。動画（16:9）では上下をはみ出させて切り落とす
uniform vec2 uUvScale;     // 映像のどれだけを使うか（1 = 全体。ノイズの測定では中央を等倍で切り出す）
uniform vec2 uUvOffset;    // 切り出す位置（中心からのずれ。ノイズの測定で四隅を見る）
void main() {
    vec2 uv = aPos * 0.5 + 0.5;
    vec2 c = (uv - 0.5) * uUvScale + uUvOffset;
    float cs = cos(uRotation);
    float sn = sin(uRotation);
    uv = vec2(cs * c.x - sn * c.y, sn * c.x + cs * c.y) + 0.5;
    vUv0 = uv;
    vUv = (uTexMatrix * vec4(uv, 0.0, 1.0)).xy;
    gl_Position = vec4(aPos * uScale, 0.0, 1.0);
}
"""

    /**
     * 測光用：ISPの出力を線形に戻した輝度を EV にし、[-10, +4] を 0〜1 に詰めて R に書く。
     * 小さなFBO（64×48）に描いて読み戻し、対数平均を求める。デジタルゲインは掛けない（素の明るさを測る）。
     */
    const val METER_FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform samplerExternalOES uTex;
uniform int uTransfer;

float decodeIn(float v) {
    v = clamp(v, 0.0, 1.0);
    if (uTransfer == 1) return pow(v, 2.2);
    return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4);
}

void main() {
    vec3 e = texture(uTex, vUv).rgb;
    vec3 l = vec3(decodeIn(e.r), decodeIn(e.g), decodeIn(e.b));
    float y = dot(l, vec3(0.2126, 0.7152, 0.0722));
    float ev = log2(max(y, 1e-6) / 0.18);
    // G：いちばん明るい色の成分。オレンジなどは輝度より先に R が飽和するので、白飛びの判定に使う
    float evMax = log2(max(max(l.r, max(l.g, l.b)), 1e-6) / 0.18);
    // B・A：色度（r/(r+g+b)、b/(r+g+b)）。緑〜マゼンタの片寄りを、白っぽい部分から求めるのに使う
    float sum = max(l.r + l.g + l.b, 1e-6);
    fragColor = vec4(clamp((ev + 10.0) / 14.0, 0.0, 1.0), clamp((evMax + 10.0) / 14.0, 0.0, 1.0), l.r / sum, l.b / sum);
}
"""

    /**
     * ノイズリダクション用：ISPの出力（エンコードのまま）を Y・B−Y・R−Y に分けて書く（色差は +0.5）。
     * 映像全体を写して多重解像度に分ける最初の段と、中央を等倍で切り出してノイズを測る時の両方に使う
     */
    const val NOISE_FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform samplerExternalOES uTex;
uniform vec2 uPix;          // 映像の1画素（テクスチャ座標）
uniform float uSpeckT;      // 点状のノイズとみなす差（エンコード後の輝度）。0 = しない
uniform float uSpeckC;      // 色の点とみなす差（色差）

// 点状のノイズ（高感度で本体の処理が残す 1〜3 画素の黒い点・明るい点）を消す。
// 2 画素離れた周りの 8 点のどれよりも、uSpeckT 以上暗い（明るい）ときだけ、周りの平均に置き換える。
// 線や輪郭は周りの点のどれかが同じ側にあるので残り、孤立した点だけが消える
vec3 despeckle(vec3 c) {
    if (uSpeckT <= 0.0) return c;
    vec3 sum = vec3(0.0);
    float mn = 1e9;
    float mx = -1e9;
    vec2 cmn = vec2(1e9);
    vec2 cmx = vec2(-1e9);
    const vec2 RING[8] = vec2[8](vec2(2.0, 0.0), vec2(2.0, 2.0), vec2(0.0, 2.0), vec2(-2.0, 2.0),
                                 vec2(-2.0, 0.0), vec2(-2.0, -2.0), vec2(0.0, -2.0), vec2(2.0, -2.0));
    for (int i = 0; i < 8; i++) {
        vec3 r = texture(uTex, vUv + RING[i] * uPix).rgb;
        float yr = dot(r, vec3(0.299, 0.587, 0.114));
        mn = min(mn, yr);
        mx = max(mx, yr);
        vec2 cr = vec2(r.b - yr, r.r - yr);
        cmn = min(cmn, cr);
        cmx = max(cmx, cr);
        sum += r;
    }
    float yc = dot(c, vec3(0.299, 0.587, 0.114));
    // 明るい小さな点（レースの穴から差す光・照り返し）は本物。消すとコマごとに消えたり残ったりして瞬く。
    // 明るい側の点は、明るい所では消さず、暗い所でもノイズ程度（uSpeckT の 3 倍まで）に飛び出たものだけ消す
    if (yc < mn - uSpeckT) return sum / 8.0;
    if (yc <= 0.6 && yc > mx + uSpeckT && yc < mx + max(uSpeckT * 3.0, 0.1)) return sum / 8.0;
    // 色だけ飛び出た点（明るさは周りと同じ、色が周りのどれとも違う）：明るさは残し、色を周りの平均にする
    vec2 cc = vec2(c.b - yc, c.r - yc);
    if (any(lessThan(cc, cmn - uSpeckC)) || any(greaterThan(cc, cmx + uSpeckC))) {
        vec3 m = sum / 8.0;
        return m + (yc - dot(m, vec3(0.299, 0.587, 0.114)));
    }
    return c;
}

void main() {
    vec3 e = despeckle(texture(uTex, vUv).rgb);
    float y = dot(e, vec3(0.299, 0.587, 0.114));
    fragColor = vec4(y, e.b - y + 0.5, e.r - y + 0.5, 1.0);
}
"""

    /**
     * 時間方向のノイズリダクション（プレビュー・動画）。前のコマまでの平均と今のコマを混ぜる。
     * 差がノイズ程度（2σ 以下）の所だけ混ぜ（uMinA = 今のコマの割合）、4σ を超えたら今のコマだけにする（動いた所は残像を出さない）。
     * A には「ノイズの分散が元の何倍に下がったか」を入れ、仕上げで空間方向のノイズリダクションの強さを合わせる
     */
    const val TEMPORAL_FRAGMENT = """#version 300 es
precision highp float;

out vec4 fragColor;

uniform sampler2D uCur;     // 今のコマ（Y・B−Y+0.5・R−Y+0.5、A = 1）
uniform sampler2D uPrev;    // 前のコマまでの平均（A = 分散の倍率）
uniform vec2 uTexel;
uniform float uSig;         // 1画素のノイズ（輝度、エンコード後）
uniform float uMinA;
uniform float uReset;       // 1 = 前のコマを使わない（ズーム・カメラの切り替え直後など）
uniform vec4 uShape;        // 明るさ別のノイズの倍率（仕上げの shapeAt と同じ）
uniform float uRadial;      // 四隅のノイズが中央の何倍か（周辺減光の補正で持ち上がる。仕上げの nrColor と同じ）
uniform float uAspect;      // 映像の横÷縦
uniform mat3 uWarp;         // 今のコマの点 → 前のコマの点（ピントでの像の大きさの変化。render/FrameWarp）
uniform int uWarpOn;
uniform float uExpRatio;    // 今のコマの露出量 ÷ 平均の露出量（1 = 同じ。露出が段で変わったコマだけ 1 以外）
uniform int uTransfer;      // ISP の出力の伝達関数（0: sRGB, 1: ガンマ2.2）
uniform float uSigCoarse;   // 粗く見た（coarseAt、20 画素の平均の）1コマのノイズ。0 = 粗い判定をしない
uniform vec2 uImpulseR;     // 点ノイズの判定で周りを見る距離（テクスチャ座標。センサーの 2 画素分）。0 = 判定しない

float decTr(float v) {
    v = clamp(v, 0.0, 1.0);
    if (uTransfer == 1) return pow(v, 2.2);
    return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4);
}

float encTr(float v) {
    v = clamp(v, 0.0, 1.0);   // 明るくした分が飽和を越えたら、センサーと同じく白で頭打ち
    if (uTransfer == 1) return pow(v, 1.0 / 2.2);
    return v <= 0.0031308 ? v * 12.92 : 1.055 * pow(v, 1.0 / 2.4) - 0.055;
}

// 粗く見た値：中央と斜め 3 画素先の 4 か所の 2×2 の平均（半画素ずらして線形補間で読むので 5 回の読み込み）。
// process/NoiseReduction.coarseDiffSigma と同じ形
vec3 coarseAt(sampler2D t, vec2 uv) {
    vec2 h = 0.5 * uTexel;
    vec2 o = 3.0 * uTexel;
    return 0.2 * (texture(t, uv + h).rgb + texture(t, uv + o + h).rgb + texture(t, uv - o + h).rgb
                + texture(t, uv + vec2(o.x, -o.y) + h).rgb + texture(t, uv + vec2(-o.x, o.y) + h).rgb);
}

// 前のコマまでの平均（Y・B−Y+0.5・R−Y+0.5、エンコード後）を、今のコマの露出にそろえる。
// 露出が段で変わったコマで前の平均とそのまま比べると、画面全体が「動いた」と判定されて平均が切れ、ノイズが一瞬増える
vec3 matchExposure(vec3 ycc) {
    float y = ycc.r;
    float b = ycc.g - 0.5 + y;
    float r = ycc.b - 0.5 + y;
    float g = (y - 0.299 * r - 0.114 * b) / 0.587;
    vec3 o = vec3(encTr(decTr(r) * uExpRatio), encTr(decTr(g) * uExpRatio), encTr(decTr(b) * uExpRatio));
    float yo = dot(o, vec3(0.299, 0.587, 0.114));
    return vec3(yo, o.b - yo + 0.5, o.r - yo + 0.5);
}

// 前のコマまでの平均を、ずらした位置から読む。ずらすたびに線形補間でぼけが積み重ならないよう、
// Catmull-Rom（線形補間 5 回で読む形）で読む
vec4 sampleSharp(sampler2D t, vec2 uv) {
    vec2 ts = 1.0 / uTexel;
    vec2 pos = uv * ts;
    vec2 c = floor(pos - 0.5) + 0.5;
    vec2 f = pos - c;
    vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
    vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
    vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
    vec2 w3 = f * f * (-0.5 + 0.5 * f);
    vec2 w12 = w1 + w2;
    vec2 o12 = w2 / w12;
    vec2 p0 = (c - 1.0) * uTexel;
    vec2 p3 = (c + 2.0) * uTexel;
    vec2 p12 = (c + o12) * uTexel;
    vec4 r = texture(t, vec2(p12.x, p0.y)) * w12.x * w0.y
           + texture(t, vec2(p0.x, p12.y)) * w0.x * w12.y
           + texture(t, p12) * w12.x * w12.y
           + texture(t, vec2(p3.x, p12.y)) * w3.x * w12.y
           + texture(t, vec2(p12.x, p3.y)) * w12.x * w3.y;
    float ws = w12.x * w0.y + w0.x * w12.y + w12.x * w12.y + w3.x * w12.y + w12.x * w3.y;
    return r / ws;
}

float shapeAt(float e) {
    float x = clamp(e * 4.0 - 0.5, 0.0, 3.0);
    float f = fract(min(x, 2.9999));
    if (x < 1.0) return mix(uShape.x, uShape.y, f);
    if (x < 2.0) return mix(uShape.y, uShape.z, f);
    return mix(uShape.z, uShape.w, x - 2.0);
}

void main() {
    vec2 uv = gl_FragCoord.xy * uTexel;
    vec4 c = texture(uCur, uv);
    // 手ぶれの分だけずらした位置の、前のコマまでの平均
    vec2 uvp = uv;
    if (uWarpOn == 1) {
        vec3 q = uWarp * vec3(uv, 1.0);
        uvp = q.xy / q.z;
        // 前のコマに写っていない所（画面の外から入ってきた所）は今のコマだけ
        if (any(lessThan(uvp, 1.5 * uTexel)) || any(greaterThan(uvp, 1.0 - 1.5 * uTexel))) {
            fragColor = vec4(c.rgb, 1.0);
            return;
        }
    }
    vec4 p = uWarpOn == 1 ? vec4(sampleSharp(uPrev, uvp).rgb, texture(uPrev, uvp).a) : texture(uPrev, uv);
    // やり直し・前のコマが不正（確保した直後の不定値など）なら、今のコマだけ。
    // mix で前のコマに 0 を掛けても、NaN は NaN のまま残って広がるので、選ぶ形にする
    bool bad = any(isnan(p)) || any(isinf(p)) || p.a <= 0.0 || p.a > 1.0;
    if (uReset > 0.5 || bad) {
        fragColor = vec4(c.rgb, 1.0);
        return;
    }
    // 1画素の差ではなく、周り 3×3（1-2-1 の重み）の平均の差で動きを判定する（ノイズは約 0.38 倍になり、
    // ノイズを動きと取り違えない）。半画素ずらした 4 点の線形補間で求めるので、読み込みは 4 回で済む
    vec2 h = 0.5 * uTexel;
    vec3 mc = 0.25 * (texture(uCur, uv + vec2(-h.x, -h.y)).rgb + texture(uCur, uv + vec2(h.x, -h.y)).rgb
                    + texture(uCur, uv + vec2(-h.x, h.y)).rgb + texture(uCur, uv + h).rgb);
    vec3 mp = 0.25 * (texture(uPrev, uvp + vec2(-h.x, -h.y)).rgb + texture(uPrev, uvp + vec2(h.x, -h.y)).rgb
                    + texture(uPrev, uvp + vec2(-h.x, h.y)).rgb + texture(uPrev, uvp + h).rgb);
    if (abs(uExpRatio - 1.0) > 0.001) {
        p.rgb = matchExposure(p.rgb);
        mp = matchExposure(mp);
    }
    float dy = abs(mc.r - mp.r);
    vec2 dc = abs(mc.gb - mp.gb);
    float d = max(dy, 0.7 * max(dc.x, dc.y));
    // ノイズは明るさで違う（明るい所ほど大きい）。1つの値で判定すると、明るい所ではノイズを動きと取り違え、
    // コマごとに「混ぜる・混ぜない」が入れ替わって白っぽい所がチラつく。明るさ別の倍率を掛けて判定する。
    // 白に近い所（本体の輪郭強調・圧縮の揺らぎが大きい）はさらに余裕を持たせる
    float sig = uSig * max(shapeAt(mc.r), 1.0) * (1.0 + 1.5 * smoothstep(0.7, 0.95, mc.r));
    // 周辺は本体の周辺減光の補正でノイズが持ち上がっている（四隅で中央の数倍）。中央の値のままだと
    // 周辺のノイズを「動き」と取り違え、前のコマと混ぜられずにノイズが残る。場所ごとの倍率を掛ける
    if (uRadial > 1.001) {
        vec2 dd = uv - 0.5;
        float a2 = uAspect * uAspect;
        float r2 = (dd.x * dd.x * a2 + dd.y * dd.y) / (0.25 * a2 + 0.25);
        sig *= clamp(1.0 + (uRadial - 1.0) * r2 / 0.49, 1.0, uRadial * 1.3);
    }
    // しばらく止まっていた所（A が小さい）は、動きとみなす差を少し大きくする（判定が行ったり来たりしない）
    sig *= mix(1.0, 1.4, smoothstep(0.6, 0.25, p.a));
    // 細かい模様（草・葉）の所は、前のコマと混ぜない側に寄せる：模様がわずかに動くだけで混ぜた絵が揺らいで見え、
    // 一方でノイズは模様に紛れて目立たない（マスキング）。平らな所（空・壁）は従来どおり混ぜる
    // 今のコマの周り 8 画素（模様の判定と、前の平均を抑える範囲に使う）
    vec3 nE = texture(uCur, uv + vec2(uTexel.x, 0.0)).rgb;
    vec3 nW = texture(uCur, uv - vec2(uTexel.x, 0.0)).rgb;
    vec3 nN = texture(uCur, uv + vec2(0.0, uTexel.y)).rgb;
    vec3 nS = texture(uCur, uv - vec2(0.0, uTexel.y)).rgb;
    vec3 nNE = texture(uCur, uv + uTexel).rgb;
    vec3 nSW = texture(uCur, uv - uTexel).rgb;
    vec3 nNW = texture(uCur, uv + vec2(-uTexel.x, uTexel.y)).rgb;
    vec3 nSE = texture(uCur, uv + vec2(uTexel.x, -uTexel.y)).rgb;
    float gx = abs(nE.r - nW.r);
    float gy = abs(nN.r - nS.r);
    float tex = smoothstep(4.0 * sig, 12.0 * sig, max(gx, gy));
    float minA = mix(uMinA, 1.0, tex);
    float a = mix(minA, 1.0, smoothstep(2.0 * sig, 5.0 * sig, d));
    // 粗く見ても差がある所は、物が動いた（高感度でノイズが大きいと、3×3 の差では大きな物の動きもノイズの範囲に入り、
    // 物の半透明の跡が何枚も残っていた）。粗く見るとノイズは小さく、物の明るさの差はそのまま残る
    if (uSigCoarse > 0.0) {
        vec3 cc = coarseAt(uCur, uv);
        vec3 cp = coarseAt(uPrev, uvp);
        if (abs(uExpRatio - 1.0) > 0.001) cp = matchExposure(cp);
        // 明るさ・周辺・止まっていた時間による余裕は、3×3 の判定と同じ割合でかける
        float sc = uSigCoarse * sig / max(uSig, 1e-6);
        float dco = max(abs(cc.r - cp.r), 0.7 * max(abs(cc.g - cp.g), abs(cc.b - cp.b)));
        a = max(a, smoothstep(3.0 * sc, 6.0 * sc, dco));
    }
    // 1コマだけ暗く飛び出た点（高感度のノイズは暗い側に裾が重い）：差が大きいので上の判定では「動いた」になり、
    // 今のコマがそのまま出て点が瞬く。周り（センサーの 2 画素離れた 4 点）が前のコマと合っていて、
    // その画素だけが周りより暗く外れているなら、動きではなく点のノイズとみなし、前の平均に寄せる。
    // 明るい点（照り返し・光の点）は本物のことが多いので扱わない
    vec3 cur = c.rgb;
    if (uImpulseR.x > 0.0) {
        float dropC = p.r - c.r;
        if (dropC > 3.0 * sig) {
            vec3 rc = 0.25 * (texture(uCur, uv + vec2(uImpulseR.x, 0.0)).rgb + texture(uCur, uv - vec2(uImpulseR.x, 0.0)).rgb
                            + texture(uCur, uv + vec2(0.0, uImpulseR.y)).rgb + texture(uCur, uv - vec2(0.0, uImpulseR.y)).rgb);
            vec3 rp = 0.25 * (texture(uPrev, uvp + vec2(uImpulseR.x, 0.0)).rgb + texture(uPrev, uvp - vec2(uImpulseR.x, 0.0)).rgb
                            + texture(uPrev, uvp + vec2(0.0, uImpulseR.y)).rgb + texture(uPrev, uvp - vec2(0.0, uImpulseR.y)).rgb);
            if (abs(uExpRatio - 1.0) > 0.001) rp = matchExposure(rp);
            float q = smoothstep(3.0 * sig, 4.0 * sig, dropC)
                    * (1.0 - smoothstep(1.0 * sig, 2.0 * sig, abs(rc.r - rp.r)))
                    * smoothstep(2.0 * sig, 3.0 * sig, rc.r - c.r);
            cur = vec3(mix(c.r, max(c.r, p.r - 2.0 * sig), q), mix(c.gb, p.gb, q));
            a = mix(a, minA, q);
        }
    }
    float f = a * a + (1.0 - a) * (1.0 - a) * p.a;
    // 前の平均を、今のコマのその場所の周り 3×3 の範囲（＋ノイズの半分の余裕）に収める。止まっている所では平均はたいてい
    // この範囲の中にあるので何も変わらない。動いた物の跡（縁だけ差が小さく「ノイズ」と判定されて残る輪郭）や、
    // 動いた縁のにじみは範囲の外になるので、今のコマの範囲まで寄せて残像にしない
    vec3 lo = min(min(min(cur, nE), min(nW, nN)), min(min(nS, nNE), min(nSW, min(nNW, nSE))));
    vec3 hi = max(max(max(cur, nE), max(nW, nN)), max(max(nS, nNE), max(nSW, max(nNW, nSE))));
    float mg = 0.5 * sig;
    vec3 pc = clamp(p.rgb, lo - vec3(mg), hi + vec3(mg));
    fragColor = vec4(mix(pc, cur, a), f);
}
"""

    /** à trous の1段：[1,2,1]/4 の 3×3 を uStep 画素おきに（process/NoiseReduction.atrous と同じ） */
    /**
     * 縮小の1段（process/NoiseReduction.down と同じ式）：出力（縦横 1/2）の各画素で、元を [1,2,1]×[1,2,1]/16 の
     * 9 点（uStep 画素おき）で双線形に読んで平均する。粗い帯域は低い解像度で足りるので、計算が数分の1で済む
     */
    const val DOWN_FRAGMENT = """#version 300 es
precision highp float;

out vec4 fragColor;

uniform sampler2D uSrc;
uniform vec2 uSrcTexel;     // 元の1画素（テクスチャ座標）
uniform vec2 uDstTexel;     // 出力の1画素
uniform float uStep;

void main() {
    vec2 uv = gl_FragCoord.xy * uDstTexel;
    vec4 acc = vec4(0.0);
    for (int j = -1; j <= 1; j++) {
        for (int i = -1; i <= 1; i++) {
            float w = (i == 0 ? 2.0 : 1.0) * (j == 0 ? 2.0 : 1.0);
            acc += w * texture(uSrc, uv + vec2(float(i), float(j)) * uStep * uSrcTexel);
        }
    }
    fragColor = acc / 16.0;
}
"""

    const val ATROUS_FRAGMENT = """#version 300 es
precision highp float;

out vec4 fragColor;

uniform sampler2D uSrc;
uniform vec2 uTexel;
uniform float uStep;

void main() {
    vec2 uv = gl_FragCoord.xy * uTexel;
    vec4 acc = vec4(0.0);
    for (int j = -1; j <= 1; j++) {
        for (int i = -1; i <= 1; i++) {
            float w = (i == 0 ? 2.0 : 1.0) * (j == 0 ? 2.0 : 1.0);
            acc += w * texture(uSrc, uv + vec2(float(i), float(j)) * uStep * uTexel);
        }
    }
    fragColor = acc / 16.0;
}
"""

    /**
     * 黒の底を測る：小さな FBO（測光と同じ 64×48）の1マスに、その範囲の 3×3 点の平均（ISP の出力のまま）を書く。
     * 高感度ではノイズが大きいので、1点ではなく平均で見る
     */
    const val BLACK_FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform samplerExternalOES uTex;
uniform vec2 uCell;         // 1マスの大きさ（テクスチャ座標）

void main() {
    vec3 acc = vec3(0.0);
    for (int i = -1; i <= 1; i++) {
        for (int j = -1; j <= 1; j++) {
            acc += texture(uTex, vUv + vec2(float(i), float(j)) * uCell / 3.0).rgb;
        }
    }
    fragColor = vec4(acc / 9.0, 1.0);
}
"""

    const val FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform samplerExternalOES uTex;
uniform int uTransfer;      // 0: sRGB, 1: ガンマ2.2（ISPに設定できたカーブ）
uniform float uGain;        // デジタルゲイン（ヘッドルーム分）
uniform float uH;           // 白点 [EV]
uniform float uS;           // 黒点 [EV]
uniform float uLb;          // 出力の黒
uniform float uLw;          // 出力の白
uniform float uT0;          // 18%グレーの位置
uniform float uM;           // 18%グレーでの f
uniform float uKToe;
uniform float uKMid;
uniform float uKShoulder;
uniform float uSat;
uniform vec3 uLuma;         // 輝度の混ぜ方（モノクロはパンクロ寄り）
uniform float uSeed;
// ノイズリダクション（process/NoiseReduction.kt と同じ指標）。uS0〜uS4 は Y・B−Y+0.5・R−Y+0.5 を
// 細かい順にならした画像（uS0 = 元、uS4 = いちばん粗い）。帯域 d = s(k) − s(k+1) を d³/(d²+t²) で縮めて足し戻す
in vec2 vUv0;
uniform int uNr;
uniform sampler2D uS0;
uniform sampler2D uS1;
uniform sampler2D uS2;
uniform sampler2D uS3;
uniform sampler2D uS4;
uniform sampler2D uS5;
uniform sampler2D uS6;
uniform float uSigY[6];     // 帯域ごとの輝度ノイズ（強さ込み）
uniform float uSigC[6];     // 帯域ごとの色差ノイズ
uniform float uKY[6];
uniform float uKC[6];
uniform float uTintG;       // 緑〜マゼンタの片寄りの補正（G に掛ける。1 = なし）
uniform vec3 uBlack;        // 黒の底の色ずれ（線形）。ISP の出力から差し引く
uniform vec3 uBlackR;       // 周辺で増える黒のずれ（四隅 r² = 1 での値）
uniform float uExpComp;     // 露出の段の打ち消し [EV]（uGain に含まれている）。白飛びしかけた所では外す
uniform float uDarkDesat;   // 黒の近くで彩度を落とす強さ（高感度ほど強い）
// 本体が場所ごとに掛けている周辺減光の補正の倍率（process/ShadingMap.kt と同じ写像）。黒のずれは uBlack × この倍率
uniform sampler2D uShade;
uniform int uShadeOn;
uniform vec2 uShadeScale;   // 映像の点 → センサー全面の点（中心から 1/切り出し）
uniform vec2 uShadeGrid;    // 格子の数（列・行）
uniform float uGrain;
uniform float uFreshBoost;  // 時間方向の平均がまだ効いていない所（物が去った直後など）で、粗い帯域の空間 NR を強める倍率（1 以上）
uniform vec4 uShape;        // 明るさ別のノイズの倍率（0〜1 を4分割した中心）
uniform float uRadial;      // 四隅（中心から 0.35）のノイズが中央の何倍か（周辺減光の補正で持ち上がる分）
uniform float uAspect;      // 映像の横÷縦（中心からの距離を測る）
// シャープネス（process/Sharpen.kt と同じ式）
uniform float uSharp;       // 全体の強さ（設定 × ノイズの多さ）。0 = しない
uniform float uSigN[3];     // 帯域ごとの輝度ノイズ（強さを掛ける前の測った値）
uniform vec2 uTexel;        // 映像の1画素（周りの範囲を見る）
uniform float uMotion;      // 1 = 時間方向の平均を使っている（動いている所を見分けられる）

const float DESAT_START = 0.9;
const float DESAT_MIN = 0.8;
const float CLIP_START = 0.96;
const float CLIP_DESAT = 0.35;
const float GAMUT_KEEP = 0.8;
const float DARK_DESAT_Y = 0.02;

float decodeIn(float v) {
    v = clamp(v, 0.0, 1.0);
    if (uTransfer == 1) return pow(v, 2.2);
    return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4);
}

float decodeSrgb(float v) {
    v = clamp(v, 0.0, 1.0);
    return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4);
}

float encodeSrgb(float v) {
    v = clamp(v, 0.0, 1.0);
    return v <= 0.0031308 ? v * 12.92 : 1.055 * pow(v, 1.0 / 2.4) - 0.055;
}

float hermite(float t, float x0, float x1, float y0, float y1, float k0, float k1) {
    float hw = x1 - x0;
    float u = (t - x0) / hw;
    float u2 = u * u;
    float u3 = u2 * u;
    return (2.0 * u3 - 3.0 * u2 + 1.0) * y0
         + (u3 - 2.0 * u2 + u) * hw * k0
         + (-2.0 * u3 + 3.0 * u2) * y1
         + (u3 - u2) * hw * k1;
}

float curveF(float t) {
    t = clamp(t, 0.0, 1.0);
    if (t <= uT0) return hermite(t, 0.0, uT0, 0.0, uM, uKToe, uKMid);
    return hermite(t, uT0, 1.0, uM, 1.0, uKMid, uKShoulder);
}

float shrinkNr(float d, float t) {
    float d2 = d * d;
    return d * d2 / (d2 + t * t + 1e-12);
}

float shapeAt(float e) {
    float x = clamp(e * 4.0 - 0.5, 0.0, 3.0);
    float f = fract(min(x, 2.9999));
    if (x < 1.0) return mix(uShape.x, uShape.y, f);
    if (x < 2.0) return mix(uShape.y, uShape.z, f);
    return mix(uShape.z, uShape.w, x - 2.0);
}

vec3 nrColor(vec2 uv) {
    vec4 s[7];
    s[0] = texture(uS0, uv);
    s[1] = texture(uS1, uv);
    s[2] = texture(uS2, uv);
    s[3] = texture(uS3, uv);
    s[4] = texture(uS4, uv);
    s[5] = texture(uS5, uv);
    s[6] = texture(uS6, uv);
    // 時間方向で平均した分だけノイズは小さい（A = 分散の倍率）。空間方向はその分弱める（ならしすぎない）
    // ただし画素ごとの判定に合わせすぎると、判定の入れ替わりで空間方向の強さもコマごとに揺れるので、半分だけ合わせる
    float sh = shapeAt(s[4].r) * mix(1.0, sqrt(clamp(s[0].a, 0.05, 1.0)), 0.5);
    if (uRadial > 1.001) {
        vec2 dd = uv - 0.5;
        float a2 = uAspect * uAspect;
        float r2 = (dd.x * dd.x * a2 + dd.y * dd.y) / (0.25 * a2 + 0.25);
        sh *= clamp(1.0 + (uRadial - 1.0) * r2 / 0.49, 1.0, uRadial * 1.3);
    }
    float y = s[6].r;
    vec2 c = s[6].gb;
    float extra = 0.0;
    // 明るさ・動きによる重み（黒・白の近く、動いている所は控える）
    float lw = smoothstep(0.04, 0.15, s[6].r) * (1.0 - smoothstep(0.88, 0.98, s[6].r));
    // 時間方向の平均がまだ効いていない所（A が 1 に近い：物が去った直後・動いている所）は、周りの止まった所より
    // ノイズがずっと多く、物の形のざらついた跡に見える。粗い帯域の空間 NR を、2コマの差で測った揺れに合わせて強め、
    // シャープはかけない（ノイズの粒を強めて白い点の縁取りになっていた）
    float fresh = smoothstep(0.4, 0.9, s[0].a) * uMotion;
    float boost = mix(1.0, uFreshBoost, fresh);
    float sw = uSharp * lw * (1.0 - smoothstep(0.5, 1.0, s[0].a) * uMotion);
    for (int k = 0; k < 6; k++) {
        vec4 d = s[k] - s[k + 1];
        float g = shrinkNr(d.r, uKY[k] * uSigY[k] * sh * (k >= 1 ? boost : 1.0));
        if (k == 0) g += (d.r - g) * uGrain;
        y += g;
        if (k < 3 && sw > 0.0) {
            // ノイズより十分大きい細部だけ強め、強い輪郭は控える
            float n = max(uSigN[k] * sh * 2.0, 0.8 / 255.0);
            float g2 = g * g;
            float e = g / 0.04;
            float bw = k == 0 ? 1.0 : (k == 1 ? 0.6 : 0.3);
            extra += g * sw * bw * (g2 / (g2 + n * n)) / (1.0 + e * e);
        }
        float tc = uKC[k] * uSigC[k] * sh;
        c += vec2(shrinkNr(d.g, tc), shrinkNr(d.b, tc));
    }
    c -= 0.5;
    if (extra != 0.0) {
        // 周りの明るさの範囲を大きく越えない（ハローを出さない）
        float n1 = texture(uS0, uv + vec2(uTexel.x, 0.0)).r;
        float n2 = texture(uS0, uv - vec2(uTexel.x, 0.0)).r;
        float n3 = texture(uS0, uv + vec2(0.0, uTexel.y)).r;
        float n4 = texture(uS0, uv - vec2(0.0, uTexel.y)).r;
        float lo = min(min(min(n1, n2), min(n3, n4)), y);
        float hi = max(max(max(n1, n2), max(n3, n4)), y);
        float m = max((hi - lo) * 0.15, 1.5 / 255.0);
        float ys = clamp(y + extra, lo - m, hi + m);
        // RGB のどれも 0〜1 を出ない所まで（色差は変えないので、色相は動かない）
        float r0 = y + c.y;
        float b0 = y + c.x;
        float g0 = (y - 0.299 * r0 - 0.114 * b0) / 0.587;
        float mn = min(min(r0, g0), b0);
        float mx = max(max(r0, g0), b0);
        float dy = ys - y;
        dy = dy > 0.0 ? min(dy, max(1.0 - mx, 0.0)) : max(dy, -max(mn, 0.0));
        y += dy;
    }
    float r = y + c.y;
    float bl = y + c.x;
    float gg = (y - 0.299 * r - 0.114 * bl) / 0.587;
    return clamp(vec3(r, gg, bl), 0.0, 1.0);
}

float rand(vec2 p) {
    return fract(sin(dot(p + uSeed, vec2(12.9898, 78.233))) * 43758.5453);
}

void main() {
    vec2 uv0 = vUv0;
    vec2 uvT = vUv;
    vec3 enc = uNr == 1 ? nrColor(uv0) : texture(uTex, uvT).rgb;
    vec2 dq = vUv0 - 0.5;
    float ba2 = uAspect * uAspect;
    float br2 = (dq.x * dq.x * ba2 + dq.y * dq.y) / (0.25 * ba2 + 0.25);
    vec3 blk = uBlack + uBlackR * br2;
    if (uShadeOn == 1) {
        vec2 q = vec2(uv0.x, 1.0 - uv0.y);
        vec2 a = clamp(0.5 + (q - 0.5) * uShadeScale, 0.0, 1.0);
        blk *= texture(uShade, (a * (uShadeGrid - 1.0) + 0.5) / uShadeGrid).rgb;
    }
    float encMax = max(enc.r, max(enc.g, enc.b));
    float gain = uGain * exp2(-uExpComp * smoothstep(0.85, 0.98, encMax));
    vec3 lin = max(vec3(decodeIn(enc.r), decodeIn(enc.g), decodeIn(enc.b)) - blk, 0.0) * vec3(1.0, uTintG, 1.0) * gain;
    float yIn = dot(lin, uLuma);

    float ev = log2(max(yIn, 1e-7) / 0.18);
    float t = clamp((ev + uS) / (uS + uH), 0.0, 1.0);
    float yOut = decodeSrgb(uLb + (uLw - uLb) * curveF(t));

    vec3 rgb = yIn > 1e-7 ? lin * (yOut / yIn) : vec3(yOut);

    float sat = uSat;
    // ISPでどれかの色が飽和しかけている所は、色の比が崩れて色相がずれる（橙→黄→白）。
    // 飽和に近づくほど彩度を下げ、同じ色のまま白へ近づける
    float mx = max(enc.r, max(enc.g, enc.b));
    sat *= 1.0 - CLIP_DESAT * smoothstep(CLIP_START, 1.0, mx);
    if (t > DESAT_START) {
        float a = (t - DESAT_START) / (1.0 - DESAT_START);
        sat *= mix(1.0, DESAT_MIN, a);
    }
    if (uDarkDesat > 0.0) sat *= 1.0 - uDarkDesat * (1.0 - smoothstep(0.0, DARK_DESAT_Y, yOut));
    float hi = max(rgb.r, max(rgb.g, rgb.b)) - yOut;
    float lo = yOut - min(rgb.r, min(rgb.g, rgb.b));
    float loFit = lo > 1e-7 ? yOut / lo : 1e9;
    float fit = min(sat, loFit);
    if (hi > 1e-7) fit = min(fit, (1.0 - yOut) / hi);
    // 明るく鮮やかな色が色域（R・G・B ≤ 1）に収まらないとき、彩度だけで合わせると白に引っ張られる。
    // 足りない分の 8 割は彩度を残し、その分は同じ色相のまま明るさを少し下げて収める
    sat = min(fit + (sat - fit) * GAMUT_KEEP, loFit);
    rgb = vec3(yOut) + (rgb - vec3(yOut)) * sat;
    float over = max(rgb.r, max(rgb.g, rgb.b));
    if (over > 1.0) rgb /= over;

    vec3 outEnc = vec3(encodeSrgb(rgb.r), encodeSrgb(rgb.g), encodeSrgb(rgb.b));
    float d = (rand(gl_FragCoord.xy) + rand(gl_FragCoord.yx + 17.0) - 1.0) / 255.0;
    fragColor = vec4(outEnc + d, 1.0);
}
"""
}
