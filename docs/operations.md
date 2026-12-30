# 돌리기

시험과 빌드는 이 저장소만으로 한 컴퓨터에서 할 수 있다. 바로 깔아 쓸 모드 파일도 `scripts/build-here.sh` 하나로 나온다. `scripts/`의 큰 묶음(`verify.sh`, `build-core.sh`, `package-mod.sh`, `build-imgui.sh`)은 여러 컴퓨터를 나눠 쓰도록 만들어져서, SSH로 닿는 시험용 맥·시험용 윈도우·리눅스(윈도우 안의 우분투도 된다)가 있어야 돈다.

## 갖출 것

| 무엇 | 판 | 쓰는 곳 |
|---|---|---|
| Rust | 1.90 이상. 나눠 줄 파일은 `scripts/build-core.sh`가 1.100.1로 못박는다 | 코어 |
| C 컴파일러 | 맥은 Xcode 명령줄 도구, 윈도우는 MSVC, 리눅스는 gcc | zstd |
| JDK | 25 | 모드 |
| Python | 3.9 이상. 딴 패키지는 필요 없다 | `scripts/notices.py`, `bench/` |
| 화면 | 로그인된 데스크톱. Vulkan만 볼 때는 없어도 된다(`-Pwindowless`) | 게임 시험 |

첫 모드 빌드는 마크와 모드 부품을 내려받는다. 게임 사이트를 막는 망에서는 다른 컴퓨터가 받은 Gradle 캐시를 복사해(`scripts/seed-windows.sh`가 맥의 것을 윈도우로 옮긴다) `--offline`으로 돌린다.

## 처음 한 번

순서대로 한다. 모드의 시험은 코어 쪽 프로그램을 부르므로 코어가 먼저다.

```sh
cd core
cargo build -p teseract-link --bin teseract-stand-in-core --locked   # 모드 단위 시험이 부르는 대역 코어. 없으면 시험이 실패한다
cargo build -p teseract --release --locked                            # 게임 시험이 부르는 진짜 코어. 없으면 그 시험을 건너뛰고 "NOT CHECKED"라고 찍는다
cd ../mod/fabric-26.4
./gradlew build -x runClientGameTest                                  # 모드 파일과 단위 시험. 이 모드 파일에는 코어가 없다
```

전용 서버를 쓰는 시험까지 하려면 마크 이용 약관에 동의한 사람이 자기 Gradle 사용자 폴더의 `gradle.properties`에 `teseractMinecraftEula=true`를 적는다. 없으면 그 부분은 "NOT CHECKED"로 빠지고, `verify.sh --game`은 그것을 실패로 친다.

## 이 컴퓨터에서 쓸 모드 파일

`scripts/build-here.sh`. 코어를 이 컴퓨터의 시스템용으로만 만들어 모드 파일에 넣고, 나눠 줄 파일과 같은 확인(`checkShippedJar`, `runShippedCore`)을 한다. 결과는 `build/here/teseract-fabric-26.4-<판>-only-<시스템>.jar`다. 다른 시스템의 코어가 없으므로 남에게 주지 않는다. 다른 컴퓨터도 git 기록도 필요 없다. 윈도우에서는 Git의 셸에서 돌린다.

## 시험 컴퓨터 알려 주기

스크립트는 `mac`, `windows`, `linux`라는 이름만 안다. 그것이 어느 컴퓨터인지는 `docs/local/computers.conf`에 적는다. 이 파일은 저장소에 올라가지 않는다. `scripts/computers.example.conf`를 복사해 채운다. 작업 폴더(worktree)에서는 원래 폴더의 `docs/local`을 읽으므로 한 번만 적으면 된다. 다른 파일을 쓰려면 `TESERACT_COMPUTERS`에 경로를 준다.

```sh
scripts/remote.sh sync mac                                    # 이 작업 폴더를 그 컴퓨터의 ~/teseract-agent/work/<가지 이름>으로
scripts/remote.sh run  windows 'cd core && cargo test --workspace --locked'
scripts/remote.sh gui  mac 'cd mod/fabric-26.4 && ./gradlew runClientGameTest -Pgraphics=vulkan' 2700   # 로그인된 화면에서, 초
scripts/remote.sh get  mac mod/fabric-26.4/build/run/clientGameTest ./out
```

