// LLLite(구도 제어, 인페인트): 512² 통합 그래프와 1024² LLLite용 그래프(pl)의 L… 입력을 채운다. 파일은 uni/llship.py가 만들고, PC의 같은 계산은 uni/lllite.py
// x' = x·r + silu(silu(x·D·s + d)·W·g + t)·G·U + c. g·t는 조건 그림에서만 나와 그림마다 한 번 계산한다. 세기와 범위를 맞추는 값(1/ki)은 r·G·c에 들어간다
#pragma once
#include <map>
constexpr float NOCOND = 1e30f;    // 조건 벡터의 첫 값이 이러면 그 토큰에는 넣지 않는다(g = t = 0이라 silu가 0)
struct Lite {
  std::map<S, std::vector<char>> in; bool ready = false;
  void* find(const S& n) { auto i = in.find(n); return i == in.end() ? nullptr : i->second.data(); }
  void clear() { in.clear(); ready = false; }
  // N = 그래프의 토큰 자리 수(1024 | 4096), cond = 그래프의 자리 순서로 놓은 조건 벡터 [N][C], k = 세기
  void build(const S& file, int b0, int b1, int N, const float* cond, float k) {
    clear(); size_t z; const char* f = mapf(file, &z); int hd[4]; memcpy(hd, f, 16); const int C = hd[1], n = hd[3], M = 64; const size_t nf = 3 * M + M * M + D + C + 128 * C + 128 + M * C + M, one = 16 + nf * 4 + 2 * (size_t)M * D; if (memcmp(f, "LLL1", 4) || z != 16 + n * one) die("size " + file);
    auto at = [&](const S& key, size_t bytes) { auto& v = in[key]; if (v.empty()) v.assign(bytes, 0); return v.data(); };
    for (int u = 0; u < n; u++) { const char* p = f + 16 + u * one; int id[2]; float kf[2]; memcpy(id, p, 8); memcpy(kf, p + 8, 8); const int b = id[0], a = id[1]; if (b < b0 || b >= b1) continue;
      const float *s = (const float*)(p + 16), *d = s + M, *w = d + M, *G = w + M * M, *c = G + M, *e = c + D, *F = e + C, *q = F + 128 * C, *wc = q + 128, *wb = wc + M * C; const int8_t *A = (const int8_t*)(wb + M), *B = A + (size_t)D * M;
      const int J = a == 3 ? 1 : 3, o = a == 3 ? 0 : a * M, R = J * M; const S g = std::to_string(b) + (a == 3 ? "_m" : "_q"), m = std::to_string(b) + "_" + "qkvm"[a]; const float r = 1 / std::max(1.f, std::fabs(1 - k) + k * kf[0]);
      int8_t* ld = (int8_t*)at("LD" + g, (size_t)D * R); for (int i = 0; i < D; i++) memcpy(ld + (size_t)i * R + o, A + (size_t)i * M, M);
      H *ls = (H*)at("Ls" + g, R * 2), *lb = (H*)at("Ld" + g, R * 2), *lg = (H*)at("LG" + g, R * 2), *lw = (H*)at("LW" + g, (size_t)R * R * 2), *gg = (H*)at("Lg" + g, (size_t)N * R * 2), *tt = (H*)at("Lt" + g, (size_t)N * R * 2);
      for (int i = 0; i < M; i++) { ls[o + i] = (H)s[i]; lb[o + i] = (H)d[i]; lg[o + i] = (H)(G[i] * k * r); for (int j = 0; j < M; j++) lw[(size_t)(o + i) * R + o + j] = (H)w[i * M + j]; }
      memcpy(at("LU" + m, (size_t)M * D), B, (size_t)M * D); uint16_t* lc = (uint16_t*)at("Lc" + m, D * 2); for (int i = 0; i < D; i++) lc[i] = (uint16_t)std::clamp(std::nearbyint(c[i] * k * r / kf[1] * 32767) + 32768, 0.f, 65535.f); *(uint16_t*)at("Lr" + m, 2) = (uint16_t)std::nearbyint(r * 65535);
      par(N, [&](int t) { if (cond[(size_t)t * C] == NOCOND) { memset(gg + (size_t)t * R + o, 0, M * 2); memset(tt + (size_t)t * R + o, 0, M * 2); return; } float v[512], y[128]; for (int i = 0; i < C; i++) v[i] = cond[(size_t)t * C + i] + e[i]; for (int i = 0; i < 128; i++) { float x = q[i]; for (int j = 0; j < C; j++) x += F[i * C + j] * v[j]; y[i] = x; }
        for (int i = 0; i < M; i++) { float x = wb[i]; for (int j = 0; j < C; j++) x += wc[i * C + j] * v[j]; const float h = 1 + y[i]; gg[(size_t)t * R + o + i] = (H)h; tt[(size_t)t * R + o + i] = (H)(x * h + y[M + i]); } }); }
    munmap((void*)f, z); ready = true; } };
