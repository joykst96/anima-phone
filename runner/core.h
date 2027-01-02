// gen6(시험용)과 engine(앱용)이 함께 쓰는 부분: 공유 메모리, NPU 프로세스(worker), 변환 계산
#pragma once
#include "onnxruntime_cxx_api.h"
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <fstream>
#include <memory>
#include <mutex>
#include <semaphore.h>
#include <signal.h>
#include <sstream>
#include <string>
#include <sys/mman.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <thread>
#include <unistd.h>
#include <unordered_map>
#include <vector>
using clk = std::chrono::steady_clock; using V = std::vector<float>; using H = __fp16; using S = std::string;
static double ms(clk::time_point a) { return std::chrono::duration<double, std::milli>(clk::now() - a).count(); }
static long avail() { FILE* f = fopen("/proc/meminfo", "r"); char l[256]; long v = 0; while (fgets(l, 256, f)) if (sscanf(l, "MemAvailable: %ld", &v) == 1) break; fclose(f); return v / 1024; }
[[noreturn]] static void die(S m) { printf("[error] %s\n", m.c_str()); fflush(stdout); _exit(3); }
static void rdto(S p, void* d, size_t n) { FILE* f = fopen(p.c_str(), "rb"); if (!f || fread(d, 1, n, f) != n) die("read " + p); fclose(f); }
static V rd(S p, size_t n) { V v(n); rdto(p, v.data(), n * 4); return v; }
static void wr(S p, const void* d, size_t n) { FILE* f = fopen(p.c_str(), "wb"); fwrite(d, 1, n, f); fclose(f); }
static const char* mapf(S p, size_t* n = nullptr) { int fd = open(p.c_str(), O_RDONLY); struct stat s; if (fd < 0 || fstat(fd, &s)) die("open " + p); void* m = mmap(nullptr, s.st_size, PROT_READ, MAP_SHARED, fd, 0); close(fd); if (m == MAP_FAILED) die("map " + p); if (n) *n = s.st_size; return (const char*)m; }
#include "qnnhook.h"
#include "text.h"
#include <malloc.h>
static long statusKB(pid_t p, const char* k) { char b[64], l[256]; snprintf(b, 64, "/proc/%d/status", p); FILE* f = fopen(b, "r"); long v = 0; if (!f) return 0; size_t n = strlen(k); while (fgets(l, 256, f)) if (!strncmp(l, k, n)) { v = atol(l + n + 1); break; } fclose(f); return v / 1024; }
template <class Fn> static void par(int n, Fn fn) { std::vector<std::thread> t; for (int k = 0; k < 4; k++) t.emplace_back([=] { for (int i = n * k / 4; i < n * (k + 1) / 4; i++) fn(i); }); for (auto& x : t) x.join(); }
static V dmat(int n) { V m(n * n); for (int k = 0; k < n; k++) for (int j = 0; j < n; j++) m[k * n + j] = std::cos(M_PI * k * (2 * j + 1) / (2.0 * n)) * std::sqrt((k ? 2.0 : 1.0) / n); return m; }
static V dct(const V& x, int h, int n, bool inv) { V a = dmat(h), m = dmat(n), o(x.size()); par(16, [&](int c) { V t(h * n, 0.f); const float* p = &x[c * h * n]; float* q = &o[c * h * n]; std::fill(q, q + h * n, 0.f);
  for (int i = 0; i < h; i++) for (int k = 0; k < h; k++) { float w = inv ? a[k * h + i] : a[i * h + k]; for (int j = 0; j < n; j++) t[i * n + j] += w * p[k * n + j]; }
  for (int i = 0; i < h; i++) for (int k = 0; k < n; k++) { float w = t[i * n + k]; for (int j = 0; j < n; j++) q[i * n + j] += w * (inv ? m[k * n + j] : m[j * n + k]); } }); return o; }
