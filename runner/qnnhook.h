// ORT QNN EP가 넘겨주지 않는 컨텍스트 설정을 끼워 넣는다: 컨텍스트 파일에 든 그래프 가운데 쓸 것만 올리기(QNN_CONTEXT_CONFIG_ENABLE_GRAPHS).
// ORT는 dlsym("QnnInterface_getProviders")로 얻은 함수표를 복사해 쓴다. 그 자리에 13번(contextCreateFromBinary)·20번(graphRetrieve)만 바꾼 표를 돌려준다.
// 구조체 배치 출처: Qualcomm 문서 80-63442-10의 QnnInterface.h·QnnContext.h (함수표는 40바이트 뒤부터, 설정은 {int 종류, 8바이트 값})
#pragma once
#include <dlfcn.h>
#include <set>
#include "ctxmap.h"
#ifdef QTIME
#include <chrono>
#endif
namespace qnnhook {
#ifdef QTIME // ORT 몫을 재는 빌드(runner/engqt.cpp)에서만: 21번(graphExecute)과 13번에 걸린 시간
inline double tExec = 0, tCreate = 0; inline int nExec = 0; inline double nowms() { return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now().time_since_epoch()).count(); }
using Exec = uint64_t (*)(void*, const void*, uint32_t, void*, uint32_t, void*, void*); inline Exec realExec = nullptr;
inline uint64_t exec(void* g, const void* i, uint32_t ni, void* o, uint32_t no, void* p, void* s) { double t = nowms(); uint64_t r = realExec(g, i, ni, o, no, p, s); tExec += nowms() - t; nExec++; return r; }
// 나머지 함수: 인자를 그대로 넘기고 5ms 넘게 걸린 것만 적는다 (arm64는 정수·포인터 인자 8개까지 레지스터로 간다)
inline void* real[77]; inline double tOpen = 0; using U = uint64_t; using Any = U (*)(U, U, U, U, U, U, U, U);
template <int I> U tramp(U a, U b, U c, U d, U e, U f, U g, U h) { double t = nowms(); U r = ((Any)real[I])(a, b, c, d, e, f, g, h); double x = nowms(); if (x - t > 5) printf("[qt]   f%d at %.0f took %.0f\n", I, t - tOpen, x - t); return r; }
template <int... I> void wrapAll(void** f, std::integer_sequence<int, I...>) { ((real[I] = f[I], (f[I] && I != 13 && I != 20 && I != 21 ? (void)(f[I] = (void*)tramp<I>) : (void)0)), ...); }
#endif
struct Cfg { int option; int pad = 0; union { const char* const* names; uint64_t n; }; };
inline std::vector<std::pair<std::string, std::string>> want; // {그래프 이름, 컨텍스트 파일}: 이 세션의 onnx에 적힌 것
inline std::set<std::string> off; inline int calls = 0, fails = 0; inline uint64_t limit = 0; inline bool persist = false, only = true;
using Get = uint64_t (*)(void*** list, uint32_t* n); inline Get realGet = nullptr;
using Create = uint64_t (*)(void*, void*, const Cfg**, const void*, uint64_t, void**, void*); inline Create realCreate = nullptr;
using Retr = uint64_t (*)(void*, const char*, void**); inline Retr realRetr = nullptr;
inline uint64_t create(void* be, void* dev, const Cfg** c, const void* b, uint64_t z, void** x, void* prof) {
  if (!ctxmap::ready(b)) return 1;
  std::vector<const Cfg*> v; for (; c && *c; c++) v.push_back(*c); std::string f = ctxmap::path.substr(ctxmap::path.rfind('/') + 1);
  std::vector<const char*> nm; for (auto& w : want) if (w.second == f) nm.push_back(w.first.c_str()); nm.push_back(nullptr);
  Cfg g{5}, l{6}, p{7}; g.names = nm.data(); l.n = limit; p.n = 1; if (only && nm.size() > 1) v.push_back(&g); if (limit) v.push_back(&l); if (persist) v.push_back(&p); v.push_back(nullptr);
#ifdef QTIME
  const double t0 = nowms();
#endif
  uint64_t r = realCreate(be, dev, v.data(), b, z, x, prof); calls++;
#ifdef QTIME
  tCreate += nowms() - t0; printf("[qt]   create at %.0f took %.0f\n", t0 - tOpen, nowms() - t0);
#endif
  if (r) fails++, printf("[qnnhook] create %s -> %llu\n", f.c_str(), (unsigned long long)r); return r; }