- 명령은 모두 `sh`의 것이고 작은따옴표를 쓸 수 없다. 윈도우에서는 Git의 셸이 받는다. Gradle은 `cmd /c gradlew.bat …`로 부른다.
- `gui`는 맥에서만 되고 한 번에 하나만 돈다. 다른 것이 돌면 줄을 선다.
- 그 컴퓨터에서 쓰는 것은 모두 `teseract-agent` 폴더 안에 있다. `sync`는 `target`, `build`, `.gradle`, `run`을 남기고 소스를 갈아 끼운다.

## 날마다

| 하려는 것 | 명령 |
|---|---|
| 코어 확인 | `cd core && cargo fmt --check && cargo clippy --workspace --all-targets --locked -- -D warnings && cargo test --workspace --locked` |
| 모드 확인 | `cd mod/fabric-26.4 && ./gradlew build -x runClientGameTest` |
| 게임 시험, 한 방식 | `./gradlew runClientGameTest -Pgraphics=vulkan` (또는 `opengl`) |
| 일부만 | `-Ponly=RecordTest`, `-Ponly=EditorTest.tracks` |
| 화면 없이 | `-Pwindowless` (Vulkan만) |
| 번호가 다른 진짜 서버에서 | `-Pcontent=front -Ponly=OtherServerTest`. 시험용 모드 하나를 게임과 서버에 다르게 넣고, 서버를 따로 켠다. **전체 시험에 들어 있지 않다.** 서버의 이용 약관에 동의한 컴퓨터에서만 돈다 |
| 셰이더와 함께 | `-Pshaders -Ponly=WatchTest.shaders`. 맥에서는 Vulkan만. 진짜 팩은 `-PshaderPack=<파일>` |
| 숨은 게임만 | `./gradlew runWorkerCheck -Pgraphics=vulkan` |
| 영상을 밖에서 보기 | `./gradlew runVideoCheck -Pgraphics=vulkan [-Ponly=queue,cuts] [-PshaderPack=<파일>]` |
| 플래시백 녹화본을 가져와 우리 것과 견주기 | `./gradlew runImportCheck -Pgraphics=vulkan [-Pwindowless] -Pfiles=<폴더>`. 폴더의 짜임은 `verification/import.md` |
| 다시보기 견주기 | `./gradlew runReplayCheck -Pgraphics=vulkan [-Pwindowless]` |
| 한 시간 녹화본에서 건너뛰기 재기 | 위에 `-Phour=72000@200`(1초에 200틱으로 찍는다)이나 `-Phour=<녹화본>`. 뒤에 `+far`(늘 새 땅), `+view12`, `+first`(숨은 게임 없이)를 붙인다 |
| 녹화가 게임을 얼마나 늦추나 | `./gradlew runRecordBench -Pgraphics=vulkan [-Ppoints=100]`. 화면이 있어야 한다 |
| 재는 도구의 시험 | `python3 -m unittest discover -s bench/tests` |
| 모두 한 번에(시험 컴퓨터로) | `scripts/verify.sh`, 게임까지는 `scripts/verify.sh --game`. Rust를 리눅스에서 보려면 `RUST_HOST=linux` |

- `verify.sh`는 작업마다 `이름: exit 번호`를 찍고, 하나라도 실패하면 0이 아닌 번호로 끝난다. 뒤에 파이프를 붙이지 않는다. 전체 기록의 자리는 마지막 줄에 있다.
- 게임 시험의 결과와 사진은 `mod/fabric-26.4/build/run/clientGameTest`에 있다. 틀린 영상과 그림은 다음 실행이 지우지 않게 옆에 남는다.
- 스피커는 울리지 않는다. 시험 게임의 전체 음량은 0이다.

## 통로의 보기 메시지

`TESERACT_WRITE_EXAMPLES=1 cargo test -p teseract-link --test examples`로 다시 쓰고, 그다음 자바 쪽 단위 시험을 돌린다. 손으로 고치지 않는다.

## 나눠 줄 파일 만들기

`scripts/package-mod.sh`. 결과는 `build/teseract-fabric-26.4-<판>.jar`이고 속은 `build/shipped-jar.txt`에 적힌다. 안에서 하는 일의 순서는 이렇다.

