// Lets Kotlin call the kernels in nn.c.
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "pool.h"

#define F(type, name, ...) JNIEXPORT type JNICALL Java_org_opendarts_vision_Native_##name(JNIEnv* e, jobject self, ##__VA_ARGS__)
#define P(x) ((void*)(intptr_t)(x))

void conv1_part(const float*, float*, int, int, int, const float*, const float*, int, int, int);
void conv3s2_part(const float*, float*, int, int, int, int, const float*, const float*, int, int, int);
void convdw(const float*, float*, int, int, int, int, int, int, const float*, const float*, int, float*);
void add(float*, const float*, int);
void upadd(float*, const float*, int, int, int);
void warp_part(const unsigned char*, int, int, const float*, float*, int, int, int, int, int);
void thumb(const unsigned char*, int, int, unsigned char*, int, int);

F(jlong, alloc, jlong n) {
  void* p = 0;
  if (!posix_memalign(&p, 64, (size_t)n + 64)) { memset(p, 0, (size_t)n + 64); return (jlong)(intptr_t)p; }
  (*e)->ThrowNew(e, (*e)->FindClass(e, "java/lang/OutOfMemoryError"), "Not enough memory for the scoring engine");
  return 0;
}
F(void, free, jlong p) { free(P(p)); }
F(jobject, view, jlong p, jlong n) { return (*e)->NewDirectByteBuffer(e, P(p), n); }
F(void, put, jlong p, jfloatArray a) { (*e)->GetFloatArrayRegion(e, a, 0, (*e)->GetArrayLength(e, a), P(p)); }
F(void, get, jlong p, jfloatArray a) { (*e)->SetFloatArrayRegion(e, a, 0, (*e)->GetArrayLength(e, a), P(p)); }
F(void, copy, jlong from, jlong to, jlong n) { memcpy(P(to), P(from), (size_t)n); }
F(void, frame, jobject src, jint stride, jint w, jint h, jlong to) {
  const unsigned char* s = (*e)->GetDirectBufferAddress(e, src);
  jlong have = (*e)->GetDirectBufferCapacity(e, src);
  if (!s || w <= 0 || h <= 0 || stride < 4 * w || have < (jlong)stride * (h - 1) + 4 * w) { (*e)->ThrowNew(e, (*e)->FindClass(e, "java/lang/IllegalArgumentException"), "Bad camera picture"); return; }
  for (int y = 0; y < h; y++) memcpy((unsigned char*)P(to) + (size_t)y * w * 4, s + (size_t)y * stride, (size_t)w * 4);
}

// ---- the heavy ones, shared between processor cores ----
// Part i of `parts`, cut at multiples of `step`.
#define FROM(i, parts, all, step) ((int)((long long)(((all) + (step) - 1) / (step)) * (i) / (parts)) * (step))
#define TO(i, parts, all, step) ((i) + 1 == (parts) ? (all) : FROM((i) + 1, parts, all, step))
// Enough parts to even out fast and slow cores, but not so many that handing them out costs more than it brings. `cost` is in multiplications.
static int cut(long long cost, int most) {
  long long n = cost / 60000, top = 4 * pool_size();
  if (n > top) n = top;
  if (n > most) n = most;
  return n < 1 ? 1 : (int)n;
}

