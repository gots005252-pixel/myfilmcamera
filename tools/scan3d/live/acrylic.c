// 透明なアクリルの箱（60×50×40 mm）と円柱（半径 20・高さ 60 mm）を机に置いた合成画像。屈折（n=1.49）・反射・机の模様・照明の映り込みつき
// gcc -O3 -march=native -ffast-math -fopenmp acrylic.c -o acrylic -lm ; ./acrylic <出力先> <コマ数>  → 000.pgm…、poses.txt（R 9・t 3）
#include <stdio.h>
#include <stdlib.h>
#include <math.h>
typedef struct { double x, y, z; } V;
static V v(double x, double y, double z) { V a = {x, y, z}; return a; }
static V ad(V a, V b, double s) { return v(a.x + b.x * s, a.y + b.y * s, a.z + b.z * s); }
static double dt(V a, V b) { return a.x * b.x + a.y * b.y + a.z * b.z; }
static V nm(V a) { return ad(v(0, 0, 0), a, 1 / sqrt(dt(a, a))); }
static V cr(V a, V b) { return v(a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x); }
static double hs(int x, int y) { unsigned h = x * 374761393u + y * 668265263u; h = (h ^ (h >> 13)) * 1274126177u; return ((h ^ (h >> 16)) & 1023) / 1023.; }
static double ns(double x, double y) { int i = floor(x), j = floor(y); double a = x - i, b = y - j; a = a * a * (3 - 2 * a); b = b * b * (3 - 2 * b); return (hs(i, j) * (1 - a) + hs(i + 1, j) * a) * (1 - b) + (hs(i, j + 1) * (1 - a) + hs(i + 1, j + 1) * a) * b; }
static double desk(double x, double z) { return 95 + 26 * ns(x * 60, z * 60) + 20 * ns(x * 700, z * 180) + 8 * ns(x * 2500, z * 2500) + (fabs(x + .11 + .3 * z) < .012 ? 25 : 0); }
static double env(V d) { double g = 60 + 50 * d.y; if (d.y > .2) { double a = d.x / d.y, b = d.z / d.y; if (fabs(a - .3) < .25 && fabs(b + .2) < .9) g = 250; if (fabs(a + 1.1) < .2 && fabs(b) < .9) g = 250; } return g; }
static const V BC = {-.045, 0, 0}, CC = {.05, 0, .01}; static const double HX = .03, HZ = .025, BH = .04, CR = .02, CH = .06, YA = .35;
// 凸な立体 2 つの入り・出。戻り：距離、*n 外向きの法線
static double hit(V o, V d, int k, int out, V *n) {
    V p = ad(o, k ? CC : BC, -1), e = d; double c = cos(YA), s = sin(YA); if (!k) { p = v(c * p.x - s * p.z, p.y, s * p.x + c * p.z); e = v(c * d.x - s * d.z, d.y, s * d.x + c * d.z); }
    double a = -1e9, b = 1e9; V na = v(0, 0, 0), nb = na; double H = k ? CH : BH;
#define SL(P, D, L, U, N) { double t0 = ((L) - (P)) / (D), t1 = ((U) - (P)) / (D); int f = D < 0; if (f) { double t = t0; t0 = t1; t1 = t; } if (t0 > a) { a = t0; na = f ? N(1) : N(-1); } if (t1 < b) { b = t1; nb = f ? N(-1) : N(1); } }
#define NX(q) v(q, 0, 0)
#define NY(q) v(0, q, 0)
#define NZ(q) v(0, 0, q)
    SL(p.y, e.y + 1e-12, 0, H, NY)
    if (k) { double A = e.x * e.x + e.z * e.z + 1e-15, B = p.x * e.x + p.z * e.z, C = p.x * p.x + p.z * p.z - CR * CR, D = B * B - A * C; if (D < 0) return -1; D = sqrt(D); double t0 = (-B - D) / A, t1 = (-B + D) / A;
        if (t0 > a) { a = t0; na = v((p.x + t0 * e.x) / CR, 0, (p.z + t0 * e.z) / CR); } if (t1 < b) { b = t1; nb = v((p.x + t1 * e.x) / CR, 0, (p.z + t1 * e.z) / CR); } }
    else { SL(p.x, e.x + 1e-12, -HX, HX, NX) SL(p.z, e.z + 1e-12, -HZ, HZ, NZ) }
    if (a >= b) return -1; double t = out ? b : a; V m = out ? nb : na; if (t < 1e-7) return -1; if (!k) m = v(c * m.x + s * m.z, m.y, -s * m.x + c * m.z); *n = m; return t;
}
static double tr(V o, V d, int in, int dep) {   // in：0 空気、1 箱の中、2 円柱の中
    if (dep > 6) return 90; V n, m; double t = 1e9; int k = -1;
    if (in) { t = hit(o, d, in - 1, 1, &n); if (t < 0) return 90; k = in - 1; }
    else { for (int i = 0; i < 2; i++) { double u = hit(o, d, i, 0, &m); if (u > 0 && u < t) { t = u; n = m; k = i; } } double u = d.y < 0 ? -o.y / d.y : 1e9; if (u > 0 && u < t) { V q = ad(o, d, u); double w = .03 * env(ad(d, v(0, 1, 0), -2 * d.y)); double sh = 1; for (int i = 0; i < 2; i++) if (hit(ad(q, v(0, 1, 0), 1e-5), nm(v(.3, 1, -.2)), i, 0, &m) > 0) sh = .82; return desk(q.x, q.z) * sh + w; } if (k < 0) return env(d); }
    V p = ad(o, d, t); if (in && p.y < 1e-5 && n.y < -.5) return desk(p.x, p.z) * .9;   // 底は机に密着
    double c = -dt(d, n), eta = 1 / 1.49; if (in) { n = ad(v(0, 0, 0), n, -1); c = -dt(d, n); eta = 1.49; }
    double s2 = eta * eta * (1 - c * c); V r = nm(ad(d, n, 2 * c)); if (s2 >= 1) return .97 * tr(ad(p, r, 1e-6), r, in, dep + 1);
    double ct = sqrt(1 - s2), rs = (eta * c - ct) / (eta * c + ct), rp = (c - eta * ct) / (c + eta * ct), F = (rs * rs + rp * rp) / 2; V q = nm(ad(ad(v(0, 0, 0), d, eta), n, eta * c - ct));
    double g = (1 - F) * tr(ad(p, q, 1e-6), q, in ? 0 : k + 1, dep + 1); if (F > .01) g += F * tr(ad(p, r, 1e-6), r, in, dep + 1); return g * .97;
}
int main(int ac, char **av) {
    int n = atoi(av[2]); char f[300]; sprintf(f, "%s/poses.txt", av[1]); FILE *P = fopen(f, "w"); unsigned char *im = malloc(1920 * 1080);
    for (int i = 0; i < n; i++) {
        double a = -.9 + 2.6 * i / n, h = .20 + .10 * sin(i * .13), r = .24 + .03 * cos(i * .2); V o = v(r * sin(a), h, r * cos(a)), z = nm(ad(v(.005, .02, .005), o, -1)), x = nm(cr(z, v(0, 1, 0))), y = cr(z, x);
        #pragma omp parallel for schedule(dynamic, 8)
        for (int w = 0; w < 1080; w++) { unsigned q = w * 7919 + i * 104729 + 1; for (int u = 0; u < 1920; u++) { double g = 0; for (int k = 0; k < 2; k++) { double X = (u + .25 + .5 * k - 960) / 1743, Y = (w + .25 + .5 * k - 540) / 1743; g += tr(o, nm(ad(ad(z, x, X), y, Y)), 0, 0) / 2; }
            double e = 0; for (int k = 0; k < 4; k++) { q = q * 1664525u + 1013904223u; e += (q >> 16) / 65536. - .5; } g += e * 4; im[w * 1920 + u] = g < 0 ? 0 : g > 255 ? 255 : g; } }
        sprintf(f, "%s/%03d.pgm", av[1], i); FILE *F = fopen(f, "wb"); fprintf(F, "P5 1920 1080 255\n"); fwrite(im, 1, 1920 * 1080, F); fclose(F);
        fprintf(P, "%g %g %g %g %g %g %g %g %g %g %g %g\n", x.x, y.x, z.x, x.y, y.y, z.y, x.z, y.z, z.z, o.x, o.y, o.z);
    }
}
