// ORT QNN EP는 컨텍스트 파일(묶음당 0.5GB)을 통째로 힙에 읽는다(파일 매핑은 Windows 전용). 압축도 안 되는 데이터라 zram까지 채운다.
// 그래서 libonnxruntime.so의 fopen·fread·read·malloc·free·memcpy·memmove·memset 연결만 바꿔, 그 버퍼 자리에 파일 매핑을 돌려주고 복사는 건너뛴다. 올리기가 끝나면 원래대로 돌린다
#pragma once
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <elf.h>
#include <fcntl.h>
#include <link.h>
#include <mutex>
#include <string>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>
#include <atomic>
#include <thread>
namespace ctxmap {
inline std::string path; inline size_t want = 0, used = 0; inline char *lo = nullptr, *hi = nullptr; inline char* done = nullptr; inline std::mutex mu;
inline void* extra = nullptr; // qnnhook.h가 dlsym 자리에 넣을 함수
// 빠른 읽기(OLDREAD=1이면 끔): ORT의 streambuf는 버퍼에 4KB마다 1바이트를 쓰는데, 파일 매핑에 쓰면 그때마다 페이지 사본이 생겨 파일 하나에 0.7~1초가 든다.
// 그래서 읽는 동안에는 버려도 되는 2MB 메모리를 되풀이해 붙여 두고, 버퍼를 처음 쓰기 직전(ready — qnnhook.h가 부른다)에 같은 주소를 진짜 파일로 바꾼다
inline FILE* file = nullptr; inline size_t left = 0; inline bool junk = false, hooked = false; inline int fast = 0; // fast = 빠른 읽기를 쓴 수, hooked = ready를 불러 줄 자리가 준비됐다
inline char* mapJunk(size_t n) { const size_t P = 2 << 20; int fd = memfd_create("ctxmap", MFD_CLOEXEC); if (fd < 0) return nullptr; if (ftruncate(fd, P)) { close(fd); return nullptr; } char* m = (char*)mmap(nullptr, n, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0); bool ok = m != MAP_FAILED;
  for (size_t o = 0; ok && o < n; o += P) ok = mmap(m + o, n - o < P ? n - o : P, PROT_READ | PROT_WRITE, MAP_SHARED | MAP_FIXED | MAP_POPULATE, fd, 0) != MAP_FAILED; close(fd); if (!ok && m != MAP_FAILED) munmap(m, n); return ok ? m : nullptr; }
// 매핑을 그대로 넘기면 드라이버가 한 페이지씩 건드려 저장소에서 1.7초에 읽는다. 네 갈래로 미리 읽어 캐시에 올려 두면 0.22초다(runner/rdtest.cpp). PRE=0이면 끔
inline void warm(int fd, size_t n) { const char* e = getenv("PRE"); const int T = e ? atoi(e) : 4; std::atomic<size_t> at{0}; const size_t C = 4 << 20; std::vector<std::thread> v; for (int i = 0; i < T; i++) v.emplace_back([&] { char* b = (char*)mmap(nullptr, C, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0); if (b == MAP_FAILED) return; for (size_t o; (o = at.fetch_add(C)) < n;) if (pread(fd, b, C, (off_t)o) <= 0) break; munmap(b, C); }); for (auto& t : v) t.join(); }
inline bool ready(const void* b) { if (!junk || b != lo) return true; int fd = open(path.c_str(), O_RDONLY); void* m = fd < 0 ? MAP_FAILED : mmap(lo, hi - lo, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_FIXED, fd, 0); junk = false; if (m != MAP_FAILED) madvise(m, hi - lo, MADV_SEQUENTIAL), warm(fd, hi - lo); if (fd >= 0) close(fd); return m != MAP_FAILED; }
inline bool in(const void* p) { return (char*)p >= lo && (char*)p < hi; }
inline FILE* h_fopen(const char* p, const char* m) { size_t n = strlen(p); struct stat s; if (n > 8 && !strcmp(p + n - 8, "_qnn.bin") && *m == 'r' && !stat(p, &s)) { std::lock_guard<std::mutex> g(mu); path = p; want = s.st_size; return file = fopen(p, m); } return fopen(p, m); }
inline void* h_malloc(size_t n) { if (want && n >= want && n < want + 4096 && n > (64u << 20)) { std::lock_guard<std::mutex> g(mu); if (!lo && hooked && !getenv("OLDREAD")) if (char* m = mapJunk(n)) { lo = done = m; hi = lo + n; left = want; want = 0; junk = true; used++; fast++; return m; }
  if (!lo) { int fd = open(path.c_str(), O_RDONLY); void* m = mmap(nullptr, n, PROT_READ | PROT_WRITE, MAP_PRIVATE, fd, 0); close(fd); if (m != MAP_FAILED) { madvise(m, n, MADV_SEQUENTIAL); lo = done = (char*)m; hi = lo + n; want = 0; used++; return m; } } } return malloc(n); }
inline void h_free(void* p) { if (p && p == lo) { std::lock_guard<std::mutex> g(mu); munmap(lo, hi - lo); lo = hi = nullptr; junk = false; return; } free(p); }
inline void* h_memcpy(void* d, const void* s, size_t n) { return in(d) ? d : memcpy(d, s, n); }
// ORT 안의 streambuf는 4KB마다 첫 1바이트를 직접 쓴다 → 그 페이지가 사본(anon)이 된다. 값은 파일과 같으니 2MB마다 지나간 사본을 버려 파일로 되돌린다
inline void* h_memmove(void* d, const void* s, size_t n) { if (!in(d)) return memmove(d, s, n); if (junk) return d; char* e = (char*)((uintptr_t)d & ~(uintptr_t)4095); if (e - done >= (2 << 20)) { madvise(done, e - done, MADV_DONTNEED); done = e; } return d; }
inline void* h_memset(void* d, int c, size_t n) { return in(d) ? d : memset(d, c, n); }
inline size_t h_fread(void* d, size_t z, size_t n, FILE* f) { if (junk && f == file) { size_t k = z * n < left ? z * n : left; left -= k; return z ? k / z : 0; } if (in(d)) return fseeko(f, (off_t)(z * n), SEEK_CUR) ? 0 : n; return fread(d, z, n, f); } // 큰 읽기는 여기로 바로 온다
inline ssize_t h_read(int f, void* d, size_t n) { if (in(d)) { off_t c = lseek(f, 0, SEEK_CUR), e = lseek(f, 0, SEEK_END), k = e - c < (off_t)n ? e - c : (off_t)n; lseek(f, c + k, SEEK_SET); return k; } return read(f, d, n); }
struct Slot { void** at; void* old; }; inline std::vector<Slot> slots;
inline int each(dl_phdr_info* i, size_t, void*) { if (!i->dlpi_name || !strstr(i->dlpi_name, "libonnxruntime.so")) return 0; auto b = i->dlpi_addr; const ElfW(Dyn)* d = nullptr; for (int k = 0; k < i->dlpi_phnum; k++) if (i->dlpi_phdr[k].p_type == PT_DYNAMIC) d = (const ElfW(Dyn)*)(b + i->dlpi_phdr[k].p_vaddr); if (!d) return 1;
  const ElfW(Sym)* sy = nullptr; const char* st = nullptr; const ElfW(Rela)* jr = nullptr; size_t jn = 0; for (; d->d_tag; d++) switch (d->d_tag) { case DT_SYMTAB: sy = (decltype(sy))(b + d->d_un.d_ptr); break; case DT_STRTAB: st = (const char*)(b + d->d_un.d_ptr); break; case DT_JMPREL: jr = (decltype(jr))(b + d->d_un.d_ptr); break; case DT_PLTRELSZ: jn = d->d_un.d_val / sizeof(ElfW(Rela)); break; }
  struct { const char* n; void* f; } H[] = {{"fopen", (void*)h_fopen}, {"malloc", (void*)h_malloc}, {"free", (void*)h_free}, {"memcpy", (void*)h_memcpy}, {"memmove", (void*)h_memmove}, {"memset", (void*)h_memset}, {"fread", (void*)h_fread}, {"read", (void*)h_read}, {"dlsym", extra}}; const size_t pg = sysconf(_SC_PAGESIZE);
  for (size_t k = 0; k < jn; k++) for (auto& h : H) if (h.f && !strcmp(st + sy[ELF64_R_SYM(jr[k].r_info)].st_name, h.n)) { void** a = (void**)(b + jr[k].r_offset); mprotect((void*)((uintptr_t)a & ~(pg - 1)), pg, PROT_READ | PROT_WRITE); slots.push_back({a, *a}); *a = h.f; } return 1; }
inline size_t on() { used = 0; fast = 0; slots.clear(); dl_iterate_phdr(each, nullptr); return slots.size(); }
inline void off() { for (auto& s : slots) if (s.at) *s.at = s.old; slots.clear(); if (lo) munmap(lo, hi - lo), lo = hi = nullptr; want = 0; junk = hooked = false; file = nullptr; } // 연결된 버퍼가 남아 있으면 안 되므로 세션을 다 만든 뒤에만 부른다
}