1. `build-core.sh`: 네 코어를 맥 둘(arm64, x86_64), 윈도우, 리눅스(musl)로 만든다. `core/`의 모든 파일의 지문이 그대로면 다시 만들지 않는다. 한 곳이라도 다른 소스로 만들었거나 켜지지 않으면 실패하고 앞의 결과를 그대로 둔다. 리눅스 컴퓨터가 답하지 않으면 리눅스용만 맥에서 Zig로 만든다. 이때는 아무도 켜 보지 않은 것이다. 파일만 읽어서 정적인지, glibc나 다른 라이브러리를 찾지 않는지 본다(`scripts/elf.py`, 리눅스에서 만든 것도 똑같이 본다). 어디서 만들었고 켜 봤는지는 `build/core-dist/manifest.json`의 `built_on`과 `starts`에 있고, 묶을 때도 "Never started"라고 찍힌다. 컴퓨터가 돌아오면 `build-core.sh --force`로 다시 만든다.
2. 깨끗한 곳에서 모드 파일을 만들며 코어를 넣는다(`-PcoreDist`). 다른 컴퓨터가 없을 때 맥에서만 써 보려면 `package-mod.sh --only-mac`. 맥용 코어 둘만 든 파일이 `build/only-mac/`에 따로 생긴다. 남에게 주지 않는다.
3. `checkShippedJar`: 코어의 지문, 크기, 시험용 파일이 섞였는지, 이용 조건 목록이 맞는지 본다.
4. `runShippedCore`: 그 파일에서 꺼낸 코어를 켜 본다.

그다음 사람이 깐 것처럼 확인한다: `./gradlew runInstalled -PmodFile=<모드 파일> -Pfresh`. 옛 코어 위에 바꿔 까는 것은 `-PolderCore=<프로그램>`, Fabric API만 있는 게임은 `bench/bare/bare.py`다.

- 크레이트나 부품이 바뀌었으면 먼저 `python3 scripts/notices.py write`를 하고 결과를 커밋한다. 안 하면 3에서 멈춘다.
- imgui-java의 판을 올릴 때만 `scripts/build-imgui.sh`로 네이티브 파일 셋을 다시 만든다. `--check`는 지금 파일이 목록과 같은지만 본다.
- 판 번호는 `core/Cargo.toml`과 `mod/fabric-26.4/gradle.properties` 두 곳에 있다. 모드는 코어의 번호를 `Cargo.toml`에서 읽는다.
- 올리거나 보내는 단계는 스크립트에 없다. 주인이 정한 뒤에 따로 한다.

## GitHub에서 만들기

우리 컴퓨터 없이, 공개된 소스만으로 같은 파일을 만든다. 받는 사람이 그 파일이 이 소스에서 나왔는지 확인할 수 있다.

- `.github/workflows/build.yml`: 올릴 때와 풀 리퀘스트마다 돌고, 손으로도 켤 수 있다. 맥, 윈도우, 리눅스에서 Rust 확인 셋(모양, clippy, 시험), 맥에서 모드 빌드와 단위 시험. 게임 시험은 없다. 거기에는 그래픽 카드가 없다. 빌드에 드는 문서는 `docs/protocol.md` 하나다(통로의 시험이 읽는다).
- `.github/workflows/release.yml`: 손으로 켜거나 `v`로 시작하는 태그를 올릴 때만 돈다. 위의 확인을 모두 하고, 네 코어를 `scripts/remote/build-core.sh`로 만들고, 모드 파일을 `checkShippedJar`와 `runShippedCore`로 본 다음, SHA-256과 만든 곳의 증명을 붙여 **초안**으로 둔다. 공개는 사람이 Releases 화면에서 누른다. 태그는 `v<판>`이나 `v<판>-<이름>`이어야 한다(`v0.1.0-beta.1`).
- 받은 사람의 확인: `gh attestation verify <모드 파일> -R <저장소>`. 증명은 공개 저장소에서만 된다. 비공개인 동안에는 release.yml이 그 단계에서 멈춘다.
- **아무것도 캐시하지 않는다.** Loom은 받은 마인크래프트를 Gradle 폴더의 `caches/fabric-loom`과 프로젝트의 `.gradle/loom-cache`에 둔다. 캐시는 풀 리퀘스트를 여는 누구나 읽을 수 있어서, 넣으면 남의 게임 파일을 나눠 주는 것이 된다. `cache-mode: none`이 이것을 막는다. 올리는 결과물도 우리 파일의 폴더뿐이다.
- 권한은 읽기뿐이다. 쓰는 것은 release.yml의 마지막 일 하나이고, 그 일은 우리 코드를 돌리지 않는다. 비밀값은 필요 없다.
- 남의 동작(action)은 GitHub 것 넷이고 커밋으로 못박았다. 올릴 때는 새 판의 커밋을 찾아 번호 옆의 글과 함께 바꾼다.
- 컴파일러의 판은 `scripts/build-core.sh`의 `rust=` 한 곳에만 있다.
- 고친 뒤에는 `actionlint`(1.7.12는 `cache-mode`를 아직 모른다)와 `zizmor --offline .github/workflows`로 본다.