typedef struct { const float *in, *w, *b; float *out, *tmp; int ci, co, h, wi, k, s, p, relu, parts; long pad; } Conv;
static void part1(const void* q, int i, int core) { const Conv* c = q; conv1_part(c->in, c->out, c->ci, c->co, c->wi, c->w, c->b, c->relu, FROM(i, c->parts, c->wi, 8), TO(i, c->parts, c->wi, 8)); }
static void part3(const void* q, int i, int core) { const Conv* c = q; int oh = (c->h + 1) / 2; conv3s2_part(c->in, c->out, c->ci, c->co, c->h, c->wi, c->w, c->b, c->relu, FROM(i, c->parts, oh, 1), TO(i, c->parts, oh, 1)); }
static void partdw(const void* q, int i, int core) {
  const Conv* c = q; int a = FROM(i, c->parts, c->ci, 1), z = TO(i, c->parts, c->ci, 1);
  size_t in = (size_t)c->h * c->wi, out = (size_t)((c->h + 2 * c->p - c->k) / c->s + 1) * ((c->wi + 2 * c->p - c->k) / c->s + 1);
  convdw(c->in + a * in, c->out + a * out, z - a, c->h, c->wi, c->k, c->s, c->p, c->w + a * c->k * c->k, c->b + a, c->relu, c->tmp + core * c->pad);
}
F(jint, cores) { return pool_size(); }
F(void, conv1, jlong i, jlong o, jint ci, jint co, jint n, jlong w, jlong b, jint relu) {
  Conv c = {.in = P(i), .w = P(w), .b = P(b), .out = P(o), .ci = ci, .co = co, .wi = n, .relu = relu, .parts = cut((long long)ci * co * n, (n + 7) / 8)};
  pool_run(part1, &c, c.parts);
}
F(void, conv3s2, jlong i, jlong o, jint ci, jint co, jint h, jint w, jlong wt, jlong b, jint relu) {
  Conv c = {.in = P(i), .w = P(wt), .b = P(b), .out = P(o), .ci = ci, .co = co, .h = h, .wi = w, .relu = relu, .parts = cut(9LL * ci * co * h * w / 4, (h + 1) / 2)};
  pool_run(part3, &c, c.parts);
}
// `tmp` has room for `pad` numbers for every core.
F(void, convdw, jlong i, jlong o, jint n, jint h, jint w, jint k, jint s, jint p, jlong wt, jlong b, jint relu, jlong tmp, jlong pad) {
  Conv c = {.in = P(i), .w = P(wt), .b = P(b), .out = P(o), .tmp = P(tmp), .ci = n, .h = h, .wi = w, .k = k, .s = s, .p = p, .relu = relu, .pad = (long)pad, .parts = cut((long long)n * h * w * k * k / (s * s), n)};
  pool_run(partdw, &c, c.parts);
}
F(void, add, jlong a, jlong b, jint n) { add(P(a), P(b), n); }
F(void, upadd, jlong a, jlong b, jint c, jint h, jint w) { upadd(P(a), P(b), c, h, w); }
typedef struct { const unsigned char* src; float* out; const float* m; int sw, sh, dw, dh, ss, parts; } Warp;
static void partwarp(const void* q, int i, int core) { const Warp* c = q; warp_part(c->src, c->sw, c->sh, c->m, c->out, c->dw, c->dh, c->ss, FROM(i, c->parts, c->dh, 1), TO(i, c->parts, c->dh, 1)); }
F(void, warp, jlong src, jint sw, jint sh, jfloatArray m, jlong out, jint dw, jint dh, jint ss) {
  float k[9];
  (*e)->GetFloatArrayRegion(e, m, 0, 9, k);
  if ((*e)->ExceptionCheck(e)) return;
  Warp c = {.src = P(src), .out = P(out), .m = k, .sw = sw, .sh = sh, .dw = dw, .dh = dh, .ss = ss, .parts = cut(40LL * dw * dh * ss * ss, dh)};
  pool_run(partwarp, &c, c.parts);
}
F(jbyteArray, thumb, jlong src, jint sw, jint sh, jint tw, jint th) {
  unsigned char t[160 * 160];
  if (tw < 1 || th < 1 || tw * th > (int)sizeof t) return 0;
  thumb(P(src), sw, sh, t, tw, th);
  jbyteArray a = (*e)->NewByteArray(e, tw * th);
  if (a) (*e)->SetByteArrayRegion(e, a, 0, tw * th, (jbyte*)t);
  return a;
}
