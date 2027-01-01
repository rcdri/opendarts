// Neural network kernels for opendarts. Planar float tensors (channel, row, column), no libc.
// The phone app builds it with the Android NDK. The web version builds it three times: relaxed SIMD (fused multiply-add),
// SIMD, and plain scalar. Clang's vector types turn into whatever the processor has, so there is only one source.
typedef unsigned char u8;
typedef unsigned long usize;
typedef float v4 __attribute__((vector_size(16), aligned(4)));
typedef float f4 __attribute__((vector_size(16)));
#ifdef __wasm__
#define EXPORT(n) __attribute__((export_name(#n)))
#define PACK static float packbuf[8 * 512 + 16]  // the web version has one thread and very little stack
#else
#define EXPORT(n)
#define PACK float packbuf[8 * 512 + 16]
#endif
#define EVEN(a, b) __builtin_shufflevector(a, b, 0, 2, 4, 6)

#ifdef __wasm_relaxed_simd__
#include <wasm_simd128.h>
#define MADD(acc, a, b) ((f4)wasm_f32x4_relaxed_madd((v128_t)(a), (v128_t)(b), (v128_t)(acc)))
#else
#define MADD(acc, a, b) ((acc) + (a) * (b))
#endif

static inline f4 ld(const float* p) { return (f4) * (const v4*)p; }
static inline void st(float* p, f4 v) { *(v4*)p = (v4)v; }
static inline f4 sp(float x) { return (f4){x, x, x, x}; }
static inline f4 pos(f4 v) {
#ifdef __wasm_simd128__
  return (f4)__builtin_wasm_max_f32x4(v, sp(0));
#elif defined __wasm__
  for (int i = 0; i < 4; i++) v[i] = v[i] > 0 ? v[i] : 0;  // there is no maths library to call
  return v;
#else
  return __builtin_elementwise_max(v, sp(0));
#endif
}

#ifdef __wasm__
extern u8 __heap_base;
static usize top = 0;

EXPORT(alloc) void* alloc(usize n) {
  if (!top) top = ((usize)&__heap_base + 63) & ~63ul;
  usize p = top;
  top = (top + n + 63) & ~63ul;
  usize have = __builtin_wasm_memory_size(0) * 65536;
  if (top > have && __builtin_wasm_memory_grow(0, (top - have + 65535) / 65536) == (usize)-1) return 0;
  return (void*)p;
}
EXPORT(mark) usize mark(void) { return top; }
EXPORT(release) void release(usize p) { top = p; }
#endif

// out[o][0..n] = sum_i w[o][i] * pack[i][0..8]. `k` inputs, 8 pixels at a time.
static void tile(const float* pack, int k, const float* w, const float* bias, int co, float* out, usize plane, int n, int relu) {
  int o = 0;
  float tmp[8];
  for (; o + 4 <= co; o += 4) {
    f4 a0 = sp(bias[o]), a1 = a0, b0 = sp(bias[o + 1]), b1 = b0, c0 = sp(bias[o + 2]), c1 = c0, d0 = sp(bias[o + 3]), d1 = d0;
    const float *wa = w + (usize)o * k, *wb = wa + k, *wc = wb + k, *wd = wc + k, *p = pack;
    for (int i = 0; i < k; i++, p += 8) {
      f4 x = ld(p), y = ld(p + 4), s;
      s = sp(wa[i]); a0 = MADD(a0, x, s); a1 = MADD(a1, y, s);
      s = sp(wb[i]); b0 = MADD(b0, x, s); b1 = MADD(b1, y, s);
      s = sp(wc[i]); c0 = MADD(c0, x, s); c1 = MADD(c1, y, s);
      s = sp(wd[i]); d0 = MADD(d0, x, s); d1 = MADD(d1, y, s);
    }
    if (relu) { a0 = pos(a0); a1 = pos(a1); b0 = pos(b0); b1 = pos(b1); c0 = pos(c0); c1 = pos(c1); d0 = pos(d0); d1 = pos(d1); }
    float* q = out + o * plane;
    if (n == 8) {
      st(q, a0); st(q + 4, a1); q += plane; st(q, b0); st(q + 4, b1); q += plane;
      st(q, c0); st(q + 4, c1); q += plane; st(q, d0); st(q + 4, d1);
    } else {
      f4 r[8] = {a0, a1, b0, b1, c0, c1, d0, d1};
      for (int j = 0; j < 4; j++, q += plane) { st(tmp, r[2 * j]); st(tmp + 4, r[2 * j + 1]); for (int x = 0; x < n; x++) q[x] = tmp[x]; }
    }
  }
  for (; o < co; o++) {
    f4 a0 = sp(bias[o]), a1 = a0;
    const float *wa = w + (usize)o * k, *p = pack;
    for (int i = 0; i < k; i++, p += 8) { f4 s = sp(wa[i]); a0 = MADD(a0, ld(p), s); a1 = MADD(a1, ld(p + 4), s); }
    if (relu) { a0 = pos(a0); a1 = pos(a1); }
    st(tmp, a0); st(tmp + 4, a1);
    float* q = out + o * plane;
    for (int x = 0; x < n; x++) q[x] = tmp[x];
  }
}