## 안내서 확인

`python3 scripts/try-guide.py README.md <시험용 홈 폴더>`가 안내서의 모든 명령을 적힌 그대로 돌린다. `<시험용 홈 폴더>`에는 `runInstalled`가 한 번 쓴 Teseract 폴더의 복사본을 둔다.

## 완성 확인

- 가벼움: `bench/size.py`, `bench/idle.py`, `bench/fps/fps.py`, `bench/against_flashback.py`. 목표에 닿으면 0, 못 닿으면 1, 판정 못 하면 3으로 끝난다. 다른 일이 없는 컴퓨터에서 한다.
- 처음부터 끝까지: `bench/accept/first_release.py`. 시험 월드(`bench/stage/make_world.py`)와 시험용 데이터 폴더가 있어야 한다. `--no-claude`가 없으면 클로드 코드를 부른다.

## 설정

사람이 바꾸는 것은 편집기나 `settings_set`으로 바꾼다. `settings.toml`의 `[advanced]`에만 있는 숫자는 아래다. 파일에 틀린 줄이 있으면 코어는 기본값으로 돌고, 고칠 때까지 이 파일에 쓰지 않는다.

| 이름 | 기본 | 뜻 |
|---|---|---|
| `record_flush_seconds` | 5 | 녹화를 디스크에 쓰는 간격 |
| `reconnect_wait_seconds` | 60 | 끊긴 녹화가 게임을 기다리는 시간. 사람이 맡긴 영상도 맡긴 게임을 그만큼 기다린다 |
| `default_fov` | 70 | `fov` 트랙이 없을 때의 시야각 |
| `human_turn_idle_seconds`, `ai_turn_idle_seconds` | 600 | 이만큼 쉬면 차례를 놓은 것으로 본다. 시험할 때 줄이면 편하다 |
| `history_limit` | 500 | 장면마다 남기는 편집 칸 |
| `worker_idle_seconds` | 300 | 노는 숨은 게임을 끄기까지 |
| `preview_width`, `preview_height`, `preview_wait_seconds` | 640, 360, 30 | 미리보기 크기와 차례를 기다리는 시간 |
| `bitrate_mbps_at_1080p60` | 40 | 비트레이트를 안 정한 영상의 기준 |
| `ae_pixels_per_block` | 100 | 애프터이펙트에서 1블록의 크기 |
| `import_spare_mb` | 2048 | 다른 모드의 녹화본을 가져올 때 디스크에 남겨 두는 자리(MB). 이보다 적어지면 가져오기를 멈추고 만들던 것을 지운다 |
| `http_port` | 47825 | 먼저 써 보는 포트. 시험에서 0으로 두면 빈 번호를 쓴다 |
| `core_idle_seconds` | 120 | 할 일 없는 코어가 꺼지기까지 |

실행할 때 주는 것:

| 이름 | 누구에게 | 뜻 |
|---|---|---|
| `TESERACT_DATA`, `--data <폴더>` | 코어와 명령 | 다른 Teseract 폴더 |
| `-Dteseract.data=<폴더>` | 게임 | 위와 같다. 시험은 꼭 준다 |
| `-Dteseract.core.command=<프로그램\|옵션>` | 게임 | 모드 파일의 코어 대신 이것을 켠다 |
| `-Dteseract.worker=<번호>` | 게임 | 숨은 게임으로 켠다. 코어만 쓴다 |

## 문제가 생기면

- 코어가 남긴 말: Teseract 폴더의 `logs/core.log`. 숨은 게임의 출력은 `workers/<번호>.log`, 죽은 까닭은 `workers/<번호>.crash.log`다.
- 지금 상태: `teseract status`. 붙은 게임, 숨은 게임, 맡긴 영상, 사람이 고칠 문제가 나온다.
- 멈춘 코어: `endpoint.json`의 `pid`를 끝낸다. 녹화와 장면은 온전하고, 다음에 필요한 쪽이 다시 켠다. 뽑던 영상은 `failed`가 되어 `export_resume`으로 잇는다.
