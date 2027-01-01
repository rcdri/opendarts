// dartsim - a small purpose-built ray tracer that makes labelled photos of dartboards.
//
// World frame: millimetres, board face is the plane z = 0, x right, y up, z towards the thrower.
// Everything about a picture (board, wires, darts, damage, room, lamps, camera) is drawn at random
// from one seed, so any image can be reproduced from its seed alone.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>

namespace {

constexpr float PI = 3.14159265358979f;

struct V3 {
  float x = 0, y = 0, z = 0;
  V3() = default;
  V3(float a, float b, float c) : x(a), y(b), z(c) {}
  explicit V3(float a) : x(a), y(a), z(a) {}
};
inline V3 operator+(V3 a, V3 b) { return {a.x + b.x, a.y + b.y, a.z + b.z}; }
inline V3 operator-(V3 a, V3 b) { return {a.x - b.x, a.y - b.y, a.z - b.z}; }
inline V3 operator*(V3 a, V3 b) { return {a.x * b.x, a.y * b.y, a.z * b.z}; }
inline V3 operator*(V3 a, float s) { return {a.x * s, a.y * s, a.z * s}; }
inline float dot(V3 a, V3 b) { return a.x * b.x + a.y * b.y + a.z * b.z; }
inline V3 cross(V3 a, V3 b) { return {a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x}; }
inline float len(V3 a) { return std::sqrt(dot(a, a)); }
inline V3 norm(V3 a) { return a * (1.f / std::max(1e-12f, len(a))); }
inline V3 mix(V3 a, V3 b, float t) { return a * (1 - t) + b * t; }
inline float clampf(float v, float a, float b) { return v < a ? a : (v > b ? b : v); }
inline float smooth(float a, float b, float x) { float t = clampf((x - a) / (b - a), 0, 1); return t * t * (3 - 2 * t); }

struct Rng {  // splitmix64
  uint64_t s;
  explicit Rng(uint64_t seed) : s(0) {  // scramble first: nearby seeds must not share a stream
    seed ^= seed >> 33; seed *= 0xff51afd7ed558ccdull; seed ^= seed >> 33; seed *= 0xc4ceb9fe1a85ec53ull; s = seed ^ (seed >> 33) ^ 0x5851F42D4C957F2Dull;
  }
  uint64_t next() {
    uint64_t z = (s += 0x9E3779B97F4A7C15ull);
    z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ull;
    z = (z ^ (z >> 27)) * 0x94D049BB133111EBull;
    return z ^ (z >> 31);
  }
  float u() { return (next() >> 40) * (1.f / 16777216.f); }
  float u(float a, float b) { return a + (b - a) * u(); }
  bool p(float q) { return u() < q; }
  int i(int n) { return int(next() % uint64_t(n)); }
  float n() { return std::sqrt(-2 * std::log(std::max(1e-7f, u()))) * std::cos(2 * PI * u()); }
  float n(float m, float s) { return m + s * n(); }
  float logu(float a, float b) { return a * std::pow(b / a, u()); }
};

inline float hash2(int x, int y, uint32_t s) {
  uint32_t h = uint32_t(x) * 374761393u + uint32_t(y) * 668265263u + s * 2147483647u;
  h = (h ^ (h >> 13)) * 1274126177u;
  return ((h ^ (h >> 16)) & 0xffffff) * (1.f / 16777216.f);
}
inline float vnoise(float x, float y, uint32_t s) {
  int ix = int(std::floor(x)), iy = int(std::floor(y));
  float fx = x - ix, fy = y - iy;
  fx = fx * fx * (3 - 2 * fx); fy = fy * fy * (3 - 2 * fy);
  float a = hash2(ix, iy, s), b = hash2(ix + 1, iy, s), c = hash2(ix, iy + 1, s), d = hash2(ix + 1, iy + 1, s);
  return (a + (b - a) * fx) * (1 - fy) + (c + (d - c) * fx) * fy;
}
inline float fbm(float x, float y, uint32_t s, int oct) {
  float v = 0, a = 0.5f;
  for (int i = 0; i < oct; i++) { v += a * vnoise(x, y, s + i * 17); x *= 2.03f; y *= 2.03f; a *= 0.5f; }
  return v;
}

struct Material { V3 albedo{0.5f, 0.5f, 0.5f}; float spec = 0, gloss = 20, metal = 0, trans = 0, glow = 0; };

struct Hit { float t = 1e9f; V3 p, n; Material m; };

// ---- darts -----------------------------------------------------------------------------------

struct Frustum { float s0, s1, r0, r1; int mat; };

struct DartPart {  // frustums that share an axis; `a` points away from the board
  V3 o, a, u, v;
  Frustum f[8]; int nf = 0;
  float smax = 0, rmax = 0;
  void setAxis(V3 origin, V3 axis, float roll) {
    o = origin; a = norm(axis);
    V3 h = std::fabs(a.y) < 0.9f ? V3(0, 1, 0) : V3(1, 0, 0);
    V3 e1 = norm(cross(h, a)), e2 = cross(a, e1);
    u = e1 * std::cos(roll) + e2 * std::sin(roll);
    v = cross(a, u);
  }
  void add(float s0, float s1, float r0, float r1, int mat) {
    if (nf < 8 && s1 > s0) f[nf++] = {s0, s1, r0, r1, mat};
    smax = std::max(smax, s1); rmax = std::max({rmax, r0, r1});
  }
};

struct Fin { V3 dir, nrm; float curl; bool on; float tear; uint32_t seed; };

struct Dart {
  V3 tip;
  DartPart front, back;   // front: needle + barrel, back: shaft + flight (can be bent)
  Fin fins[4]; float finS0, finLen, finW; int finShape;
  V3 finC1, finC2; int finPat; float finTrans, finSpec; uint32_t finSeed;
  Material mats[4];       // 0 needle, 1 barrel, 2 shaft, 3 collar
  float knurl, knurlF;
  V3 bc; float br;        // bounding sphere
};

struct Capsule { V3 a, b; float r; Material m; };
struct Card { V3 c, u, v, n; float hu, hv; Material m; int pat; V3 c2; uint32_t seed; };

struct Fleck { float x, y, c, s, len, r, a; V3 col; };  // a worn spot, or a mark dragged by a point when `len` is not 0
struct Light { int type; V3 pos; float rad; V3 col; V3 center; float ringR; };

// ---- scene -----------------------------------------------------------------------------------

struct Scene {
  // board
  V3 cream, black, red, green, outer, wireCol, numCol, logoA, logoB, surround, wall;
  float rBull, rOuter, rT0, rT1, rD0, rD1, rBoard, wireR, wireEnd, wireGloss;
  float sisal, wear, speck, holes, crack, fade, numZ, numWireShade;
  uint32_t seed; bool haveSurround; float surroundR, surroundZ; int wallPat; float wallScale; V3 wall2;
  float dirt;
  std::vector<V3> holeList; std::vector<Fleck> flecks;
  const uint8_t* tex = nullptr; int texN = 0;   // 3 channels: numbers, logo A, logo B (y down)
  std::vector<Dart> darts;
  std::vector<Capsule> caps;
  std::vector<Card> cards;
  std::vector<Light> lights;
  V3 ambient, envSky, envFloor; V3 envWin[2]; float envWinI;
  // camera
  int W, H; float fx, cx, cy; V3 cam, ex, ey, ez;
  float exposure; float gammaV; V3 wb; float bloom;
};

inline void ring(const Scene& s, V3 p, float& r, float& th) {
  r = std::sqrt(p.x * p.x + p.y * p.y);
  th = std::atan2(p.x, p.y);  // clockwise from 12 o'clock
}

// Distance from p to the closest wire centre line, plus the in-plane direction away from it.
inline float wireDist(const Scene& s, float x, float y, float r, float th, float& nx, float& ny) {
  float best = 1e9f; nx = ny = 0;
  float ir = 1.f / std::max(r, 1e-3f);
  const float rr[6] = {s.rBull, s.rOuter, s.rT0, s.rT1, s.rD0, s.rD1};
  for (float q : rr) {
    float d = r - q, a = std::fabs(d);
    if (a < best) { best = a; float g = d >= 0 ? 1.f : -1.f; nx = x * ir * g; ny = y * ir * g; }
  }
  if (r > s.rOuter && r < s.wireEnd) {
    float k = std::floor(th / (PI / 10)) * (PI / 10) + PI / 20;  // wires sit at 9 degrees + 18k
    float dth = th - k;
    float d = r * std::sin(dth), a = std::fabs(d);
    if (a < best) { best = a; float g = d >= 0 ? 1.f : -1.f; nx = std::cos(k) * g; ny = -std::sin(k) * g; }
  }
  return best;
}

inline void texSample(const Scene& s, float x, float y, float out[3]) {
  out[0] = out[1] = out[2] = 0;
  if (!s.tex) return;
  float k = s.texN / 460.f;
  float fx = (x + 230) * k - 0.5f, fy = (230 - y) * k - 0.5f;
  int ix = int(std::floor(fx)), iy = int(std::floor(fy));
  if (ix < 0 || iy < 0 || ix + 1 >= s.texN || iy + 1 >= s.texN) return;
  fx -= ix; fy -= iy;
  const uint8_t* p = s.tex + 3 * (iy * s.texN + ix); int st = 3 * s.texN;
  for (int c = 0; c < 3; c++)
    out[c] = ((p[c] * (1 - fx) + p[c + 3] * fx) * (1 - fy) + (p[st + c] * (1 - fx) + p[st + c + 3] * fx) * fy) * (1.f / 255);
}

Material boardMaterial(const Scene& s, V3 p, V3& n) {
  float r, th; ring(s, p, r, th);
  Material m; m.gloss = 8; m.spec = 0.015f;
  float t = th < 0 ? th + 2 * PI : th;
  int sec = int(std::floor((t + PI / 20) / (PI / 10))) % 20;
  bool dark = sec % 2 == 0;  // 20 is dark with red beds
  V3 col; bool bed = false;
  if (r < s.rBull) { col = s.red; bed = true; }
  else if (r < s.rOuter) { col = s.green; bed = true; }
  else if (r > s.rD1) col = s.outer;
  else if ((r > s.rT0 && r < s.rT1) || r > s.rD0) { col = dark ? s.red : s.green; bed = true; }
  else col = dark ? s.black : s.cream;

  // sisal: fibres seen end-on, plus large scale fading and smudges
  float f1 = vnoise(p.x * 1.1f, p.y * 1.1f, s.seed + 3), f2 = vnoise(p.x * 0.45f + 9, p.y * 0.45f, s.seed + 5);
  float big = fbm(p.x * 0.02f + 40, p.y * 0.02f + 40, s.seed + 7, 3);
  float lum = 1 + s.sisal * (f1 - 0.5f) + s.sisal * 0.7f * (f2 - 0.5f) + s.dirt * (big - 0.45f);
  bool light = !bed && !dark && r < s.rD1;
  if (light) {
    float sp = vnoise(p.x * 0.8f, p.y * 0.8f, s.seed + 21);
    lum *= 1 - s.speck * smooth(0.72f, 0.88f, sp);
  } else if (!bed) {
    float sp = vnoise(p.x * 0.9f, p.y * 0.9f, s.seed + 23);
    col = mix(col, V3(0.35f, 0.31f, 0.26f), s.speck * 0.55f * smooth(0.72f, 0.9f, sp));
  }
  // wear concentrates where people aim
  float w20 = std::exp(-((p.x) * (p.x) + (p.y - 103) * (p.y - 103)) / (2 * 28 * 28.f)) + 0.6f * std::exp(-r * r / (2 * 22 * 22.f)) +
              0.5f * std::exp(-((p.x + 32) * (p.x + 32) + (p.y + 98) * (p.y + 98)) / (2 * 22 * 22.f));
  float worn = clampf(s.wear * (0.25f + w20) * (0.6f + 0.8f * f2), 0, 0.75f);
  V3 wornCol = light ? V3(0.42f, 0.36f, 0.29f) : (bed ? col * 0.55f + V3(0.08f) : V3(0.20f, 0.17f, 0.14f));
  col = mix(col, wornCol, worn);
  if (s.fade > 0) { float g = (col.x + col.y + col.z) / 3; col = mix(col, V3(g), s.fade); }
  if (s.crack > 0 && r < s.rD0) {
    float c = std::fabs(fbm(p.x * 0.03f + 5, p.y * 0.03f, s.seed + 31, 3) - 0.45f);
    lum *= 1 - s.crack * (1 - smooth(0.f, 0.008f, c));
  }
  col = col * std::max(0.15f, lum);
  if (r > s.rD1) {
    float tx[3]; texSample(s, p.x, p.y, tx);
    col = mix(col, s.logoA, tx[1]); col = mix(col, s.logoB, tx[2]);
  }
  for (const Fleck& k : s.flecks) {
    float dx = p.x - k.x, dy = p.y - k.y, u = dx * k.c + dy * k.s, v = dy * k.c - dx * k.s; u -= clampf(u, -k.len, k.len);
    float q = (u * u + v * v) / (k.r * k.r);
    if (q < 1) col = mix(col, k.col, clampf(k.a * (1 - q) * (0.35f + 1.3f * vnoise(p.x * 1.7f, p.y * 1.7f, s.seed + 29)), 0, 1));
  }
  for (const V3& h : s.holeList) {
    float dx = p.x - h.x, dy = p.y - h.y, d2 = dx * dx + dy * dy;
    if (d2 < h.z * h.z) { col = col * 0.25f; break; }
  }
  m.albedo = col;
  n = V3(0.18f * (f1 - 0.5f) * s.sisal * 3, 0.18f * (f2 - 0.5f) * s.sisal * 3, 1);
  // wires
  float nx, ny, d = wireDist(s, p.x, p.y, r, th, nx, ny);
  if (d < s.wireR) {
    float q = d / s.wireR;
    n = V3(nx * q, ny * q, std::sqrt(std::max(0.05f, 1 - q * q)));
    m.albedo = s.wireCol; m.metal = 0.55f; m.spec = s.wireGloss; m.gloss = 30;
  }
  n = norm(n);
  return m;
}

inline float finWidth(int shape, float q) {  // q: 0 at the front of the flight, 1 at the tail
  switch (shape) {
    case 0: return q < 0.35f ? q / 0.35f : (q > 0.92f ? 1 - (q - 0.92f) * 2.2f : 1.f);                 // standard
    case 1: return 0.62f * (q < 0.45f ? q / 0.45f : 1.f);                                             // slim
    case 2: return q < 0.55f ? q / 0.55f : 1 - (q - 0.55f) / 0.45f * 0.9f;                            // kite
    case 3: return std::sin(PI * std::pow(clampf(q, 0, 1), 1.5f)) * 0.95f + 0.02f;                    // pear
    case 4: return 0.8f * std::sqrt(clampf(q * 1.6f, 0, 1));                                          // moulded plastic
    case 5: return q < 0.2f ? q / 0.2f * 0.75f : (q < 0.6f ? 0.75f + (q - 0.2f) * 0.6f : 1.f - (q - 0.6f) * 0.3f);
    default: return q;                                                                                // plain triangle
  }
}

inline bool hitSphere(V3 o, V3 d, V3 c, float r, float tmax) {
  V3 oc = c - o; float b = dot(oc, d), q = dot(oc, oc) - b * b;
  return q < r * r && b > -r && b - r < tmax;
}

bool hitPart(const DartPart& P, const Dart& D, V3 o, V3 d, Hit& h, bool any) {
  V3 oc = o - P.o;
  float oz = dot(oc, P.a), ox = dot(oc, P.u), oy = dot(oc, P.v);
  float dz = dot(d, P.a), dx = dot(d, P.u), dy = dot(d, P.v);
  // quick reject against the enclosing cylinder
  float A0 = dx * dx + dy * dy, B0 = ox * dx + oy * dy, C0 = ox * ox + oy * oy - P.rmax * P.rmax;
  if (B0 * B0 - A0 * C0 < 0) return false;
  bool got = false;
  for (int i = 0; i < P.nf; i++) {
    const Frustum& f = P.f[i];
    float k = (f.r1 - f.r0) / (f.s1 - f.s0), rb = f.r0 + k * (oz - f.s0);
    float A = A0 - k * k * dz * dz, B = B0 - k * rb * dz, C = ox * ox + oy * oy - rb * rb;
    float disc = B * B - A * C;
    if (disc >= 0 && std::fabs(A) > 1e-9f) {
      float t = (-B - std::sqrt(disc)) / A, s = oz + t * dz;
      if (t > 1e-2f && t < h.t && s >= f.s0 && s <= f.s1) {
        if (any) return true;
        float x = ox + t * dx, y = oy + t * dy, ir = 1.f / std::max(1e-4f, std::sqrt(x * x + y * y));
        V3 n = P.u * (x * ir) + P.v * (y * ir) - P.a * k;
        h.t = t; h.p = o + d * t; h.m = D.mats[f.mat];
        if (f.mat == 1 && D.knurl > 0) {
          float g = std::sin(s * D.knurlF);
          n = n + P.a * (g * D.knurl); h.m.albedo = h.m.albedo * (0.8f + 0.25f * g);
        }
        h.n = norm(n); got = true;
      }
    }
    // end caps
    if (std::fabs(dz) > 1e-6f) {
      for (int e = 0; e < 2; e++) {
        float sE = e ? f.s1 : f.s0, rE = e ? f.r1 : f.r0, t = (sE - oz) / dz;
        if ((e ? dz < 0 : dz > 0) && t > 1e-2f && t < h.t) {
          float x = ox + t * dx, y = oy + t * dy;
          if (x * x + y * y < rE * rE) {
            if (any) return true;
            h.t = t; h.p = o + d * t; h.n = P.a * (e ? 1.f : -1.f); h.m = D.mats[f.mat]; got = true;
          }
        }
      }
    }
  }
  return got;
}

bool hitFins(const Dart& D, V3 o, V3 d, Hit& h, bool any) {
  if (D.finLen <= 0) return false;
  bool got = false;
  const DartPart& P = D.back;
  for (int k = 0; k < 4; k++) {
    const Fin& F = D.fins[k];
    if (!F.on) continue;
    float dn = dot(d, F.nrm);
    if (std::fabs(dn) < 1e-6f) continue;
    float t = dot(P.o - o, F.nrm) / dn;
    if (t < 1e-2f || t >= h.t) continue;
    V3 p = o + d * t, q = p - P.o;
    float s = dot(q, P.a) - D.finS0, w = dot(q, F.dir);
    if (s < 0 || s > D.finLen || w < 0) continue;
    float qs = s / D.finLen, lim = finWidth(D.finShape, qs) * D.finW;
    if (F.tear > 0) {  // ragged, bitten edges
      float e = fbm(qs * 5, w * 0.12f, F.seed, 3);
      lim *= 1 - F.tear * smooth(0.35f, 0.62f, e);
      if (F.tear > 0.6f && qs > 0.45f + 0.4f * hash2(1, k, F.seed) + 0.15f * (e - 0.5f)) continue;
    }
    if (w > lim) continue;
    if (any) return true;
    float a = 0;  // flight print
    float pu = s * 0.12f, pv = w * 0.12f;
    switch (D.finPat) {
      case 1: a = std::fmod(pu * 1.3f + 100, 1.f) < 0.5f; break;
      case 2: a = std::fmod(pu + pv + 100, 1.f) < 0.5f; break;
      case 3: a = fbm(pu * 1.2f, pv * 1.2f + k * 3, D.finSeed, 3) > 0.47f; break;
      case 4: a = k % 2; break;
      case 5: a = w > lim * 0.75f || qs > 0.9f; break;
      case 6: a = smooth(0, 1, qs); break;
      case 7: { float cx = s - D.finLen * 0.62f, cy = w - D.finW * 0.5f; a = cx * cx + cy * cy < D.finW * D.finW * 0.09f; break; }
      default: break;
    }
    h.t = t; h.p = p; h.n = norm(F.nrm + P.a * (F.curl * (qs - 0.5f)) + F.dir * (F.curl * 0.6f * (w / D.finW - 0.4f)));
    h.m = Material(); h.m.albedo = mix(D.finC1, D.finC2, a); h.m.spec = D.finSpec; h.m.gloss = 40; h.m.trans = D.finTrans;
    got = true;
  }
  return got;
}

bool hitCapsule(const Capsule& c, V3 o, V3 d, Hit& h, bool any) {
  V3 ba = c.b - c.a, oa = o - c.a;
  float baba = dot(ba, ba), bard = dot(ba, d), baoa = dot(ba, oa), rdoa = dot(d, oa), oaoa = dot(oa, oa);
  float a = baba - bard * bard, b = baba * rdoa - baoa * bard, cc = baba * oaoa - baoa * baoa - c.r * c.r * baba;
  float disc = b * b - a * cc;
  if (disc < 0) return false;
  float t = (-b - std::sqrt(disc)) / std::max(a, 1e-9f), y = baoa + t * bard;
  if (!(y > 0 && y < baba)) {
    V3 oc = y <= 0 ? oa : o - c.b;
    b = dot(d, oc); float e = dot(oc, oc) - c.r * c.r; disc = b * b - e;
    if (disc < 0) return false;
    t = -b - std::sqrt(disc);
  }
  if (t < 1e-2f || t >= h.t) return false;
  if (any) return true;
  V3 p = o + d * t; float q = clampf(dot(p - c.a, ba) / baba, 0, 1);
  h.t = t; h.p = p; h.n = norm(p - (c.a + ba * q)); h.m = c.m;
  return true;
}

bool hitCard(const Card& c, V3 o, V3 d, Hit& h, bool any) {
  float dn = dot(d, c.n);
  if (std::fabs(dn) < 1e-6f) return false;
  float t = dot(c.c - o, c.n) / dn;
  if (t < 1e-2f || t >= h.t) return false;
  V3 p = o + d * t, q = p - c.c; float a = dot(q, c.u), b = dot(q, c.v);
  if (std::fabs(a) > c.hu || std::fabs(b) > c.hv) return false;
  if (any) return true;
  h.t = t; h.p = p; h.n = dn < 0 ? c.n : c.n * -1.f; h.m = c.m;
  float k = 0;
  if (c.pat == 1) k = std::fmod(a * 0.03f + 100, 1.f) < 0.5f;
  if (c.pat == 2) k = fbm(a * 0.02f, b * 0.02f, c.seed, 4) > 0.48f;
  if (c.pat == 3) k = (std::fmod(b * 0.04f + 100, 1.f) < 0.35f && hash2(int(std::floor(a * 0.05f)), int(std::floor(b * 0.04f)), c.seed) > 0.4f);
  h.m.albedo = mix(c.m.albedo, c.c2, k);
  return true;
}

bool hitSolids(const Scene& s, V3 o, V3 d, Hit& h, bool any) {
  bool got = false;
  for (const Dart& D : s.darts) {
    if (!hitSphere(o, d, D.bc, D.br, h.t)) continue;
    if (hitPart(D.front, D, o, d, h, any)) { if (any) return true; got = true; }
    if (hitPart(D.back, D, o, d, h, any)) { if (any) return true; got = true; }
    if (hitFins(D, o, d, h, any)) { if (any) return true; got = true; }
  }
  for (const Capsule& c : s.caps) if (hitCapsule(c, o, d, h, any)) { if (any) return true; got = true; }
  for (const Card& c : s.cards) if (hitCard(c, o, d, h, any)) { if (any) return true; got = true; }
  return got;
}

inline V3 wallColour(const Scene& s, float x, float y) {
  float k = 0; float q = s.wallScale;
  float fine = 1 + 0.12f * (vnoise(x * 0.5f, y * 0.5f, s.seed + 77) - 0.5f) + 0.2f * (fbm(x * 0.006f, y * 0.006f, s.seed + 78, 3) - 0.45f);
  switch (s.wallPat) {
    case 1: { float row = std::floor(y * q * 0.016f), bx = x * q * 0.005f + (int(row) & 1) * 0.5f, by = y * q * 0.016f;
              k = (by - std::floor(by) < 0.14f) || (bx - std::floor(bx) < 0.045f); fine *= 0.85f + 0.3f * hash2(int(std::floor(bx)), int(row), s.seed); break; }
    case 2: k = fbm(x * 0.004f * q, y * 0.05f * q, s.seed + 80, 4); break;                              // wood
    case 3: k = std::fmod(std::fabs(x) * 0.012f * q, 1.f) < 0.5f; break;                              // stripes
    case 4: k = vnoise(x * 0.35f, y * 0.35f, s.seed + 81) > 0.7f; break;                              // carpet flecks
    case 5: k = fbm(x * 0.012f * q, y * 0.012f * q, s.seed + 82, 4) > 0.5f; break;                      // wallpaper
    default: break;
  }
  return mix(s.wall, s.wall2, k) * fine;
}

// Closest surface along a primary ray.
bool trace(const Scene& s, V3 o, V3 d, Hit& h) {
  hitSolids(s, o, d, h, false);
  if (d.z < -1e-6f) {
    if (s.numZ > 0 && s.tex) {  // raised wire numbers and number ring
      float t = (s.numZ - o.z) / d.z;
      if (t > 0 && t < h.t) {
        V3 p = o + d * t; float r2 = p.x * p.x + p.y * p.y;
        if (r2 > 172 * 172.f && r2 < 226 * 226.f) {
          float tx[3]; texSample(s, p.x, p.y, tx);
          if (tx[0] > 0.45f) {
            h.t = t; h.p = p; h.m = Material(); h.m.albedo = s.numCol; h.m.spec = 0.25f * s.numWireShade; h.m.gloss = 25; h.m.metal = 0.3f * s.numWireShade;
            float e[3], g[3]; texSample(s, p.x + 0.6f, p.y, e); texSample(s, p.x, p.y + 0.6f, g);
            h.n = norm(V3((tx[0] - e[0]) * 2, (tx[0] - g[0]) * 2, 1));
          }
        }
      }
    }
    float t = -o.z / d.z;
    if (t > 0 && t < h.t) {
      V3 p = o + d * t; float r2 = p.x * p.x + p.y * p.y;
      if (r2 < s.rBoard * s.rBoard) {
        h.t = t; h.p = p; h.m = boardMaterial(s, p, h.n);
        if (s.numZ <= 0 && s.tex && r2 > s.rD1 * s.rD1) {
          float tx[3]; texSample(s, p.x, p.y, tx); h.m.albedo = mix(h.m.albedo, s.numCol, tx[0]);
        }
      }
    }
    if (s.haveSurround) {
      t = (s.surroundZ - o.z) / d.z;
      if (t > 0 && t < h.t) {
        V3 p = o + d * t; float r = std::sqrt(p.x * p.x + p.y * p.y);
        if (r >= s.rBoard + 1 && r < s.surroundR) {
          h.t = t; h.p = p; float e = smooth(s.surroundR - 25, s.surroundR, r);
          h.n = norm(V3(p.x / r * e * 1.5f, p.y / r * e * 1.5f, 1));
          h.m = Material(); h.m.albedo = s.surround * (0.9f + 0.2f * vnoise(p.x * 0.7f, p.y * 0.7f, s.seed + 90)); h.m.spec = 0.06f; h.m.gloss = 10;
        }
      }
    }
    t = (-38 - o.z) / d.z;
    if (t > 0 && t < h.t) {
      V3 p = o + d * t; float r = std::sqrt(p.x * p.x + p.y * p.y);
      h.t = t; h.p = p; h.n = V3(0, 0, 1); h.m = Material(); h.m.albedo = wallColour(s, p.x, p.y) * (0.35f + 0.65f * smooth(s.rBoard - 5, s.rBoard + 45, r)); h.m.spec = 0.02f;
    }
    // rim of the board
    float A = d.x * d.x + d.y * d.y, B = o.x * d.x + o.y * d.y, C = o.x * o.x + o.y * o.y - s.rBoard * s.rBoard, disc = B * B - A * C;
    if (disc > 0) {
      float q = (-B - std::sqrt(disc)) / A, z = o.z + q * d.z;
      if (q > 0 && q < h.t && z < 0 && z > -38) { h.t = q; h.p = o + d * q; h.n = norm(V3(h.p.x, h.p.y, 0)); h.m = Material(); h.m.albedo = s.outer * 0.8f; }
    }
  }
  return h.t < 1e8f;
}

inline V3 env(const Scene& s, V3 d) {
  V3 c = mix(s.envFloor, s.envSky, smooth(-0.6f, 0.8f, d.y));
  for (const V3& w : s.envWin) c = c + V3(s.envWinI) * smooth(0.93f, 0.985f, dot(d, w));
  return c;
}

V3 shade(const Scene& s, V3 d, Hit& h, Rng& g) {
  V3 n = h.n; bool flip = dot(n, d) > 0;
  if (flip) n = n * -1.f;
  V3 out(0.f);
  V3 org = h.p + n * 0.05f;
  // ambient with one occlusion probe
  {
    float u1 = g.u(), u2 = g.u() * 2 * PI, r = std::sqrt(u1);
    V3 t = norm(std::fabs(n.x) > 0.5f ? cross(n, V3(0, 1, 0)) : cross(n, V3(1, 0, 0))), b = cross(n, t);
    V3 w = t * (r * std::cos(u2)) + b * (r * std::sin(u2)) + n * std::sqrt(1 - u1);
    Hit q; q.t = 160; bool occ = hitSolids(s, org, w, q, true);
    if (!occ && w.z < 0 && org.z > 1) { float t0 = -org.z / w.z; V3 p = org + w * t0; if (t0 < 200 && p.x * p.x + p.y * p.y < 225 * 225) occ = true; }
    out = out + h.m.albedo * s.ambient * (occ ? 0.35f : 1.f);
  }
  for (const Light& L : s.lights) {
    V3 lp;
    if (L.type == 1) { float a = g.u() * 2 * PI; lp = L.center + V3(std::cos(a) * L.ringR, std::sin(a) * L.ringR, g.u(-6, 6)); }
    else lp = L.pos + V3(g.u(-1, 1), g.u(-1, 1), g.u(-1, 1)) * L.rad;
    V3 l = lp - org; float dist = len(l); l = l * (1.f / dist);
    float nl = dot(n, l), back = 0;
    if (h.m.trans > 0 && nl < 0) { back = -nl * h.m.trans; }
    if (nl <= 0 && back <= 0) continue;
    V3 so = nl > 0 ? org : h.p - n * 0.05f;
    Hit q; q.t = dist; if (hitSolids(s, so, l, q, true)) continue;
    if (l.z < 0 && so.z > 0) continue;  // behind the board plane
    float fall = L.type == 1 ? 1.f / (1 + dist * dist / (400 * 400.f)) * 2.0f : 1.f;
    V3 c = L.col * fall;
    out = out + h.m.albedo * c * (std::max(0.f, nl) * (1 - 0.6f * h.m.metal) + back);
    if (nl > 0 && h.m.spec > 0) {
      V3 hv = norm(l - d); float sp = std::pow(std::max(0.f, dot(n, hv)), h.m.gloss) * h.m.spec * (h.m.gloss + 8) * 0.12f;
      out = out + mix(V3(1.f), h.m.albedo * 1.6f, h.m.metal) * c * sp;
    }
  }
  if (h.m.metal > 0) { V3 r = d - n * (2 * dot(d, n)); out = out + h.m.albedo * env(s, r) * h.m.metal; }
  return out + h.m.albedo * h.m.glow;
}

// ---- random scene ----------------------------------------------------------------------------

V3 hsv(float h, float s, float v) {
  h = (h - std::floor(h)) * 6; int i = int(h); float f = h - i, p = v * (1 - s), q = v * (1 - s * f), t = v * (1 - s * (1 - f));
  switch (i) { case 0: return {v, t, p}; case 1: return {q, v, p}; case 2: return {p, v, t}; case 3: return {p, q, v}; case 4: return {t, p, v}; default: return {v, p, q}; }
}
V3 jitter(Rng& g, V3 c, float a) { return {clampf(c.x * (1 + g.n() * a), 0, 1), clampf(c.y * (1 + g.n() * a), 0, 1), clampf(c.z * (1 + g.n() * a), 0, 1)}; }

Material metalMat(Rng& g, int kind) {
  Material m; m.metal = 0.75f; m.spec = 0.6f; m.gloss = g.u(12, 60);
  switch (kind) {
    case 0: m.albedo = V3(0.45f, 0.45f, 0.47f) * g.u(0.6f, 1.2f); break;      // tungsten / steel
    case 1: m.albedo = V3(0.72f, 0.53f, 0.22f) * g.u(0.5f, 1.1f); break;      // brass
    case 2: m.albedo = V3(0.05f) * g.u(0.5f, 2.f); m.metal = 0.3f; break;     // black coated
    case 3: m.albedo = V3(0.75f, 0.76f, 0.78f); m.gloss = 80; break;          // chrome / nickel
    case 4: m.albedo = V3(0.40f, 0.25f, 0.13f) * g.u(0.6f, 1.2f); m.metal = 0.35f; m.gloss = 10; break;  // tarnished
    default: m.albedo = hsv(g.u(), g.u(0.3f, 1), g.u(0.3f, 0.9f)); m.metal = g.u(0, 0.5f); break;        // painted / plastic
  }
  return m;
}

struct DartStyle {
  float needle, needleR, barrel, barrelR, nose, shaft, shaftR, finLen, finW; int shape, barrelMat; bool plain;
  V3 c1, c2; int pat; float trans, spec; Material mats[4]; float knurl, knurlF, junk; int barrelShape;
};

DartStyle randomStyle(Rng& g, float junk) {
  DartStyle d{}; d.junk = junk;
  bool cheap = g.p(0.3f + 0.5f * junk);
  d.needle = g.u(18, 41); if (g.p(0.1f)) d.needle = g.u(5, 14);
  d.needleR = g.u(0.65f, 1.3f);
  d.barrel = cheap ? g.u(26, 48) : g.u(38, 58);
  d.barrelR = cheap ? g.u(3.4f, 5.6f) : g.u(2.7f, 3.8f);
  d.nose = g.u(3, 14); d.barrelShape = g.i(4);
  d.shaft = g.u(14, 52); d.shaftR = g.u(1.7f, 3.f);
  d.finLen = g.u(30, 50); d.finW = g.u(13, 23);
  float q = g.u(); d.shape = q < 0.42f ? 0 : q < 0.6f ? 1 : q < 0.72f ? 2 : q < 0.82f ? 3 : q < 0.9f ? 4 : q < 0.96f ? 5 : 6;
  d.barrelMat = cheap ? (g.p(0.55f) ? 1 : g.p(0.4f) ? 4 : 3 + 2 * g.i(2)) : (g.p(0.6f) ? 0 : g.p(0.5f) ? 2 : 5);
  d.mats[0] = metalMat(g, g.p(0.6f) ? 0 : g.p(0.8f) ? 2 : 1); if (g.p(0.3f)) { d.mats[0].albedo = d.mats[0].albedo * g.u(0.1f, 0.6f); d.mats[0].metal *= 0.5f; d.mats[0].spec *= g.u(0, 1); }
  d.mats[1] = metalMat(g, d.barrelMat);
  Material sh; float k = g.u();
  sh.albedo = k < 0.35f ? V3(g.u(0.01f, 0.06f)) : k < 0.5f ? V3(g.u(0.6f, 0.9f)) : hsv(g.u(), g.u(0.5f, 1), g.u(0.3f, 0.95f)); sh.spec = 0.25f; sh.gloss = 30;
  if (g.p(0.2f)) sh = metalMat(g, 3);
  d.mats[2] = sh; d.mats[3] = g.p(0.5f) ? metalMat(g, 3) : sh;
  k = g.u();
  auto fc = [&]() { float z = g.u(); return z < 0.18f ? V3(g.u(0.01f, 0.08f)) : z < 0.36f ? V3(g.u(0.65f, 0.92f)) : hsv(g.u(), g.u(0.55f, 1), g.u(0.25f, 0.95f)); };
  d.c1 = fc(); d.c2 = fc(); d.pat = g.p(0.4f) ? 0 : 1 + g.i(7);
  d.trans = g.p(0.5f) ? g.u(0.1f, 0.6f) : 0; d.spec = g.p(0.3f) ? g.u(0.2f, 0.8f) : g.u(0, 0.15f);
  d.knurl = g.p(0.75f) ? g.u(0.2f, 0.9f) : 0; d.knurlF = 2 * PI / g.u(1.2f, 4.f);
  return d;
}

Dart makeDart(Rng& g, const DartStyle& st, V3 tip, float junk, float pitchBias, float yawBias) {
  Dart D{}; D.tip = tip;
  float pitch, yaw;  // tail up / tail to the side, degrees
  if (g.p(0.05f + 0.1f * junk)) { pitch = g.u(-55, 45); yaw = g.u(-40, 40); }
  else { pitch = pitchBias + g.n(0, 6); yaw = yawBias + g.n(0, 5); }
  float cp = std::cos(pitch * PI / 180), sp = std::sin(pitch * PI / 180), cy = std::cos(yaw * PI / 180), sy = std::sin(yaw * PI / 180);
  V3 ax(cp * sy, sp, cp * cy); if (ax.z < 0.2f) ax.z = 0.2f; ax = norm(ax);
  float roll = g.u(0, 2 * PI);
  D.front.setAxis(tip, ax, roll);
  float vis = st.needle * g.u(0.35f, 1.f) + 1.5f;
  float b0 = vis, b1 = b0 + st.barrel, R = st.barrelR;
  D.front.add(-1, vis, st.needleR * 0.9f, st.needleR, 0);
  float nose = std::min(st.nose, st.barrel * 0.4f);
  D.front.add(b0, b0 + nose, R * 0.5f, R * (st.barrelShape == 1 ? 0.8f : 1.f), 1);
  if (st.barrelShape == 1) { D.front.add(b0 + nose, b0 + st.barrel * 0.45f, R * 0.8f, R, 1); D.front.add(b0 + st.barrel * 0.45f, b1, R, R * 0.7f, 1); }
  else if (st.barrelShape == 2) { D.front.add(b0 + nose, b0 + st.barrel * 0.5f, R, R * 0.78f, 1); D.front.add(b0 + st.barrel * 0.5f, b1, R * 0.78f, R * 0.95f, 1); }
  else if (st.barrelShape == 3) { D.front.add(b0 + nose, b0 + st.barrel * 0.35f, R, R, 1); D.front.add(b0 + st.barrel * 0.35f, b1, R * 1.f, R * 0.55f, 1); }
  else D.front.add(b0 + nose, b1, R, R * 0.95f, 1);

  bool noShaft = g.p(0.03f + 0.08f * junk), noFlight = noShaft || g.p(0.03f + 0.14f * junk);
  float bend = g.p(0.12f + 0.35f * junk) ? g.u(0.03f, 0.35f) : g.u(0, 0.02f); float ba = g.u(0, 2 * PI);
  V3 ax2 = norm(D.front.a + D.front.u * (bend * std::cos(ba)) + D.front.v * (bend * std::sin(ba)));
  D.back.setAxis(tip + D.front.a * b1, ax2, roll);
  float sl = noShaft ? 0 : st.shaft;
  if (!noShaft) { D.back.add(-0.5f, std::min(4.f, sl), st.shaftR * 1.25f, st.shaftR * 1.2f, 3); D.back.add(std::min(4.f, sl), sl + (noFlight ? 0 : 8), st.shaftR, st.shaftR * 0.85f, 2); }
  D.finLen = noFlight ? 0 : st.finLen; D.finW = st.finW; D.finShape = st.shape; D.finS0 = std::max(0.f, sl - 2);
  D.finC1 = st.c1; D.finC2 = st.c2; D.finPat = st.pat; D.finTrans = st.trans; D.finSpec = st.spec; D.finSeed = uint32_t(g.next());
  if (g.p(0.15f)) std::swap(D.finC1, D.finC2);
  float mess = g.p(0.2f + 0.6f * junk) ? g.u(0.1f, 0.6f) : 0.03f;
  for (int k = 0; k < 4; k++) {
    float a = k * PI / 2 + g.n(0, mess);
    Fin& F = D.fins[k]; F.dir = D.back.u * std::cos(a) + D.back.v * std::sin(a); F.nrm = norm(cross(D.back.a, F.dir));
    F.on = !g.p(0.01f + 0.16f * junk); F.tear = g.p(0.05f + 0.5f * junk) ? g.u(0.2f, 1) : 0; F.curl = g.n(0, 0.1f + 0.4f * junk); F.seed = uint32_t(g.next());
  }
  for (int i = 0; i < 4; i++) D.mats[i] = st.mats[i];
  D.knurl = st.knurl; D.knurlF = st.knurlF;
  float L = b1 + sl + D.finLen + 4; D.bc = tip + ax * (L * 0.5f); D.br = L * 0.5f + 24 + L * bend * 0.6f;
  return D;
}

void hangLight(Rng& g, Scene& s) {
  float style = g.u();
  auto tint = [&]() { float t = g.u(); return mix(V3(1.f, 0.80f, 0.58f), V3(0.85f, 0.93f, 1.f), t); };
  if (style < 0.35f) {  // LED surround ring
    Light L{}; L.type = 1; L.center = V3(g.n(0, 8), g.n(0, 8), g.u(60, 260)); L.ringR = g.u(270, 460); L.col = tint() * g.u(0.8f, 1.3f); s.lights.push_back(L);
    if (g.p(0.4f)) {  // visible lamp frame
      Material m; m.albedo = V3(g.p(0.75f) ? g.u(0.01f, 0.05f) : g.u(0.6f, 0.9f)); m.spec = 0.1f; int n = 28; float R = L.ringR + g.u(5, 20), z = L.center.z, r = g.u(6, 16);
      for (int i = 0; i < n; i++) { float a = 2 * PI * i / n, b = 2 * PI * (i + 1) / n; s.caps.push_back({V3(R * std::cos(a), R * std::sin(a), z), V3(R * std::cos(b), R * std::sin(b), z), r, m}); }
      int arms = 3 + g.i(2); float a0 = g.u(0, 6);
      for (int i = 0; i < arms; i++) { float a = a0 + 2 * PI * i / arms; V3 d(std::cos(a), std::sin(a), 0); s.caps.push_back({d * R + V3(0, 0, z), d * (R - 20) + V3(0, 0, -20), g.u(5, 14), m}); }
    }
  } else {
    int n = style < 0.75f ? 1 : 2 + g.i(2);
    for (int i = 0; i < n; i++) {
      Light L{}; L.type = 0; float a = g.u(0, 2 * PI);
      if (g.p(0.6f)) a = PI / 2 + g.n(0, 0.8f);  // most lamps are above
      L.pos = V3(std::cos(a) * g.u(200, 1800), std::sin(a) * g.u(200, 1600), g.u(250, 2200));
      L.rad = g.p(0.4f) ? g.u(4, 25) : g.u(40, 350); L.col = tint() * (g.u(0.5f, 1.4f) / (0.6f * n + 0.4f)); s.lights.push_back(L);
    }
  }
  s.ambient = tint() * g.logu(0.08f, 0.7f);
  s.envSky = tint() * g.u(0.3f, 1.2f); s.envFloor = V3(g.u(0.02f, 0.3f)); s.envWinI = g.u(0, 3);
  for (V3& w : s.envWin) w = norm(V3(g.u(-1, 1), g.u(-0.3f, 1), g.u(0.1f, 1)));
}

void roomClutter(Rng& g, Scene& s) {
  int n = g.p(0.5f) ? g.i(6) : 0;
  for (int i = 0; i < n; i++) {
    Card c{}; float a = g.u(0, 2 * PI), r = g.u(300, 900), hu = g.u(20, 220), hv = g.u(20, 300), z = g.p(0.7f) ? g.u(-36, 10) : g.u(10, 90);
    c.c = V3(std::cos(a) * r, std::sin(a) * r, z); float rot = g.p(0.8f) ? 0 : g.u(-0.4f, 0.4f);
    c.u = V3(std::cos(rot), std::sin(rot), 0); c.v = V3(-std::sin(rot), std::cos(rot), 0); c.n = V3(0, 0, 1); c.hu = hu; c.hv = hv;
    if (std::hypot(c.c.x, c.c.y) - std::hypot(hu, hv) < 245) continue;
    c.m.albedo = hsv(g.u(), g.u(0, 0.8f), g.u(0.05f, 0.9f)); c.c2 = hsv(g.u(), g.u(0, 0.9f), g.u(0.05f, 0.95f)); c.pat = g.i(4); c.seed = uint32_t(g.next()); s.cards.push_back(c);
  }
  if (g.p(0.12f)) {  // cabinet doors
    for (int side = -1; side <= 1; side += 2) {
      Card c{}; float w = g.u(120, 240); c.hu = w; c.hv = g.u(235, 330); float open = g.u(0, 0.9f);
      c.u = V3(std::cos(open) * side, 0, std::sin(open)); c.v = V3(0, 1, 0); c.n = norm(cross(c.u, c.v)); c.c = V3(side * 262.f, 0, 0) + c.u * w;
      c.m.albedo = V3(0.02f, 0.02f, 0.02f) + hsv(0.07f, 0.6f, g.u(0.05f, 0.6f)); c.c2 = V3(0.8f); c.pat = g.p(0.3f) ? 3 : 0; c.seed = 3; s.cards.push_back(c);
    }
  }
}

void intruder(Rng& g, Scene& s) {  // a hand reaching for the darts
  Material m; float tone = g.u(); m.albedo = mix(V3(0.80f, 0.56f, 0.43f), V3(0.20f, 0.11f, 0.07f), tone); m.spec = 0.05f; m.gloss = 12;
  float a = g.p(0.7f) ? g.u(-2.6f, -0.5f) : g.u(0, 6.28f); V3 to(g.u(-120, 120), g.u(-120, 120), g.u(30, 110));
  V3 dir = norm(V3(std::cos(a), std::sin(a), g.u(0.3f, 1.2f))); V3 palm = to + dir * g.u(60, 110);
  Material sl = m; if (g.p(0.6f)) sl.albedo = hsv(g.u(), g.u(0, 0.8f), g.u(0.05f, 0.8f));
  s.caps.push_back({palm, palm + dir * 70, g.u(26, 36), m}); s.caps.push_back({palm + dir * 60, palm + dir * 600, g.u(34, 52), sl});
  V3 side = norm(cross(dir, V3(0, 0, 1)));
  for (int i = 0; i < 4; i++) { V3 k = palm + side * ((i - 1.5f) * 17.f); V3 e = k - dir * g.u(35, 60) + side * g.n(0, 6) + V3(0, 0, g.u(-30, 5)); V3 e2 = e - dir * g.u(15, 35) + V3(0, 0, g.u(-30, 0)); if (e2.z < 9) e2.z = 9; s.caps.push_back({k, e, 9.5f, m}); s.caps.push_back({e, e2, 8.5f, m}); }
}

void setupBoard(Rng& g, Scene& s) {
  s.seed = uint32_t(g.next() & 0xffffff);
  s.cream = jitter(g, mix(V3(0.80f, 0.68f, 0.47f), V3(0.86f, 0.82f, 0.72f), g.u()), 0.06f) * g.u(0.8f, 1.05f);
  s.black = jitter(g, V3(0.017f, 0.016f, 0.017f), 0.2f) * g.logu(0.5f, 2.6f);
  s.red = jitter(g, V3(0.62f, 0.055f, 0.05f), 0.12f) * g.u(0.6f, 1.15f);
  s.green = jitter(g, mix(V3(0.02f, 0.26f, 0.10f), V3(0.03f, 0.36f, 0.16f), g.u()), 0.12f) * g.u(0.55f, 1.15f);
  if (g.p(0.05f)) { s.green = hsv(g.u(0.5f, 0.68f), 0.8f, g.u(0.2f, 0.6f)); }                         // blue and red boards
  if (g.p(0.03f)) { s.cream = hsv(g.u(0.08f, 0.17f), g.u(0.6f, 0.9f), 0.8f); }                        // yellow toys
  s.outer = g.p(0.93f) ? s.black * g.u(0.7f, 1.4f) : hsv(g.u(), 0.6f, g.u(0.05f, 0.4f));
  s.rBull = g.u(6.1f, 7.2f); s.rOuter = g.u(15.6f, 17.2f);
  float bed = g.u(8.8f, 10.8f); s.rT1 = 107 + g.n(0, 0.35f); s.rT0 = s.rT1 - bed; s.rD1 = 170 + g.n(0, 0.25f); s.rD0 = s.rD1 - bed; s.rBoard = 225.5f + g.n(0, 2);
  s.wireR = g.p(0.5f) ? g.u(0.28f, 0.6f) : g.u(0.6f, 1.05f); s.wireEnd = g.p(0.3f) ? s.rD1 : s.rD1 + g.u(3, 18);
  s.wireCol = V3(g.u(0.25f, 0.8f)); s.wireGloss = g.u(0.1f, 1.f);
  s.sisal = g.u(0.05f, 0.45f); s.dirt = g.p(0.5f) ? g.u(0, 0.25f) : g.u(0.2f, 0.8f); s.wear = g.p(0.55f) ? g.u(0, 0.2f) : g.u(0.2f, 1.1f);
  s.speck = g.u(0, 0.7f); s.crack = g.p(0.3f) ? g.u(0.1f, 0.6f) : 0; s.fade = g.p(0.2f) ? g.u(0.1f, 0.55f) : 0;
  s.numZ = g.p(0.7f) ? g.u(1.f, 9.f) : 0; s.numWireShade = g.u(); s.numCol = g.p(0.8f) ? V3(g.u(0.45f, 0.95f)) : g.p(0.5f) ? V3(g.u(0.1f, 0.4f)) : hsv(g.u(), 0.7f, 0.8f);
  s.logoA = g.p(0.5f) ? V3(g.u(0.5f, 0.95f)) : hsv(g.u(), g.u(0.5f, 1), g.u(0.4f, 0.95f)); s.logoB = g.p(0.5f) ? V3(0.7f, 0.05f, 0.05f) : hsv(g.u(), g.u(0.3f, 1), g.u(0.3f, 0.95f));
  int nh = g.p(0.5f) ? g.i(40) : g.i(12);
  for (int i = 0; i < nh; i++) { bool aim = g.p(0.6f); float r = std::sqrt(g.u()) * 172, a = g.u(0, 6.2832f); s.holeList.push_back(aim ? V3(g.n(0, 22), 100 + g.n(0, 26), g.u(0.4f, 1.1f)) : V3(r * std::sin(a), r * std::cos(a), g.u(0.4f, 1.1f))); }
  int nf = g.p(0.35f) ? 0 : g.p(0.5f) ? 1 + g.i(6) : 5 + g.i(30);
  for (int i = 0; i < nf; i++) {
    bool aim = g.p(0.35f); float r = std::sqrt(g.u()) * 168, a = g.u(0, 6.2832f), t = g.u(0, 3.1416f); Fleck k;
    k.x = aim ? g.n(0, 24) : r * std::sin(a); k.y = aim ? 95 + g.n(0, 30) : r * std::cos(a); k.c = std::cos(t); k.s = std::sin(t);
    k.len = g.p(0.25f) ? g.u(1, 9) : 0; k.r = k.len > 0 ? g.u(0.5f, 1.4f) : g.p(0.7f) ? g.u(0.8f, 3.f) : g.u(3, 6.5f); k.a = g.u(0.25f, 1.1f);
    k.col = g.p(0.7f) ? V3(0.5f, 0.47f, 0.42f) * g.u(0.3f, 1.5f) : V3(0.06f, 0.05f, 0.04f) * g.u(0.3f, 2.5f); s.flecks.push_back(k);
  }
  s.haveSurround = g.p(0.55f); s.surroundR = g.u(265, 370); s.surroundZ = g.u(-14, 3);
  s.surround = g.p(0.65f) ? V3(g.u(0.01f, 0.05f)) : hsv(g.u(), g.u(0.4f, 1), g.u(0.08f, 0.7f));
  s.wallPat = g.i(6); s.wallScale = g.u(0.6f, 1.6f); bool grey = g.p(0.55f);
  s.wall = grey ? V3(g.logu(0.03f, 0.9f)) * 1.f : hsv(g.u(), g.u(0.1f, 0.8f), g.u(0.05f, 0.9f)); s.wall = jitter(g, s.wall, 0.08f); s.wall2 = g.p(0.5f) ? s.wall * g.u(0.4f, 1.5f) : hsv(g.u(), g.u(0, 0.7f), g.u(0.05f, 0.9f));
}

void throwDarts(Rng& g, Scene& s, int count, float junk, float group) {
  bool same = g.p(0.75f); DartStyle st = randomStyle(g, junk);
  float pb = g.n(9, 8), yb = g.n(0, 7); bool cluster = group > 0 || g.p(0.5f);
  float aimR = 0, aimA = 0;
  auto aim = [&]() {
    float q = g.u();
    if (q < 0.35f) { aimR = 103; int o[4] = {0, 9, 11, 0}; aimA = (g.p(0.75f) ? o[g.i(4)] : g.i(20)) * PI / 10; }  // trebles, mostly 20 and 19
    else if (q < 0.5f) { aimR = 166; aimA = g.i(20) * PI / 10; }
    else if (q < 0.6f) { aimR = 0; aimA = 0; }
    else { aimR = std::sqrt(g.u()) * 172; aimA = g.u(0, 2 * PI); }
  };
  aim(); float spread = group > 0 ? g.logu(2.5f, group) : g.logu(4, 45);
  for (int i = 0; i < count; i++) {
    V3 tip;
    for (int k = 0; k < 40; k++) {
      if (!cluster) aim();
      tip = V3(aimR * std::sin(aimA) + g.n(0, spread), aimR * std::cos(aimA) + g.n(0, spread), 0);
      if (g.p(0.04f)) { float r = g.u(172, 218), a = g.u(0, 6.2832f); tip = V3(r * std::sin(a), r * std::cos(a), 0); }
      if (std::hypot(tip.x, tip.y) > 219) continue;
      bool ok = true; for (const Dart& D : s.darts) if (len(D.tip - tip) < 2.6f) ok = false;
      if (ok) break;
    }
    if (std::hypot(tip.x, tip.y) > 219) continue;
    if (!same) st = randomStyle(g, junk);
    s.darts.push_back(makeDart(g, st, tip, junk, pb, yb));
  }
}

void placeCamera(Rng& g, Scene& s, float minTilt, float maxTilt) {
  float tilt = (minTilt <= 0 && g.p(0.25f) ? g.u(0, 12) : g.u(std::max(5.f, minTilt), maxTilt)) * PI / 180, az = g.p(0.55f) ? g.n(-PI / 2, 0.9f) : g.u(0, 2 * PI);
  float dist = g.logu(380, 2600); V3 dir(std::sin(tilt) * std::cos(az), std::sin(tilt) * std::sin(az), std::cos(tilt));
  s.cam = dir * dist; if (s.cam.z < 90) s.cam.z = 90;
  float fill = g.p(0.75f) ? g.u(0.62f, 1.12f) : g.u(0.36f, 0.65f);
  static const int sizes[7][2] = {{800, 800}, {960, 720}, {720, 960}, {1024, 576}, {576, 1024}, {640, 480}, {480, 640}};
  int k = g.i(7); s.W = sizes[k][0]; s.H = sizes[k][1];
  V3 target(g.n(0, 22), g.n(0, 22), 0);
  s.ez = norm(target - s.cam); V3 up(0, 1, 0); if (std::fabs(dot(up, s.ez)) > 0.97f) up = V3(0, 0, 1);
  s.ex = norm(cross(s.ez, up)); s.ey = cross(s.ez, s.ex);  // image y points down
  float roll = g.p(0.75f) ? g.n(0, 0.14f) : g.u(-PI, PI); V3 a = s.ex * std::cos(roll) + s.ey * std::sin(roll), b = s.ey * std::cos(roll) - s.ex * std::sin(roll); s.ex = a; s.ey = b;
  // focal length so that the double ring fills the wanted part of the frame
  float ext = 0;
  for (int i = 0; i < 24; i++) { float t = i * PI / 12; V3 p(170 * std::sin(t), 170 * std::cos(t), 0); V3 q = p - s.cam; float z = dot(q, s.ez); ext = std::max({ext, std::fabs(dot(q, s.ex)) / z / (s.W * 0.5f), std::fabs(dot(q, s.ey)) / z / (s.H * 0.5f)}); }
  s.fx = fill * 0.92f / ext; s.fx = std::min(s.fx, 6.f * s.W); s.fx = std::max(s.fx, 0.45f * std::max(s.W, s.H));
  s.cx = s.W * 0.5f + g.n(0, 0.03f) * s.W; s.cy = s.H * 0.5f + g.n(0, 0.03f) * s.H;
}

}  // namespace

