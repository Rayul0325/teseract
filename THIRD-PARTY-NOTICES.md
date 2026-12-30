# 쓰는 부품과 이용 조건 / Third-party notices

모드 파일 하나에 들어 있는, 남이 만든 것의 목록이다. 이용 조건의 원문과 저작권 표시는 모두 [`THIRD-PARTY-LICENSES.txt`](THIRD-PARTY-LICENSES.txt)에 있다. 두 파일 다 모드 파일 안에도 있다.

Everything made by others inside the mod file. The full licence texts and copyright lines are in `THIRD-PARTY-LICENSES.txt`; the mod file contains both files.

FreeType의 조건이 적으라고 한 글: Portions of this software are copyright © 2024 The FreeType Project (www.freetype.org). All rights reserved.

## 모드 파일에 든 것

이 부분은 `scripts/notices.py write`가 쓴다. 크레이트가 아닌 것은 `notices/parts.json`에서 고친다.

<!-- scripts/notices.py writes from here -->

### 편집기와 코어에 든 것

| 부품 | 쓰는 곳 | 이용 조건 | 우리가 고른 것 |
|---|---|---|---|
| Zstandard 1.6.0 | 코어. 크레이트 zstd-sys 안의 C 코드 | BSD-3-Clause | BSD-3-Clause |
| Rust standard library 1.100.1 | 코어. crossbeam과 backtrace에서 온 부분 포함 | MIT 또는 Apache-2.0 | MIT |
| Unicode tables of the Rust standard library 1.100.1 | 코어. Rust 표준 라이브러리 안의 유니코드 표 | Unicode-3.0 | Unicode-3.0 |
| compiler-builtins and its libm 1.100.1 | 코어. Rust 컴파일러가 넣는 기본 계산 | MIT 그리고 Apache-2.0 WITH LLVM-exception | MIT 그리고 Apache-2.0 WITH LLVM-exception |
| addr2line (in the Rust standard library) 0.27.1 | 맥과 리눅스 코어. Rust 표준 라이브러리 안 | Apache-2.0 또는 MIT | MIT |
| adler2 (in the Rust standard library) 2.0.1 | 맥과 리눅스 코어. Rust 표준 라이브러리 안 | 0BSD 또는 MIT 또는 Apache-2.0 | MIT |
| cfg-if (in the Rust standard library) 1.0.4 | 코어. Rust 표준 라이브러리 안 | MIT 또는 Apache-2.0 | MIT |
| gimli (in the Rust standard library) 0.34.0 | 맥과 리눅스 코어. Rust 표준 라이브러리 안 | MIT 또는 Apache-2.0 | MIT |
| hashbrown (in the Rust standard library) 0.17.1 | 코어. Rust 표준 라이브러리 안 | MIT 또는 Apache-2.0 | MIT |
| libc (in the Rust standard library) 0.2.189 | 맥과 리눅스 코어. Rust 표준 라이브러리 안 | MIT 또는 Apache-2.0 | MIT |
| memchr (in the Rust standard library) 2.8.3 | 맥과 리눅스 코어. Rust 표준 라이브러리 안 | Unlicense 또는 MIT | MIT |
| miniz_oxide (in the Rust standard library) 0.9.1 | 맥과 리눅스 코어. Rust 표준 라이브러리 안 | MIT 또는 Zlib 또는 Apache-2.0 | MIT |
| object (in the Rust standard library) 0.39.1 | 맥과 리눅스 코어. Rust 표준 라이브러리 안 | Apache-2.0 또는 MIT | MIT |
| rustc-demangle (in the Rust standard library) 0.1.28 | 코어. Rust 표준 라이브러리 안 | MIT 또는 Apache-2.0 | MIT |
| LLVM libunwind and start files | 리눅스 코어 | Apache-2.0 WITH LLVM-exception | Apache-2.0 WITH LLVM-exception |
| musl 1.2.5 | 리눅스 코어 | MIT | MIT |
| Microsoft C runtime | 윈도우 코어와 편집기의 윈도우용 네이티브 파일. 이용 조건이 따로 적을 글을 요구하지 않는다 | Visual Studio 이용 조건의 "배포 가능한 코드" | Visual Studio 이용 조건의 "배포 가능한 코드" |
| imgui-java 1.92.7.1 | 편집기 | MIT | MIT |
| JNI header of Android 16.0.0_r1 | 편집기의 네이티브 파일. 자바와 잇는 작은 함수들 | Apache-2.0 | Apache-2.0 |
| Dear ImGui 1.92.7 | 편집기의 네이티브 파일 | MIT | MIT |
| stb_truetype, stb_rect_pack, stb_textedit | 편집기의 네이티브 파일. Dear ImGui와 FreeType 안 | MIT 또는 Unlicense | MIT |
| ProggyClean and ProggyForever | 편집기의 네이티브 파일. Dear ImGui에 든 기본 글꼴 | MIT | MIT |
| Lists of Joyo and Jinmeiyo Kanji | 편집기의 네이티브 파일. Dear ImGui에 든 한자 목록 | CC-BY-4.0 | CC-BY-4.0 |
| ImPlot | 편집기의 네이티브 파일 | MIT | MIT |
| imnodes | 편집기의 네이티브 파일 | MIT | MIT |
| ImGuizmo | 편집기의 네이티브 파일 | MIT | MIT |
| ImGuiColorTextEdit | 편집기의 네이티브 파일 | MIT | MIT |
| imgui-node-editor | 편집기의 네이티브 파일 | MIT | MIT |
| imgui_club (memory editor) | 편집기의 네이티브 파일 | MIT | MIT |
| imgui-knobs | 편집기의 네이티브 파일 | MIT | MIT |
| dtl | 편집기의 네이티브 파일. ImGuiColorTextEdit 안 | BSD-3-Clause | BSD-3-Clause |
| FreeType 2.13.3 | 편집기의 네이티브 파일 | FTL 또는 GPL-2.0-or-later | FTL |
| BDF and PCF drivers of FreeType 2.13.3 | 편집기의 네이티브 파일. FreeType 안 | MIT | MIT |
| zlib 1.3 | 편집기의 네이티브 파일. FreeType 안 | Zlib | Zlib |
| LLVM C++ library (libc++, libc++abi, libunwind) | 편집기의 리눅스용 네이티브 파일 | Apache-2.0 WITH LLVM-exception | Apache-2.0 WITH LLVM-exception |
| Pretendard 1.3.9 | 편집기 글꼴. 고치지 않은 원본 파일 | OFL-1.1 | OFL-1.1 |
| Adobe Spectrum 2 workflow icons 5.0.0 | 편집기 단추의 그림 기호 | Apache-2.0 | Apache-2.0 |
| Adobe Spectrum 2 design data | 편집기의 색과 크기 값 | Apache-2.0 | Apache-2.0 |