// The heavy kernels can do a part of the work, so that the phone app can share it between processor cores.
// Pixels from..to, where `from` is a multiple of 8.
void conv1_part(const float* in, float* out, int ci, int co, int n, const float* w, const float* b, int relu, int from, int to) {
  PACK;
  for (int x = from; x < to; x += 8) {
    int m = n - x < 8 ? n - x : 8;
    const float* s = in + x;
    float* p = packbuf;
    if (m == 8) for (int i = 0; i < ci; i++, s += n, p += 8) { st(p, ld(s)); st(p + 4, ld(s + 4)); }
    else for (int i = 0; i < ci; i++, s += n, p += 8) for (int j = 0; j < 8; j++) p[j] = j < m ? s[j] : 0;
    tile(packbuf, ci, w, b, co, out + x, n, m, relu);
  }
}
EXPORT(conv1) void conv1(const float* in, float* out, int ci, int co, int n, const float* w, const float* b, int relu) { conv1_part(in, out, ci, co, n, w, b, relu, 0, n); }

// 3x3, stride 2, padding 1. Output rows from..to.
void conv3s2_part(const float* in, float* out, int ci, int co, int h, int w, const float* wt, const float* b, int relu, int from, int to) {
  int oh = (h + 1) / 2, ow = (w + 1) / 2;
  usize plane = (usize)h * w;
  PACK;
  for (int y = from; y < to; y++)
    for (int x = 0; x < ow; x += 8) {
      int m = ow - x < 8 ? ow - x : 8;
      float* p = packbuf;
      int safe = x > 0 && 2 * (x + 8) + 1 < w;
      for (int c = 0; c < ci; c++)
        for (int dy = -1; dy <= 1; dy++) {
          int sy = 2 * y + dy;
          const float* r = in + c * plane + (usize)(sy < 0 ? 0 : sy) * w;
          for (int dx = -1; dx <= 1; dx++, p += 8) {
            if (sy < 0 || sy >= h) { st(p, sp(0)); st(p + 4, sp(0)); }
            else if (safe) {
              const float* s = r + 2 * x + dx;
              f4 e = ld(s), f = ld(s + 4), g = ld(s + 8), k = ld(s + 12);
              st(p, EVEN(e, f)); st(p + 4, EVEN(g, k));
            } else for (int j = 0; j < 8; j++) { int sx = 2 * (x + j) + dx; p[j] = sx >= 0 && sx < w && j < m ? r[sx] : 0; }
          }
        }
      tile(packbuf, 9 * ci, wt, b, co, out + (usize)y * ow + x, (usize)oh * ow, m, relu);
    }
}
EXPORT(conv3s2) void conv3s2(const float* in, float* out, int ci, int co, int h, int w, const float* wt, const float* b, int relu) { conv3s2_part(in, out, ci, co, h, w, wt, b, relu, 0, (h + 1) / 2); }

