// 그림에서 누른 자리의 물건 찾기(SAM 2.1 base+, CPU). 할 일 하나를 하고 끝나므로 쓰던 메모리(읽을 때 최대 약 1.2GB)가 남지 않는다.
//   finder read <인코더> <그림> <읽은 결과>             그림 = 1024×1024 RGB 바이트. 그림마다 한 번, 5~7초
//   finder find <디코더> <읽은 결과> <x> <y> <마스크>   x·y = 1024 기준. 누를 때마다, 약 0.2초. 마스크 = f32 [3, 256, 256](0보다 크면 안쪽) + 점수 f32 [3]
//   finder depth <모델> <그림> <깊이>                  구도 제어의 깊이(Depth Anything V2 Small). 그림 = 518×518 RGB 바이트. 깊이 = f32 [518, 518], 클수록 가깝다(범위는 그림마다 다르다)
// 물건 찾기 모델은 웹 아니마의 export/sam/export_sam2.py로, 깊이 모델은 export/lllite/export_depth.py로 만든 것에 위치 값(pos)을 넣은 것이다(uni/llship.py). 0이 아닌 값으로 끝나면 실패이고 까닭은 표준 출력에 영어로 적는다
#include <onnxruntime_cxx_api.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <stdexcept>
#include <string>
#include <vector>
using V = std::vector<float>; using S = std::string;
static const int64_t SH[3][4] = {{1, 256, 64, 64}, {1, 64, 128, 128}, {1, 32, 256, 256}}; static const char* FT[3] = {"embed", "high1", "high0"};
static size_t cnt(const int64_t* s) { return s[0] * s[1] * s[2] * s[3]; }
template <class T> static void rd(const char* p, std::vector<T>& v) { FILE* f = fopen(p, "rb"); if (!f) throw std::runtime_error(S("cannot open ") + p); size_t n = fread(v.data(), sizeof(T), v.size(), f); bool more = fgetc(f) != EOF; fclose(f); if (n != v.size() || more) throw std::runtime_error(S("wrong size ") + p); }
// 다 쓴 뒤에 이름을 바꿔, 도중에 멈춰도 덜 쓴 파일을 읽지 않게 한다
static void wr(const S& p, std::vector<std::pair<const float*, size_t>> a) { S t = p + ".part"; FILE* f = fopen(t.c_str(), "wb"); if (!f) throw std::runtime_error("cannot write " + p); bool ok = true; for (auto& x : a) ok &= fwrite(x.first, 4, x.second, f) == x.second; ok &= !fclose(f); if (!ok || rename(t.c_str(), p.c_str())) throw std::runtime_error("cannot write " + p); }
int main(int c, char** a) try {
  const S op = c > 1 ? a[1] : ""; if (!(op == "read" && c == 5) && !(op == "find" && c == 7) && !(op == "depth" && c == 5)) throw std::runtime_error("bad arguments");
  // 계산용 메모리를 모아 두지 않는다: 시간은 비슷하고 최대가 2.3GB에서 1.2GB로 준다(실측)
  Ort::Env env(ORT_LOGGING_LEVEL_ERROR, "finder"); Ort::SessionOptions so; so.SetIntraOpNumThreads(op == "find" ? 4 : 5); so.SetGraphOptimizationLevel(ORT_ENABLE_ALL); so.DisableCpuMemArena(); so.DisableMemPattern();
  auto mi = Ort::MemoryInfo::CreateCpu(OrtDeviceAllocator, OrtMemTypeDefault);
  if (op != "find") {
    const int64_t side = op == "read" ? 1024 : 518; const size_t n = side * side; std::vector<unsigned char> px(3 * n); rd(a[3], px); V in(3 * n); const float mean[] = {0.485f, 0.456f, 0.406f}, sd[] = {0.229f, 0.224f, 0.225f};
    for (int k = 0; k < 3; k++) for (size_t i = 0; i < n; i++) in[k * n + i] = (px[i * 3 + k] / 255.f - mean[k]) / sd[k];
    Ort::Session e(env, a[2], so); const int64_t s[] = {1, 3, side, side}; auto v = Ort::Value::CreateTensor<float>(mi, in.data(), in.size(), s, 4); const char* name = "image"; if (op == "depth") { const char* to = "depth"; auto o = e.Run({}, &name, &v, 1, &to, 1); wr(a[4], {{o[0].GetTensorData<float>(), n}}); return 0; } auto o = e.Run({}, &name, &v, 1, FT, 3);
    std::vector<std::pair<const float*, size_t>> w; for (int k = 0; k < 3; k++) w.push_back({o[k].GetTensorData<float>(), cnt(SH[k])}); wr(a[4], w);
  } else {
    size_t n = 0; for (auto& s : SH) n += cnt(s); V ft(n); rd(a[3], ft); float p[] = {(float)atof(a[4]), (float)atof(a[5])}; const int64_t s[] = {1, 1, 1, 2};
    std::vector<Ort::Value> iv; iv.push_back(Ort::Value::CreateTensor<float>(mi, p, 2, s, 4)); size_t at = 0; for (auto& h : SH) { iv.push_back(Ort::Value::CreateTensor<float>(mi, ft.data() + at, cnt(h), h, 4)); at += cnt(h); }
    Ort::Session d(env, a[2], so); const char *ni[] = {"point", FT[0], FT[1], FT[2]}, *no[] = {"masks", "iou"}; auto o = d.Run({}, ni, iv.data(), 4, no, 2); wr(a[6], {{o[0].GetTensorData<float>(), 3 * 65536}, {o[1].GetTensorData<float>(), 3}});
  }
  return 0;
} catch (const std::exception& e) { printf("%s\n", e.what()); return 1; }