extern "C" {

struct DsConfig {
  int32_t darts;      // -1: random
  float junk;         // <0: random, 0 clean darts, 1 wrecked darts
  float min_tilt, max_tilt;  // degrees away from face-on
  int32_t spp;
  float hand_prob;
  int32_t size_cap;   // 0: no cap on image size
  float group;        // > 0: darts land in one tight group with at most this spread in mm
  int32_t show;      // draw only the first N darts, -1 for all. The rest of the scene stays the same
  int32_t throws;    // > 0: same room, board and camera, but this set of throws
};

struct DsLabels {
  int32_t w, h, n;
  float H[9];           // board mm -> pixels
  float tips[8 * 4];    // x mm, y mm, visible fraction of the front 55 mm, visible fraction of the whole dart
  float junk, tilt, hand;
};

// Rebuild the scene for a seed. Every random draw happens here, in a fixed order.
static bool buildScene(Rng& g, Scene& s, const DsConfig* cfg, const uint8_t* tex, int texN, float& junk) {
  setupBoard(g, s); s.tex = tex; s.texN = texN;
  hangLight(g, s); roomClutter(g, s);
  junk = cfg->junk >= 0 ? cfg->junk : (g.p(0.55f) ? g.u(0, 0.2f) : g.u(0.2f, 1.f));
  static const float cdf[8] = {0.10f, 0.28f, 0.50f, 0.88f, 0.93f, 0.97f, 0.99f, 1.f};
  int n = cfg->darts; if (n < 0) { float q = g.u(); n = 0; while (n < 7 && q > cdf[n]) n++; }
  if (cfg->throws > 0) { Rng t(uint64_t(cfg->throws) * 7919 + 17); throwDarts(t, s, n, junk, cfg->group); } else throwDarts(g, s, n, junk, cfg->group);
  bool hand = g.p(cfg->hand_prob); if (hand) intruder(g, s);
  placeCamera(g, s, cfg->min_tilt, cfg->max_tilt);
  if (cfg->size_cap > 0) { float k = float(cfg->size_cap) / std::max(s.W, s.H); if (k < 1) { s.W = int(s.W * k); s.H = int(s.H * k); s.fx *= k; s.cx *= k; s.cy *= k; } }
  if (cfg->show >= 0 && int(s.darts.size()) > cfg->show) s.darts.resize(cfg->show);
  return hand;
}

// Which dart does each pixel show? 0 for none, otherwise the index into the tip labels plus one.
int ds_ids(uint64_t seed, const DsConfig* cfg, uint8_t* ids, int32_t* w, int32_t* h) {
  Rng g(seed); Scene s; float junk;
  buildScene(g, s, cfg, nullptr, 0, junk);
  *w = s.W; *h = s.H; std::memset(ids, 0, size_t(s.W) * s.H);
#pragma omp parallel for schedule(dynamic, 8)
  for (int y = 0; y < s.H; y++)
    for (int x = 0; x < s.W; x++) {
      V3 d = norm(s.ex * ((x + 0.5f - s.cx) / s.fx) + s.ey * ((y + 0.5f - s.cy) / s.fx) + s.ez);
      Hit q; if (d.z < -1e-6f) q.t = -s.cam.z / d.z;
      int id = 0;
      for (size_t i = 0; i < s.darts.size(); i++) {
        const Dart& D = s.darts[i];
        if (!hitSphere(s.cam, d, D.bc, D.br, q.t)) continue;
        bool a = hitPart(D.front, D, s.cam, d, q, false), b = hitPart(D.back, D, s.cam, d, q, false), c = hitFins(D, s.cam, d, q, false);
        if (a || b || c) id = int(i) + 1;
      }
      if (id) { for (const Capsule& c : s.caps) if (hitCapsule(c, s.cam, d, q, true)) { id = 0; break; } }
      if (id) { for (const Card& c : s.cards) if (hitCard(c, s.cam, d, q, true)) { id = 0; break; } }
      ids[size_t(y) * s.W + x] = uint8_t(id);
    }
  return 0;
}

// Returns 0 on success. rgb must hold 1024*1024*3 bytes.
int ds_render(uint64_t seed, const DsConfig* cfg, const uint8_t* tex, int texN, uint8_t* rgb, DsLabels* lab) {
  Rng g(seed); Scene s; float junk;
  bool hand = buildScene(g, s, cfg, tex, texN, junk);

  // exposure: meter roughly like a phone would
  float lum = 0; { Rng q(seed ^ 77); int m = 200; for (int i = 0; i < m; i++) { float px = q.u() * s.W, py = q.u() * s.H; V3 d = norm(s.ex * ((px - s.cx) / s.fx) + s.ey * ((py - s.cy) / s.fx) + s.ez); Hit h; if (trace(s, s.cam, d, h)) { V3 c = shade(s, d, h, q); lum += std::min(2.f, (c.x + c.y + c.z) / 3); } } lum /= m; }
  s.exposure = 0.17f * std::pow(2.f, g.n(0, 0.55f)) / std::max(0.02f, lum);
  s.exposure = std::min(s.exposure, 12.f);
  V3 wb(1 + g.n(0, 0.06f), 1, 1 + g.n(0, 0.08f)); float con = g.u(0.9f, 1.3f);

  int spp = std::max(1, cfg->spp);
#pragma omp parallel for schedule(dynamic, 8)
  for (int y = 0; y < s.H; y++) {
    Rng q(seed * 7919 + y * 104729 + 1);
    for (int x = 0; x < s.W; x++) {
      V3 acc(0.f);
      for (int k = 0; k < spp; k++) {
        float jx = (k + q.u()) / spp, jy = std::fmod(k * 0.618034f + q.u() / spp, 1.f);
        V3 d = norm(s.ex * ((x + jx - s.cx) / s.fx) + s.ey * ((y + jy - s.cy) / s.fx) + s.ez);
        Hit h; V3 c = trace(s, s.cam, d, h) ? shade(s, d, h, q) : s.envSky * 0.4f;
        c = c * s.exposure; float m = std::max({c.x, c.y, c.z}); if (m > 4) c = c * (4 / m);
        acc = acc + c;
      }
      acc = acc * (1.f / spp) * wb;
      float v[3] = {acc.x, acc.y, acc.z}; uint8_t* o = rgb + 3 * (size_t(y) * s.W + x);
      for (int c = 0; c < 3; c++) {
        float a = v[c] * con; a = a < 0.7f ? a : 0.7f + 0.3f * (1 - std::exp(-(a - 0.7f) / 0.3f));  // soft highlight shoulder
        a = a <= 0.0031308f ? 12.92f * a : 1.055f * std::pow(a, 1 / 2.4f) - 0.055f;
        o[c] = uint8_t(clampf(a * 255 + 0.5f, 0, 255));
      }
    }
  }

  lab->w = s.W; lab->h = s.H; lab->n = int(s.darts.size()); lab->junk = junk; lab->hand = hand; lab->tilt = std::acos(clampf(s.cam.z / len(s.cam), -1, 1)) * 180 / PI;
  // homography of the plane z = 0
  V3 t = s.cam * -1.f; float R[3][3] = {{s.ex.x, s.ex.y, dot(t, s.ex)}, {s.ey.x, s.ey.y, dot(t, s.ey)}, {s.ez.x, s.ez.y, dot(t, s.ez)}};
  for (int j = 0; j < 3; j++) { lab->H[j] = s.fx * R[0][j] + s.cx * R[2][j]; lab->H[3 + j] = s.fx * R[1][j] + s.cy * R[2][j]; lab->H[6 + j] = R[2][j]; }
  for (int j = 0; j < 9; j++) lab->H[j] /= (j == 8 ? 1 : lab->H[8]); lab->H[8] = 1;
  for (int i = 0; i < lab->n; i++) {
    const Dart& D = s.darts[i]; lab->tips[4 * i] = D.tip.x; lab->tips[4 * i + 1] = D.tip.y; lab->tips[4 * i + 3] = 0;
    // how much of the dart can the camera see?
    int vis = 0, all = 0; const int tot = 24;
    float L1 = D.front.smax, L2 = D.back.nf ? D.back.smax : 0;
    for (int k = 0; k < 2 * tot; k++) {
      bool front = k < tot; float a = (k - tot + 0.5f) / tot * (L1 + L2);
      V3 p = front ? D.tip + D.front.a * (2.f + k * 2.2f) : a < L1 ? D.tip + D.front.a * a : D.back.o + D.back.a * (a - L1);
      V3 d = p - s.cam; float dist = len(d); d = d * (1 / dist);
      bool blocked = false;
      for (const Dart& E : s.darts) { Hit h; h.t = dist - 8; if (hitPart(E.front, E, s.cam, d, h, true) || hitPart(E.back, E, s.cam, d, h, true) || hitFins(E, s.cam, d, h, true)) { blocked = true; break; } }
      if (!blocked) for (const Capsule& c : s.caps) { Hit h; h.t = dist - 8; if (hitCapsule(c, s.cam, d, h, true)) { blocked = true; break; } }
      if (!blocked) (front ? vis : all)++;
    }
    lab->tips[4 * i + 3] = float(all) / tot;
    lab->tips[4 * i + 2] = float(vis) / tot;
  }
  return 0;
}
}