// depthwise k x k, stride 1 or 2. `tmp` holds one padded plane.
EXPORT(convdw) void convdw(const float* in, float* out, int c, int h, int w, int k, int s, int pad, const float* wt, const float* b, int relu, float* tmp) {
  int pw = w + 2 * pad + 8, oh = (h + 2 * pad - k) / s + 1, ow = (w + 2 * pad - k) / s + 1, kk = k * k;
  usize tot = (usize)pw * (h + 2 * pad);
  for (usize i = 0; i < tot; i++) tmp[i] = 0;
  int off[25];
  for (int i = 0; i < kk; i++) off[i] = (i / k) * pw + i % k;
  for (int ch = 0; ch < c; ch++) {
    const float* src = in + (usize)ch * h * w;
    for (int y = 0; y < h; y++) {
      float* d = tmp + (usize)(y + pad) * pw + pad; const float* q = src + (usize)y * w;
      int x = 0; for (; x + 4 <= w; x += 4) st(d + x, ld(q + x)); for (; x < w; x++) d[x] = q[x];
    }
    const float* W = wt + ch * kk;
    float* o = out + (usize)ch * oh * ow;
    f4 bias = sp(b[ch]);
    for (int y = 0; y < oh; y++, o += ow) {
      const float* r = tmp + (usize)y * s * pw;
      int x = 0;
      // several groups of pixels at once, because a processor can start the next sum before the last one is done
      if (s == 1) for (; x + 16 <= ow; x += 16) {
        f4 a0 = bias, a1 = bias, a2 = bias, a3 = bias;
        for (int i = 0; i < kk; i++) { const float* z = r + x + off[i]; f4 v = sp(W[i]); a0 = MADD(a0, ld(z), v); a1 = MADD(a1, ld(z + 4), v); a2 = MADD(a2, ld(z + 8), v); a3 = MADD(a3, ld(z + 12), v); }
        if (relu) { a0 = pos(a0); a1 = pos(a1); a2 = pos(a2); a3 = pos(a3); }
        st(o + x, a0); st(o + x + 4, a1); st(o + x + 8, a2); st(o + x + 12, a3);
      } else for (; x + 12 <= ow && x * 2 + k + 23 < pw; x += 12) {
        f4 a0 = bias, a1 = bias, a2 = bias;
        for (int i = 0; i < kk; i++) {
          const float* z = r + 2 * x + off[i]; f4 v = sp(W[i]), e = ld(z + 8), g = ld(z + 16);
          a0 = MADD(a0, EVEN(ld(z), ld(z + 4)), v); a1 = MADD(a1, EVEN(e, ld(z + 12)), v); a2 = MADD(a2, EVEN(g, ld(z + 20)), v);
        }
        if (relu) { a0 = pos(a0); a1 = pos(a1); a2 = pos(a2); }
        st(o + x, a0); st(o + x + 4, a1); st(o + x + 8, a2);
      }
      for (; x < ow; x += 4) {
        f4 a = bias;
        const float* q = r + x * s;
        if (s == 1) for (int i = 0; i < kk; i++) a = MADD(a, ld(q + off[i]), sp(W[i]));
        else if (x + 4 <= ow && x * 2 + k + 7 < pw) for (int i = 0; i < kk; i++) { const float* z = q + off[i]; a = MADD(a, EVEN(ld(z), ld(z + 4)), sp(W[i])); }
        else for (int j = 0; j < 4 && x + j < ow; j++) { float v = 0; for (int i = 0; i < kk; i++) v += q[off[i] + 2 * j] * W[i]; a[j] += v; }
        if (relu) a = pos(a);
        if (x + 4 <= ow) st(o + x, a); else for (int j = 0; x + j < ow; j++) o[x + j] = a[j];
      }
    }
  }
}