### 코어에 든 Rust 크레이트

| 크레이트 | 어느 코어에 | 이용 조건 | 우리가 고른 것 |
|---|---|---|---|
| adler2 2.0.1 | 모두 | 0BSD 또는 MIT 또는 Apache-2.0 | MIT |
| base64 0.23.1 | 모두 | MIT 또는 Apache-2.0 | MIT |
| bitflags 2.13.2 | 맥, 리눅스 | MIT 또는 Apache-2.0 | MIT |
| block-buffer 0.10.4 | 모두 | MIT 또는 Apache-2.0 | MIT |
| cfg-if 1.0.5 | 모두 | MIT 또는 Apache-2.0 | MIT |
| cpufeatures 0.2.17 | 모두 | MIT 또는 Apache-2.0 | MIT |
| crc32fast 1.5.6 | 모두 | MIT 또는 Apache-2.0 | MIT |
| crypto-common 0.1.7 | 모두 | MIT 또는 Apache-2.0 | MIT |
| digest 0.10.7 | 모두 | MIT 또는 Apache-2.0 | MIT |
| equivalent 1.0.3 | 모두 | Apache-2.0 또는 MIT | MIT |
| errno 0.3.15 | 맥 | MIT 또는 Apache-2.0 | MIT |
| fs4 1.1.1 | 모두 | MIT 또는 Apache-2.0 | MIT |
| generic-array 0.14.7 | 모두 | MIT | MIT |
| getrandom 0.4.4 | 모두 | MIT 또는 Apache-2.0 | MIT |
| hashbrown 0.17.2 | 모두 | MIT 또는 Apache-2.0 | MIT |
| httparse 1.10.1 | 모두 | MIT 또는 Apache-2.0 | MIT |
| indexmap 2.15.0 | 모두 | Apache-2.0 또는 MIT | MIT |
| itoa 1.0.19 | 모두 | MIT 또는 Apache-2.0 | MIT |
| libc 0.2.192 | 맥, 리눅스 | MIT 또는 Apache-2.0 | MIT |
| libm 0.2.16 | 모두 | MIT | MIT |
| linux-raw-sys 0.12.1 | 리눅스 | Apache-2.0 WITH LLVM-exception 또는 Apache-2.0 또는 MIT | MIT |
| memchr 2.8.4 | 모두 | Unlicense 또는 MIT | MIT |
| miniz_oxide 0.8.9 | 모두 | MIT 또는 Zlib 또는 Apache-2.0 | MIT |
| rustix 1.1.7 | 맥, 리눅스 | Apache-2.0 WITH LLVM-exception 또는 Apache-2.0 또는 MIT | MIT |
| serde 1.0.230 | 모두 | MIT 또는 Apache-2.0 | MIT |
| serde_core 1.0.230 | 모두 | MIT 또는 Apache-2.0 | MIT |
| serde_json 1.0.157 | 모두 | MIT 또는 Apache-2.0 | MIT |
| serde_spanned 1.1.3 | 모두 | MIT 또는 Apache-2.0 | MIT |
| sha2 0.10.9 | 모두 | MIT 또는 Apache-2.0 | MIT |
| toml_datetime 1.1.3+spec-1.1.0 | 모두 | MIT 또는 Apache-2.0 | MIT |
| toml_edit 0.25.22+spec-1.1.0 | 모두 | MIT 또는 Apache-2.0 | MIT |
| toml_parser 1.1.7+spec-1.1.0 | 모두 | MIT 또는 Apache-2.0 | MIT |
| toml_writer 1.2.0+spec-1.1.0 | 모두 | MIT 또는 Apache-2.0 | MIT |
| typenum 1.20.1 | 모두 | MIT 또는 Apache-2.0 | MIT |
| uuid 1.30.0 | 모두 | Apache-2.0 또는 MIT | MIT |
| windows-link 0.101.0 | 윈도우 | MIT 또는 Apache-2.0 | MIT |
| windows-link 0.2.1 | 윈도우 | MIT 또는 Apache-2.0 | MIT |
| windows-sys 0.101.0 | 윈도우 | MIT 또는 Apache-2.0 | MIT |
| windows-sys 0.61.2 | 윈도우 | MIT 또는 Apache-2.0 | MIT |
| winnow 1.0.5 | 모두 | MIT | MIT |
| zmij 1.0.23 | 모두 | MIT | MIT |
| zstd 0.13.6 | 모두 | BSD-3-Clause | BSD-3-Clause |
| zstd-safe 7.4.2 | 모두 | BSD-3-Clause | BSD-3-Clause |
| zstd-sys 2.2.1+zstd.1.6.0 | 모두 | BSD-3-Clause 그리고 BSD-2-Clause | BSD-3-Clause 그리고 BSD-2-Clause |

<!-- to here -->

## 저장소에만 있고 모드 파일에는 없는 것

| 부품 | 자리 | 이용 조건 |
|---|---|---|
| Gradle Wrapper | `mod/fabric-26.4/gradle/wrapper`, `mod/fabric-26.4/gradlew`, `mod/fabric-26.4/gradlew.bat` | Apache-2.0 |

## 함께 나눠 주지 않고 쓰는 사람의 컴퓨터가 따로 받는 것

| 프로그램 | 받는 곳 | 이용 조건 |
|---|---|---|
| ffmpeg 9.1 (컴퓨터에 쓸 만한 것이 없을 때만) | 윈도우 gyan.dev, 맥 Martin Riedl, 리눅스 BtbN | GPL-3.0. 따로 된 프로그램으로 부르기만 한다 |