static V dct(const V& x, int n, bool inv) { return dct(x, n, n, inv); }
const int D = 2048, NR = 1024, NB = 21, HB = 14; // 512²는 블록 0~20, 1024²는 14~20에서 참조를 읽는다
static const int RKS[10] = {128, 128, 128, 128, 128, 64, 64, 128, 128, 128}, IN[16] = {2048, 2048, 2048, 2048, 2048, 1024, 1024, 2048, 2048, 8192, 2048, 256, 2048, 256, 2048, 256}, OU[16] = {2048, 2048, 2048, 2048, 2048, 2048, 2048, 2048, 8192, 2048, 256, 6144, 256, 6144, 256, 6144}; // 10부터는 adaLN(자기어텐션 1·2층, 교차어텐션 1·2층, MLP 1·2층): 그래프에 없고 변조표에 더한다(prep.h의 addMods)
const int MAXREF = 3; // 참조 그림 수. 토큰은 합쳐서 NR까지
struct Slot { int n, gw, gh, at; bool all; char set[256]; }; // all = 블록 0~20에서 읽는다(그림체). 거짓이면 14~20(캐릭터)
// sub = 판 폴더(모델 폴더 아래, 끝에 /. 비었으면 모델 폴더 그대로). gh·gw = 그래프(0 = 512², 1 = 1024²)마다 그리는 그림의 토큰 격자. 둘 다 0이면 정사각 32·64, 1만 0이면 1024² 그래프를 쓰지 않는다
// one = 해상도 그래프를 하나만 올려 두고 바꿔 쓴다(NPU 메모리 3.6GB → 2.7~3.0GB). 거짓이면 둘 다 올린다(전 방식). hold = 다음에 쓸 해상도(0 = 512², 1 = 1024²)
// pre = 올릴 그래프: 'p'는 LoRA·참조를 받는 것, 'n'은 그 자리가 없고 글이 LITE-1토큰까지인 경량 그래프. cb = 'n'의 글 마스크. sp = 1024²는 희소 어텐션 그래프(ps·ns)로 한다. lz = 1이면 1024²는 LLLite 자리가 있는 그래프(pl)로 한다
const int LITE = 256;
struct Shm { char pre; bool sp, guide; /* 이 스텝에 LLLite를 쓰는가 */ int lz; /* LLLite를 넣는 그래프(0 = 512², 1 = 1024² LLLite용 pl) */ char ll[256]; float lls, cond[4096 * 64]; /* LLLite 파일(없으면 빈 글), 세기, 그 그래프의 자리 순서로 놓은 조건 벡터 */ float cb[LITE]; sem_t go[2], done; int op, res, slot, fail; bool one; int hold; volatile int busy[2]; double t[2]; Slot sl[MAXREF]; int nsl; bool all; char gen[256], sub[112]; int gh[2], gw[2]; bool use[2]; /* 이 계획이 그릴 때 쓰는 그래프(0 = 512², 1 = 1024²) */ float freq[67], rb[4][NR], ctx[512 * 1024], ctxv[512 * 1024], rc[4096 * 64], rs[4096 * 64], M[28 * 9 * D]; H h[3][4096 * D]; };
enum { LOAD, REF, KV, GEN, QUIT, SET };
struct Lset { const char *ab, *g; size_t sab, sg, oa[28][10], ob[28][10], og[2][28][10]; };
static Lset lset(S d, S n) { Lset l; size_t sa, sg; if (n[0] == '/') d = ""; l.ab = mapf(d + n + ".ab", &sa); l.g = mapf(d + n + ".g", &sg); l.sab = sa; l.sg = sg; size_t o = 0; for (int b = 0; b < 28; b++) for (int i = 0; i < 10; i++) { l.oa[b][i] = o; o += (size_t)IN[i] * RKS[i]; l.ob[b][i] = o; o += (size_t)OU[i] * RKS[i]; } if (o != sa) die("size " + n); o = 0; for (int z = 0; z < 2; z++) for (int b = 0; b < 28; b++) for (int i = 0; i < 10; i++) { l.og[z][b][i] = o; o += RKS[i] * 2; } if (o != sg) die("size g " + n); return l; }
// 안 쓰는 입력 자리: 읽기만 하면 램을 쓰지 않는 0 (스텝마다 스왑에서 다시 불러오느라 다른 앱이 종료되던 것을 줄인다)
static char* zmap(size_t n) { void* p = mmap(nullptr, n, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0); if (p == MAP_FAILED) die("zmap"); if (getenv("NOZMAP")) memset(p, 0, n); return (char*)p; }
static void unset(Lset& l) { if (l.ab) munmap((void*)l.ab, l.sab), munmap((void*)l.g, l.sg); l.ab = nullptr; }
static void rope(const Shm& s, float* rc, float* rs, int N, int gw, float t0, float h0, float w0, const std::vector<int>* src = nullptr) { const int nt = (int)s.freq[0], nh = (int)s.freq[1]; const float* fq = s.freq + 3; par(N, [=](int k) { int q = src ? (*src)[k] : k; float i = q / gw + h0, j = q % gw + w0; for (int z = 0; z < 64; z++) { float w = fq[z] * (z < nt ? t0 : z < nt + nh ? i : j); rc[k * 64 + z] = std::cos(w); rs[k * 64 + z] = std::sin(w); } }); }
#include "lllite.h"
static void worker(int id, Shm* s, S d) { Lite lite; bool swap = false; try {
  Ort::Env env(ORT_LOGGING_LEVEL_ERROR, "w"); std::unique_ptr<Ort::Session> ss[2]; auto mi = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault); const int b0 = id ? 14 : 0, b1 = id ? 21 : 14, n = b1 - b0; Lset gen{}, ref{}; std::vector<std::vector<H>> K(MAXREF * n), W(MAXREF * n);
  int8_t *rk[2], *rv = (int8_t*)zmap((size_t)n * D * NR); const char* zero = zmap((size_t)4096 * 192 * 2); V rks[2], rvs(n * D, 0.f); H* dump = (H*)zmap((size_t)NR * D * 4); for (int z = 0; z < 2; z++) if (z == 0 || id) { rk[z] = (int8_t*)zmap((size_t)n * D * NR); rks[z].assign(n * D, 0.f); }
  // 그래프마다 그 그래프만 읽고 쓰는 메모리. 그래프를 내릴 때 함께 돌려준다(옛 동작은 KEEP=1). 블록 0~13의 참조는 512²만 읽으므로 rv도 그쪽 것이고, 14~20의 rv는 둘이 같이 쓴다
  std::vector<std::pair<void*, size_t>> own[2]; own[0] = {{rk[0], (size_t)n * D * NR}, {dump, (size_t)NR * D * 4}}; if (id) own[1] = {{rk[1], (size_t)n * D * NR}}; else own[0].push_back({rv, (size_t)n * D * NR}); bool kv = false, gone[2] = {};
  auto drop = [&](int z) { if (!ss[z]) return; ss[z].reset(); if (z == s->lz) lite.clear(); if (getenv("KEEP")) return; for (auto& o : own[z]) madvise(o.first, o.second, MADV_DONTNEED); gone[z] = kv; };
  auto load = [&](int z) { const bool cm = !getenv("NOMAP"); if (s->one) drop(1 - z); const S f = d + s->sub + (s->pre ? s->pre : 'p') + (z && s->lz ? "l" : z && s->sp ? "s" : "") + std::to_string(id) + (z ? "_1024.onnx" : "_512.onnx"); size_t hk = cm ? ctxmap::on() : 0; qnnhook::only = s->one; qnnhook::use(f); auto t = clk::now();
#ifdef QTIME
    qnnhook::tOpen = qnnhook::nowms();
#endif
    Ort::SessionOptions so; so.AddConfigEntry("session.disable_cpu_ep_fallback", "1"); if (!s->one) so.AddConfigEntry("ep.share_ep_contexts", "1"); so.AppendExecutionProvider("QNN", {{"backend_path", "libQnnHtp.so"}, {"htp_performance_mode", "burst"}, {"enable_htp_fp16_precision", "1"}}); ss[z] = std::make_unique<Ort::Session>(env, f.c_str(), so);
#ifdef QTIME
    printf("[qt] load p%d %s session %.0f create %.0f\n", id, z ? "1024" : "512", ms(t), qnnhook::tCreate); qnnhook::tCreate = 0;
#endif
    if (cm) { printf("[ctxmap %d] %s hooks %zu, mapped %zu (fast %d), creates %d, %.0f ms%s\n", id, z ? "1024" : "512", hk, ctxmap::used, ctxmap::fast, qnnhook::calls, ms(t), hk < 9 || (s->one && !ctxmap::used) ? ": not used" : ""); ctxmap::off(); } fflush(stdout); };
  auto run = [&](int z, const Lset& L, H* in, H* out, int slot) { std::vector<S> ni, no; std::vector<Ort::Value> iv, ov; Ort::AllocatorWithDefaultOptions al; if (!ss[z]) load(z); if (gone[z] && s->nsl) die("refs released"); auto& se = *ss[z]; const int64_t N = z ? 4096 : 1024;
    auto mk = [&](void* p, std::vector<int64_t> sh, ONNXTensorElementDataType ty, int sz) { size_t c = 1; for (auto v : sh) c *= v; return Ort::Value::CreateTensor(mi, p, c * sz, sh.data(), sh.size(), ty); }; const auto F = ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, F16 = ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT16, I8 = ONNX_TENSOR_ELEMENT_DATA_TYPE_INT8, U16 = ONNX_TENSOR_ELEMENT_DATA_TYPE_UINT16;
    for (size_t q = 0; q < se.GetInputCount(); q++) { S t = se.GetInputNameAllocated(q, al).get(); ni.push_back(t); int b = -1, i = -1; char c = t[0];
      if (void* v = c == 'L' && slot < 0 && lite.ready && s->guide ? lite.find(t) : nullptr) { auto ti = se.GetInputTypeInfo(q); auto sh = ti.GetTensorTypeAndShapeInfo(); const auto ty = sh.GetElementType(); iv.push_back(mk(v, sh.GetShape(), ty, ty == I8 ? 1 : 2)); }
      else if (c == 'L') { // LLLite 자리를 끄는 값: 크기(LG)와 나머지는 0, 더하는 상수(Lc)는 가운데값, 원래 값의 배율(Lr)은 1
        auto ti = se.GetInputTypeInfo(q); auto sh = ti.GetTensorTypeAndShapeInfo(); static std::vector<uint16_t> mid(D, 32768), one(1, 65535); const auto ty = sh.GetElementType(); iv.push_back(mk(t[1] == 'c' ? (void*)mid.data() : t[1] == 'r' ? (void*)one.data() : (void*)zero, sh.GetShape(), ty, ty == I8 ? 1 : 2)); }
      else if (c == 'h') iv.push_back(mk(in, {1, N, D}, F16, 2)); else if (t == "ctx" || t == "ctx_v") iv.push_back(mk(t == "ctx" ? s->ctx : s->ctxv, {1, s->pre == 'n' ? LITE : 512, 1024}, F, 4)); else if (t == "cb") iv.push_back(mk(s->cb, {1, 1, LITE}, F, 4)); else if (t == "rc" || t == "rs") iv.push_back(mk(t == "rc" ? s->rc : s->rs, {1, N, 64}, F, 4)); else if (c == 'M') { b = atoi(&t[1]); iv.push_back(mk(s->M + (size_t)b * 9 * D, {1, 9, D}, F, 4)); }
      else if (c == 'r' && t[1] == 'b') iv.push_back(mk(s->rb[atoi(&t[2])], {1, 1, NR}, F, 4));
      else if (t.compare(0, 3, "rks") == 0) iv.push_back(mk(&rks[z][(size_t)(atoi(&t[3]) - b0) * D], {1, D, 1}, F, 4)); else if (t.compare(0, 3, "rvs") == 0) iv.push_back(mk(&rvs[(size_t)(atoi(&t[3]) - b0) * D], {1, 1, D}, F, 4)); else if (c == 'r' && t[1] == 'k') iv.push_back(mk(&rk[z][(size_t)(atoi(&t[2]) - b0) * D * NR], {1, D, NR}, I8, 1)); else if (c == 'r') iv.push_back(mk(&rv[(size_t)(atoi(&t[2]) - b0) * D * NR], {1, NR, D}, I8, 1));
      else if (sscanf(&t[1], "%d_%d", &b, &i) == 2) { const uint16_t* g = (const uint16_t*)(L.g + L.og[z][b][i]); const bool off = !getenv("NOZMAP") && std::all_of(g, g + RKS[i], [](uint16_t v) { return !v; }); // 크기 g가 0이면 A·B는 결과에 영향이 없다
        if (c == 'A') iv.push_back(mk((void*)(off ? zero : L.ab + L.oa[b][i]), {IN[i], RKS[i]}, I8, 1)); else if (c == 'B') iv.push_back(mk((void*)(off ? zero : L.ab + L.ob[b][i]), {RKS[i], OU[i]}, I8, 1)); else iv.push_back(mk((void*)(L.g + L.og[z][b][i]), {1, 1, RKS[i]}, U16, 2)); } else die("unknown input " + t); }
    if (s->guide && slot < 0 && z == s->lz && std::none_of(ni.begin(), ni.end(), [](const S& t) { return t[0] == 'L'; })) die("graph has no guide inputs");
    for (size_t q = 0; q < se.GetOutputCount(); q++) { S t = se.GetOutputNameAllocated(q, al).get(); no.push_back(t); if (t[0] == 'h') ov.push_back(mk(out, {1, N, D}, F16, 2)); else { int b = atoi(&t[1]) - b0; ov.push_back(mk(slot < 0 ? dump + (t[0] == 'v') * NR * D : (t[0] == 'k' ? K : W)[slot * n + b].data(), {1, NR, D}, F16, 2)); } }
    std::vector<const char*> a, o; for (auto& t : ni) a.push_back(t.c_str()); for (auto& t : no) o.push_back(t.c_str()); auto t = clk::now(); se.Run(Ort::RunOptions{nullptr}, a.data(), iv.data(), iv.size(), o.data(), ov.data(), ov.size()); s->t[id] = ms(t);
#ifdef QTIME
    printf("[qt] run p%d %s run %.1f exec %.1f (%d)\n", id, z ? "1024" : "512", s->t[id], qnnhook::tExec, qnnhook::nExec); fflush(stdout); qnnhook::tExec = 0; qnnhook::nExec = 0;
#endif
  };
  for (;;) { while (sem_wait(&s->go[id])) {}
    int hold = s->one && (s->op == GEN || s->op == REF || s->op == KV) ? s->hold : -1; // 이 계산 다음에 쓸 해상도. 끝났다고 알리기 전에 읽어 둔다
    if (s->op == LOAD) { auto t = clk::now(); if (s->one) load(s->hold); else for (int z : {1, 0}) load(z); mallopt(M_PURGE, 0); gen = lset(d, s->gen); s->t[id] = ms(t); }
    else if (s->op == REF) { for (int b = 0; b < n; b++) K[s->slot * n + b].resize(NR * D), W[s->slot * n + b].resize(NR * D); Lset L = lset(d, s->sl[s->slot].set); run(0, L, s->h[id], s->h[id + 1], s->slot); unset(L); }
    else if (s->op == SET) { unset(gen); gen = lset(d, s->gen); }
    else if (s->op == KV) { auto t0 = clk::now();      // 참조 K를 제자리로 돌리고(해상도마다) 채널별 int8로 바꾼다
      for (int z = 0; z < 2; z++) { if (z && !id) continue; const bool sq = !s->gh[0]; if (!sq && (!s->gh[z] || !s->use[z] && !getenv("KEEP"))) continue; const int GH = sq ? z ? 64 : 32 : s->gh[z], GW = sq ? GH : s->gw[z]; std::vector<V> rc(MAXREF, V(NR * 64)), rs = rc; for (int q = 0; q < s->nsl; q++) rope(*s, rc[q].data(), rs[q].data(), s->sl[q].n, s->sl[q].gw, 10, std::nearbyint(GH / 2. - s->sl[q].gh / 2.), std::nearbyint(GW / 2. - s->sl[q].gw / 2.));
        par(n * 16, [&](int u) { int b = u / 16, h = u % 16; std::vector<float> o(128 * NR, 0.f); for (int q = 0; q < s->nsl; q++) { const Slot& l = s->sl[q]; for (int k = 0; k < l.n; k++) { const H* p = &K[q * n + b][(size_t)k * D + h * 128]; for (int e = 0; e < 64; e++) { float x = p[e], y = p[e + 64], c = rc[q][k * 64 + e], w = rs[q][k * 64 + e]; o[e * NR + l.at + k] = x * c - y * w; o[(e + 64) * NR + l.at + k] = x * w + y * c; } } }
          for (int e = 0; e < 128; e++) { float m = 1e-6f; for (int k = 0; k < NR; k++) m = std::max(m, std::fabs(o[e * NR + k])); rks[z][(size_t)b * D + h * 128 + e] = m; int8_t* r = &rk[z][((size_t)b * D + h * 128 + e) * NR]; for (int k = 0; k < NR; k++) r[k] = (int8_t)std::lrintf(o[e * NR + k] / m * 127); } }); }
      if (id || s->use[0] || getenv("KEEP")) par(n, [&](int b) { float* m = &rvs[(size_t)b * D]; std::fill(m, m + D, 1e-6f); for (int q = 0; q < s->nsl; q++) for (int k = 0; k < s->sl[q].n; k++) { const H* p = &W[q * n + b][(size_t)k * D]; for (int e = 0; e < D; e++) m[e] = std::max(m[e], std::fabs((float)p[e])); } for (int q = 0; q < s->nsl; q++) for (int k = 0; k < s->sl[q].n; k++) { const H* p = &W[q * n + b][(size_t)k * D]; int8_t* r = &rv[((size_t)b * NR + s->sl[q].at + k) * D]; for (int e = 0; e < D; e++) r[e] = (int8_t)std::lrintf(p[e] / m[e] * 127); } });
      for (auto& v : K) std::vector<H>().swap(v); for (auto& v : W) std::vector<H>().swap(v); kv = true; gone[0] = gone[1] = false; s->t[id] = ms(t0); }
    else if (s->op == GEN) { if (s->res == s->lz && s->guide && !lite.ready) { auto t = clk::now(); lite.build(s->ll, b0, id ? 28 : 14, s->lz ? 4096 : 1024, s->cond, s->lls); printf("lllite %d %zu inputs %.0f ms\n", id, lite.in.size(), ms(t)); fflush(stdout); } run(s->res, gen, s->h[id], s->h[id + 1], -1); } else { fflush(stdout); _exit(0); }
    s->busy[id] = hold >= 0 && !ss[hold]; sem_post(&s->done); if (s->busy[id]) { swap = true; load(hold); swap = false; s->busy[id] = 0; } } } catch (const std::exception& e) { printf("[worker %d] %.300s\n", id, e.what()); s->fail = swap ? 2 : 1; sem_post(&s->done); fflush(stdout); _exit(4); } }
struct St { int g; float s, sn, e; };
