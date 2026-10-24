package com.myfilmcamera.render

/**
 * プレビュー用シェーダ。式は process/YuvToneProcessor.kt と同じ。片方を変えたら両方を揃えること。
 */
object Shaders {

    const val VERTEX = """#version 300 es
in vec2 aPos;
out vec2 vUv;
uniform mat4 uTexMatrix;   // SurfaceTexture.getTransformMatrix()
uniform float uRotation;   // センサーと画面の向きの差 [rad]
uniform vec2 uScale;       // 描く四角形の拡大率。動画（16:9）では上下をはみ出させて切り落とす
uniform vec2 uUvScale;     // 映像のどれだけを使うか（1 = 全体。ノイズの測定では中央を等倍で切り出す）
void main() {
    vec2 uv = aPos * 0.5 + 0.5;
    vec2 c = (uv - 0.5) * uUvScale;
    float cs = cos(uRotation);
    float sn = sin(uRotation);
    uv = vec2(cs * c.x - sn * c.y, sn * c.x + cs * c.y) + 0.5;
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
    fragColor = vec4(clamp((ev + 10.0) / 14.0, 0.0, 1.0), clamp((evMax + 10.0) / 14.0, 0.0, 1.0), 0.0, 1.0);
}
"""

    /** ノイズ測定用：ISPの出力の輝度（エンコードのまま）を R に書く。中央を等倍で小さなFBOへ写し、CPUで測る */
    const val NOISE_FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform samplerExternalOES uTex;

void main() {
    vec3 e = texture(uTex, vUv).rgb;
    fragColor = vec4(dot(e, vec3(0.299, 0.587, 0.114)), 0.0, 0.0, 1.0);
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
uniform vec2 uTexel;        // 1画素の大きさ（テクスチャ座標）
uniform float uNoise;       // ノイズの標準偏差（エンコード後、強さを掛けた値）。0 = かけない

const float DESAT_START = 0.9;
const float DESAT_MIN = 0.8;
const float CLIP_START = 0.96;
const float CLIP_DESAT = 0.35;
// ノイズリダクション（process/NoiseReduction.kt と同じ指標）
const float NR_LUMA_RANGE = 2.0;
const float NR_CHROMA_RANGE = 3.0;
const float NR_LUMA_KEEP = 0.4;
const float NR_CHROMA_KEEP = 0.15;
const vec3 NR_Y = vec3(0.299, 0.587, 0.114);
const float GAMUT_KEEP = 0.8;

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

// 輝度：3×3 で測ったノイズの 2 倍より小さい差だけをならし、40% を戻す。
// 色：1画素おきの 3×3（5px 四方）で、輝度・色の差が大きい所は混ぜずにならし、15% を戻す
vec3 denoise(vec3 c0) {
    float y0 = dot(c0, NR_Y);
    vec2 ch0 = vec2(c0.b - y0, c0.r - y0);
    float ly = NR_LUMA_RANGE * uNoise;
    float lc = NR_CHROMA_RANGE * uNoise;
    float invY = 0.5 / (ly * ly);
    float invLc = 0.5 / (lc * lc);
    float invC = 0.5 / (4.0 * lc * lc);
    float ySum = 0.0;
    float yWt = 0.0;
    vec2 cSum = vec2(0.0);
    float cWt = 0.0;
    for (int j = -1; j <= 1; j++) {
        for (int i = -1; i <= 1; i++) {
            vec2 o = vec2(float(i), float(j));
            float sp = exp(-0.5 * dot(o, o));
            vec3 a = texture(uTex, vUv + o * uTexel).rgb;
            float ya = dot(a, NR_Y);
            float dy = ya - y0;
            float wy = sp * exp(-dy * dy * invY);
            ySum += ya * wy;
            yWt += wy;
            vec3 b = texture(uTex, vUv + 2.0 * o * uTexel).rgb;
            float yb = dot(b, NR_Y);
            vec2 cb = vec2(b.b - yb, b.r - yb);
            float dl = yb - y0;
            vec2 dc = cb - ch0;
            float wc = exp(-dl * dl * invLc - dot(dc, dc) * invC);
            cSum += cb * wc;
            cWt += wc;
        }
    }
    float yf = ySum / yWt;
    vec2 cf = cSum / cWt;
    float y = yf + (y0 - yf) * NR_LUMA_KEEP;
    vec2 cc = cf + (ch0 - cf) * NR_CHROMA_KEEP;
    float r = y + cc.y;
    float bl = y + cc.x;
    float g = (y - 0.299 * r - 0.114 * bl) / 0.587;
    return clamp(vec3(r, g, bl), 0.0, 1.0);
}

float rand(vec2 p) {
    return fract(sin(dot(p + uSeed, vec2(12.9898, 78.233))) * 43758.5453);
}

void main() {
    vec3 enc = texture(uTex, vUv).rgb;
    if (uNoise > 0.0) enc = denoise(enc);
    vec3 lin = vec3(decodeIn(enc.r), decodeIn(enc.g), decodeIn(enc.b)) * uGain;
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
