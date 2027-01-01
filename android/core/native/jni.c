// Lets Kotlin call the kernels in nn.c.
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#define F(type, name, ...) JNIEXPORT type JNICALL Java_org_opendarts_vision_Native_##name(JNIEnv* e, jobject self, ##__VA_ARGS__)
#define P(x) ((void*)(intptr_t)(x))

void conv1(const float*, float*, int, int, int, const float*, const float*, int);
void conv3s2(const float*, float*, int, int, int, int, const float*, const float*, int);
void convdw(const float*, float*, int, int, int, int, int, int, const float*, const float*, int, float*);
void add(float*, const float*, int);
void upadd(float*, const float*, int, int, int);
void warp(const unsigned char*, int, int, const float*, float*, int, int, int);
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

F(void, conv1, jlong i, jlong o, jint ci, jint co, jint n, jlong w, jlong b, jint relu) { conv1(P(i), P(o), ci, co, n, P(w), P(b), relu); }
F(void, conv3s2, jlong i, jlong o, jint ci, jint co, jint h, jint w, jlong wt, jlong b, jint relu) { conv3s2(P(i), P(o), ci, co, h, w, P(wt), P(b), relu); }
F(void, convdw, jlong i, jlong o, jint c, jint h, jint w, jint k, jint s, jint p, jlong wt, jlong b, jint relu, jlong tmp) { convdw(P(i), P(o), c, h, w, k, s, p, P(wt), P(b), relu, P(tmp)); }
F(void, add, jlong a, jlong b, jint n) { add(P(a), P(b), n); }
F(void, upadd, jlong a, jlong b, jint c, jint h, jint w) { upadd(P(a), P(b), c, h, w); }
F(void, warp, jlong src, jint sw, jint sh, jfloatArray m, jlong out, jint dw, jint dh, jint ss) {
  float k[9];
  (*e)->GetFloatArrayRegion(e, m, 0, 9, k);
  if (!(*e)->ExceptionCheck(e)) warp(P(src), sw, sh, k, P(out), dw, dh, ss);
}
F(jbyteArray, thumb, jlong src, jint sw, jint sh, jint tw, jint th) {
  unsigned char t[160 * 160];
  if (tw < 1 || th < 1 || tw * th > (int)sizeof t) return 0;
  thumb(P(src), sw, sh, t, tw, th);
  jbyteArray a = (*e)->NewByteArray(e, tw * th);
  if (a) (*e)->SetByteArrayRegion(e, a, 0, tw * th, (jbyte*)t);
  return a;
}