EXPORT(add) void add(float* a, const float* b, int n) {
  int i = 0;
  for (; i + 4 <= n; i += 4) st(a + i, ld(a + i) + ld(b + i));
  for (; i < n; i++) a[i] += b[i];
}

// a += nearest-neighbour 2x enlargement of b (b is c x h x w)
EXPORT(upadd) void upadd(float* a, const float* b, int c, int h, int w) {
  int W = 2 * w;
  for (int ch = 0; ch < c; ch++)
    for (int y = 0; y < h; y++, b += w)
      for (int t = 0; t < 2; t++, a += W)
        for (int x = 0; x < w; x++) { a[2 * x] += b[x]; a[2 * x + 1] += b[x]; }
}

// Perspective warp of an RGBA photo into planar RGB scaled to -1..1. m maps output pixel -> photo pixel (row major 3x3).
// ss > 1 averages ss x ss samples per output pixel, for shrinking. Outside the photo is black, as in training.
// Output rows from..to.
void warp_part(const u8* src, int sw, int sh, const float* m, float* out, int dw, int dh, int ss, int from, int to) {
  usize pl = (usize)dw * dh;
  float inv = 1.0f / ss, norm = 2.0f / 255.0f / (ss * ss);
  for (int y = from; y < to; y++)
    for (int x = 0; x < dw; x++) {
      f4 acc = sp(0);
      for (int j = 0; j < ss; j++)
        for (int i = 0; i < ss; i++) {
          float u = x + (i + 0.5f) * inv - 0.5f, v = y + (j + 0.5f) * inv - 0.5f;
          float z = 1.0f / (m[6] * u + m[7] * v + m[8]);
          float px = (m[0] * u + m[1] * v + m[2]) * z, py = (m[3] * u + m[4] * v + m[5]) * z;
          if (!(z > 0 && px > -1 && py > -1 && px < sw && py < sh)) continue;
          int ix = (int)(px + 1) - 1, iy = (int)(py + 1) - 1;
          float fx = px - ix, fy = py - iy;
          for (int q = 0; q < 4; q++) {
            int X = ix + (q & 1), Y = iy + (q >> 1);
            if (X < 0 || Y < 0 || X >= sw || Y >= sh) continue;
            const u8* s = src + 4 * ((usize)Y * sw + X);
            float k = ((q & 1) ? fx : 1 - fx) * ((q >> 1) ? fy : 1 - fy);
            acc += sp(k) * (f4){(float)s[0], (float)s[1], (float)s[2], 0};
          }
        }
      usize o = (usize)y * dw + x;
      out[o] = acc[0] * norm - 1; out[o + pl] = acc[1] * norm - 1; out[o + 2 * pl] = acc[2] * norm - 1;
    }
}
EXPORT(warp) void warp(const u8* src, int sw, int sh, const float* m, float* out, int dw, int dh, int ss) { warp_part(src, sw, sh, m, out, dw, dh, ss, 0, dh); }

// Tiny grey thumbnail used to notice movement. Averages step x step blocks of the green channel.
EXPORT(thumb) void thumb(const u8* src, int sw, int sh, u8* out, int tw, int th) {
  for (int y = 0; y < th; y++) {
    int y0 = y * sh / th, y1 = (y + 1) * sh / th;
    for (int x = 0; x < tw; x++) {
      int x0 = x * sw / tw, x1 = (x + 1) * sw / tw, s = 0, n = 0;
      for (int j = y0; j < y1; j += 2) for (int i = x0; i < x1; i += 2) { const u8* p = src + 4 * ((usize)j * sw + i); s += p[0] + 2 * p[1] + p[2]; n += 4; }
      out[y * tw + x] = n ? s / n : 0;
    }
  }
}