inline uint64_t retr(void* c, const char* n, void** g) { uint64_t r = realRetr(c, n, g); if (!r || !only) return r; for (auto& w : want) if (w.first == n) return r; *g = (void*)0x1; return 0; } // 끈 그래프: ORT는 파일에 든 그래프를 모두 찾아본다. 이 세션이 쓰지 않으니 빈 손잡이로 넘어간다
inline uint64_t get(void*** list, uint32_t* n) { static char tab[8][4096]; static void* ptr[8]; void** l = nullptr; uint64_t r = realGet(&l, n); if (r) return r;
  for (uint32_t i = 0; i < *n && i < 8; i++) { memcpy(tab[i], l[i], 40 + 77 * 8); void** f = (void**)(tab[i] + 40); realCreate = (Create)f[13]; realRetr = (Retr)f[20]; f[13] = (void*)create; f[20] = (void*)retr;
#ifdef QTIME
    realExec = (Exec)f[21]; f[21] = (void*)exec; wrapAll(f, std::make_integer_sequence<int, 77>{}); printf("[qt]   providers at %.0f\n", nowms() - tOpen);
#endif
    ptr[i] = tab[i]; } *list = ptr; return 0; }
// 컨텍스트 파일을 처음 보는 자리: 진짜 파일로 바꿔 붙인 뒤 넘긴다. QnnSystemInterface_t는 32바이트 뒤부터 함수표이고 1번이 getBinaryInfo
inline Get realSys = nullptr; using Info = uint64_t (*)(void*, void*, uint64_t, void*, void*); inline Info realInfo = nullptr;
inline uint64_t info(void* c, void* b, uint64_t n, void* i, void* z) { return ctxmap::ready(b) ? realInfo(c, b, n, i, z) : 1; }
inline uint64_t getSys(void*** list, uint32_t* n) { static char tab[8][256]; static void* ptr[8]; void** l = nullptr; uint64_t r = realSys(&l, n); if (r) return r; for (uint32_t i = 0; i < *n && i < 8; i++) { memcpy(tab[i], l[i], 32 + 16 * 8); void** f = (void**)(tab[i] + 32); realInfo = (Info)f[1]; f[1] = (void*)info; ptr[i] = tab[i]; } ctxmap::hooked = true; *list = ptr; return 0; }
inline void* h_dlsym(void* h, const char* n) { void* p = dlsym(h, n);
  if (p && !strcmp(n, "QnnSystemInterface_getProviders")) { realSys = (Get)p; return (void*)getSys; }
  if (p && !strcmp(n, "QnnInterface_getProviders")) { realGet = (Get)p; return (void*)get; } return p; }
inline const bool set = (ctxmap::extra = (void*)h_dlsym, true);
// onnx 안에서는 노드 이름이 먼저, 그 노드의 컨텍스트 파일 이름이 뒤에 온다
inline void use(const std::string& onnx) { want.clear(); FILE* f = fopen(onnx.c_str(), "rb"); if (!f) return; std::string s; char b[4096]; for (size_t n; (n = fread(b, 1, sizeof b, f)) > 0;) s.append(b, n); fclose(f);
  const std::string k = "QNNExecutionProvider_QNNExecutionProvider_"; std::string last; for (size_t i = 0; i < s.size(); i++) { if (!s.compare(i, k.size(), k)) { size_t e = i + k.size(); while (e < s.size() && (isdigit(s[e]) || s[e] == '_')) e++; std::string t = s.substr(i, e - i); if (t.size() > 4 && !t.compare(t.size() - 4, 4, "_1_0")) last = t; i = e - 1; } else if (!s.compare(i, 8, "_qnn.bin")) { size_t e = i; while (e && (isalnum(s[e - 1]) || s[e - 1] == '_')) e--; want.push_back({last, s.substr(e, i + 8 - e)}); } } }
}
