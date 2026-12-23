# 출처

`syntax.json`, `primitives.json`, `hash.json`, `expand/`는 와카아카(`joykst96/wakaaka`, MIT) `packages/core/conformance`의 사본이다. 커밋 `61410a8`, 2026-12-24에 복사했다.
웹(TypeScript), ComfyUI 노드(Python), 이 앱(Kotlin)이 같은 세트를 통과해야 같은 글과 시드에서 같은 결과가 나온다. 여기서 직접 고치지 않는다.
명세(`docs/SPEC.md`)가 바뀌면 와카아카의 세트를 다시 복사하고 이 커밋을 갱신한다.

`bundles.json`과 `text.json`은 `make_text.py`가 `joykst96/comfyui-wakaaka`(커밋 `222983b`)로 만든다. 여러 줄 칸의 규칙(메모 줄, 이름, 띄어쓰기 다듬기)은 명세가 아니라 그 노드가 기준이다.

```
uv run --no-project python -I make_text.py <comfyui-wakaaka 폴더>
```
