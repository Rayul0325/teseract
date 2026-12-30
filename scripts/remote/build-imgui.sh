#!/bin/sh
# One step of scripts/build-imgui.sh, which calls it on the build computers; nobody needs to run it by hand.
#   build-imgui.sh sources              on a Mac: gets imgui-java and makes the C++ sources of the native file, in out/src
#   build-imgui.sh macos|linux|windows  compiles out/src into out/<system>/
# Everything stays in ~/teseract-agent. What is fetched is pinned: by commit (git checks the content) or by SHA-256.
set -eu
step=${1:?step}
agent=$HOME/teseract-agent
top=$PWD
name=imgui-java64
commit=b164a88602af3e28483efbb4d85aea372010c7c5   # v1.92.7.1
jobs=${CARGO_BUILD_JOBS:-4}
fail() { echo "build-imgui: $step: $*" >&2; exit 1; }
sums() { if command -v sha256sum >/dev/null 2>&1; then sha256sum "$@"; else shasum -a 256 "$@"; fi; }
fetch() { # <address> <sha256> <file>
  if [ ! -f "$3" ] || [ "$(sums "$3" | cut -d' ' -f1)" != "$2" ]; then
    mkdir -p "$(dirname "$3")"; curl -fsSL --retry 5 -o "$3" "$1" || fail "cannot download $1"
    [ "$(sums "$3" | cut -d' ' -f1)" = "$2" ] || fail "$1 is not the file that was pinned"
  fi
}

if [ "$step" = sources ]; then
  # The same as `gradlew imgui-binding:generateLibs -Dfreetype=true` there (buildSrc/.../GenerateLibs.groovy), up to the point
  # where it calls Ant and MinGW: it cannot use the compiler of Microsoft, nor Zig.
  git=$agent/work/imgui-java
  if [ "$(git -C "$git" rev-parse HEAD 2>/dev/null)" != $commit ]; then
    rm -rf "$git"; git clone -q --no-checkout https://github.com/SpaiR/imgui-java.git "$git"
    git -C "$git" -c advice.detachedHead=false checkout -q $commit
  fi
  git -C "$git" submodule update -q --init --force
  git -C "$git" submodule foreach -q git clean -qfdx
  bash "$git/buildSrc/scripts/apply_vendor_patches.sh"
  jars=$agent/tools/jnigen; maven=https://repo1.maven.org/maven2
  fetch $maven/com/badlogicgames/gdx/gdx-jnigen/2.5.2/gdx-jnigen-2.5.2.jar 1cc95851399693904f2da171102c5a5796616143c8351c9fe3fabc33fc7d2d22 $jars/jnigen.jar
  fetch $maven/com/badlogicgames/gdx/gdx-jnigen-loader/2.5.2/gdx-jnigen-loader-2.5.2.jar df81f23cfd6785c52d35e108eeaa3930f559d4d2770a6102e75ca7bfa6f9f27a $jars/loader.jar
  fetch $maven/com/github/javaparser/javaparser-core/3.14.14/javaparser-core-3.14.14.jar 6781985e2b17142bd07e1a7be59b793485cb026b37667377d16610ae98148b6e $jars/javaparser.jar
  rm -rf out; mkdir -p out/classes out/src/jni out/src/freetype
  # jnigen starts javac itself, with these paths in one line: they must have no spaces.
  find "$git/imgui-binding/src/generated/java" -name '*.java' > out/java.txt
  javac -nowarn --release 8 -encoding UTF-8 -d out/classes @out/java.txt 2>/dev/null || fail "javac failed"
  cat > out/Generate.java <<'END'
class Generate {
	public static void main(String[] args) throws Exception {
		new com.badlogic.gdx.jnigen.NativeCodeGenerator().generate(args[0], args[1], args[2]);
	}
}
END
  java -cp "$jars/jnigen.jar:$jars/loader.jar:$jars/javaparser.jar" out/Generate.java "$git/imgui-binding/src/generated/java" "$top/out/classes" "$top/out/src/jni" > out/generate.log 2>&1 || { tail -20 out/generate.log; fail "jnigen failed"; }
  cd out/src/jni
  for from in imgui imnodes imgui-node-editor imguizmo implot ImGuiColorTextEdit imgui_club/imgui_memory_editor imgui-knobs; do
    find "$git/include/$from" -maxdepth 1 \( -name '*.h' -o -name '*.cpp' -o -name '*.inl' \) -exec cp {} . \;
  done
  cp "$git"/imgui-binding/src/main/native/* .
  mkdir -p misc/freetype jni-headers; cp "$git"/include/imgui/misc/freetype/*.h "$git"/include/imgui/misc/freetype/*.cpp misc/freetype/
  change() { grep -qF "$2" "$1" || fail "$1 has no $2"; sed "s|$2|$3|" "$1" > x.tmp; mv x.tmp "$1"; }
  change imconfig.h '//#define IMGUI_ENABLE_FREETYPE' '#define IMGUI_ENABLE_FREETYPE'
  change imgui_draw.cpp 'ImGuiFreeType::GetFontLoader()' 'ImFontAtlasGetFontLoaderForStbTruetype()'
  # Arrays on the stack whose length is known only while running are an invention of GCC. The same as a vector, everywhere.
  change imconfig.h '#include "jni_assertion.h"' '#include "jni_assertion.h"\
#include <vector>'
  for file in $(grep -lE '^JNIEXPORT' *.cpp); do
    sed -E 's/^( *)(const char\*|ImVec2|ImVec4|jlong) ([A-Za-z]+)\[([A-Za-z]+(Count|Length))\];/\1std::vector<\2> \3InVector(\4); \2* \3 = \3InVector.data();/' "$file" > x.tmp; mv x.tmp "$file"
  done
  # The header jni.h of Android: the same interface as in the one of OpenJDK that jnigen brings, but that is under the GPL
  # (with an exception), and the small functions in it end up in the file.
  fetch 'https://android.googlesource.com/platform/libnativehelper/+/refs/tags/android-16.0.0_r1/include_jni/jni.h?format=TEXT' 476dd9a9f8f47f1ac7273a786b919001ec50179dca37445bc685d7244a9a4639 "$jars/jni.h.base64"
  # Without the one hint that Microsoft's compiler does not know, and with <stdio.h>, which the other one includes.
  { echo '#include <stdio.h>'; base64 -d < "$jars/jni.h.base64" | grep -vxF '    __attribute__((no_stack_protector))'; } > jni-headers/jni.h
  tar xzf "$git/vendor/freetype-2.13.3.tar.gz" -C ../freetype --strip-components=1
  cd ../freetype; find . -mindepth 1 -maxdepth 1 -not -name src -not -name include -exec rm -r {} +
  cd "$top/out/src"
  find . -type f | LC_ALL=C sort | while IFS= read -r file; do sums "$file"; done > ../src.sha256
  { echo "imgui-java=$commit"; git -C "$git" submodule status | sed 's/^[-+ ]*\([0-9a-f]*\) include\/\([^ ]*\).*/\2=\1/'; echo "sources=$(sums ../src.sha256 | cut -d' ' -f1)"; } > ../sources.txt
  cat ../sources.txt; exit 0
fi

cd out; [ -d src/jni ] || fail "there are no sources"
(cd src && find . -type f | LC_ALL=C sort | while IFS= read -r file; do sums "$file" | sed 's/ \*/  /'; done) | cmp -s - src.sha256 || fail "the sources are not those that were made"
rm -rf "obj-$step" "$step"; mkdir -p "$step"
# FreeType: what its docs/INSTALL.ANY lists, which is what its configure takes too. No system libraries.
freetype="base/ftsystem base/ftinit base/ftdebug base/ftbase base/ftbbox base/ftbdf base/ftbitmap base/ftcid base/ftfstype base/ftgasp base/ftglyph
  base/ftgxval base/ftmm base/ftotval base/ftpatent base/ftpfr base/ftstroke base/ftsynth base/fttype1 base/ftwinfnt autofit/autofit bdf/bdf
  bzip2/ftbzip2 cache/ftcache cff/cff cid/type1cid gzip/ftgzip lzw/ftlzw pcf/pcf pfr/pfr psaux/psaux pshinter/pshinter psnames/psnames raster/raster
  sdf/sdf sfnt/sfnt smooth/smooth svg/svg truetype/truetype type1/type1 type42/type42 winfonts/winfnt"
{ for file in $freetype; do echo "src/freetype/src/$file.c"; done; find src/jni -name '*.cpp' | LC_ALL=C sort; } > "files-$step.txt"
# Only what Java calls is visible from outside.
exports=$(cat src/jni/imgui*.h | tr -d '\r' | sed -n 's/^JNIEXPORT .* JNICALL \(Java_[A-Za-z0-9_]*\).*/\1/p' | LC_ALL=C sort -u)
same() { # <what the finished file shows to the outside>
  [ "$(printf '%s\n' "$1" | LC_ALL=C sort -u)" = "$exports" ] || fail "the finished file does not have the functions that Java calls, or has others"
}

compile() { # <object folder> <ending of objects> <command...>: runs the command for each file, a few side by side
  objects=$1; end=$2; shift 2; mkdir -p "$objects"
  xargs -P "$jobs" -I '{}' sh -c 'file=$1; object=$2/$(echo "${file#src/}" | tr / _)$3; shift 3
    case $file in *.c) kind=$C;; *) kind=$CXX;; esac
    "$@" $kind $OUT"$object" "$file" >"$object.log" 2>&1 || { tail -30 "$object.log"; exit 255; }' sh '{}' "$objects" "$end" "$@" < "files-$step.txt" || fail "the compiler failed"
}
jni="-DJNI_VERSION_1_8=0x00010008 -Isrc/jni -Isrc/jni/jni-headers -Isrc/freetype/include"
case $step in
  linux)
    zig=$agent/tools/zig-0.16.0
    if [ ! -x "$zig/zig" ]; then
      fetch https://ziglang.org/download/0.16.0/zig-x86_64-linux-0.16.0.tar.xz 70e49664a74374b48b51e6f3fdfbf437f6395d42509050588bd49abe52ba3d00 "$agent/tmp/zig.tar.xz"
      rm -rf "$zig"; mkdir -p "$zig"; tar xJf "$agent/tmp/zig.tar.xz" -C "$zig" --strip-components=1; rm "$agent/tmp/zig.tar.xz"
    fi
    export ZIG_GLOBAL_CACHE_DIR="$agent/tmp/zig-cache" ZIG_LOCAL_CACHE_DIR="$agent/tmp/zig-cache"
    # glibc 2.17 is what Java 25 itself needs. The C++ library is LLVM's and goes into the file.
    export C="-xc -DFT2_BUILD_LIBRARY" CXX="-xc++ -std=c++17 $jni" OUT=-o
    flags="-target x86_64-linux-gnu.2.17"
    compile obj-linux .o "$zig/zig" c++ $flags -c -O2 -fPIC -fno-sanitize=undefined -ffunction-sections -fdata-sections -fvisibility-inlines-hidden $jni
    { echo '{ global:'; for one in $exports; do echo "$one;"; done; echo 'local: *; };'; } > linux.map
    "$zig/zig" c++ $flags -shared -s -Wl,--gc-sections -Wl,--version-script=linux.map -Wl,-soname,lib$name.so -o linux/lib$name.so obj-linux/*.o || fail "the linker failed"
    same "$(readelf --dyn-syms -W linux/lib$name.so | awk '$7 ~ /^[0-9]+$/ && $7 > 0 { print $8 }')"
    needs=$(readelf -d linux/lib$name.so | sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p' | grep -vE '^(libc|libm|libdl|libpthread|ld-linux-x86-64)\.so' || :)
    [ -z "$needs" ] || fail "it needs $needs"
    glibc=$(readelf -V linux/lib$name.so | grep -oE 'GLIBC_[0-9.]+' | sort -uV | tail -1)
    [ "$(printf '%s\n' GLIBC_2.17 "$glibc" | sort -V | tail -1)" = GLIBC_2.17 ] || fail "it needs $glibc"
    tool="zig $("$zig/zig" version)"; needs="glibc 2.17";;
  macos)
    for arch in arm64 x86_64; do
      export C="-xc -DFT2_BUILD_LIBRARY" CXX="-xc++ -std=c++17 -stdlib=libc++" OUT=-o
      # Java 25 itself needs macOS 11.
      compile obj-macos/$arch .o clang -arch $arch -mmacosx-version-min=11.0 -c -O2 -fPIC -fvisibility-inlines-hidden $jni
      for one in $exports; do echo "_$one"; done > macos.map
      clang++ -arch $arch -mmacosx-version-min=11.0 -stdlib=libc++ -dynamiclib -Wl,-dead_strip -Wl,-x -Wl,-exported_symbols_list,macos.map -install_name @rpath/lib$name.dylib -o obj-macos/$arch.dylib obj-macos/$arch/*.o || fail "the linker failed"
    done
    lipo -create -output macos/lib$name.dylib obj-macos/arm64.dylib obj-macos/x86_64.dylib
    codesign --force --sign - --identifier $name macos/lib$name.dylib
    for arch in arm64 x86_64; do same "$(nm -gUj -arch $arch macos/lib$name.dylib | sed -n 's/^_//p')"; done
    if otool -L macos/lib$name.dylib | grep -E '^[[:space:]]' | grep -vE '@rpath/lib'$name'|/usr/lib/(libc\+\+\.1|libSystem\.B)\.dylib'; then fail "it needs more than macOS"; fi
    needs="macOS 11"
    tool=$(clang --version | head -1);;
  windows)
    # The folders by hand: Microsoft's own scripts for this start PowerShell.
    vc=$(ls -d "/c/Program Files/Microsoft Visual Studio/18/Community/VC/Tools/MSVC"/*/ | tail -1); vc=${vc%/}
    kit="/c/Program Files (x86)/Windows Kits/10"; sdk=$(ls "$kit/Include" | grep '^10\.' | sort -V | tail -1)
    export MSYS2_ARG_CONV_EXCL="*" MSYS2_ENV_CONV_EXCL="*"
    w() { cygpath -w "$1"; }
    export INCLUDE="$(w "$vc/include");$(w "$kit/Include/$sdk/ucrt");$(w "$kit/Include/$sdk/um");$(w "$kit/Include/$sdk/shared")"
    export LIB="$(w "$vc/lib/x64");$(w "$kit/Lib/$sdk/ucrt/x64");$(w "$kit/Lib/$sdk/um/x64")"
    export PATH="$vc/bin/Hostx64/x64:$PATH"
    # /MT: the C runtime goes into the file. The official file leaves the windows of input methods alone, so this one does too.
    export C="-TC -DFT2_BUILD_LIBRARY" CXX="-TP -std:c++17 -EHsc -Zc:__cplusplus $jni" OUT=-Fo
    compile obj-windows .obj cl -nologo -c -O2 -MT -utf-8 -Gy -Gw -Brepro -bigobj "-d1trimfile:$(w "$PWD")\\" -D_CRT_SECURE_NO_WARNINGS -DIMGUI_DISABLE_WIN32_DEFAULT_IME_FUNCTIONS $jni
    ls obj-windows/*.obj > windows.rsp
    "$vc/bin/Hostx64/x64/link.exe" -nologo -DLL -Brepro -OPT:REF -OPT:ICF -OUT:windows/$name.dll -IMPLIB:obj-windows/$name.lib @windows.rsp user32.lib shell32.lib > link.log || { cat link.log; fail "the linker failed"; }
    same "$(dumpbin -nologo -exports windows/$name.dll | tr -d '\r' | awk 'NF >= 4 && $1 ~ /^[0-9]+$/ && $3 ~ /^[0-9A-F]+$/ { print $4 }')"
    needs=$(dumpbin -nologo -dependents windows/$name.dll | tr -d '\r' | sed -n 's/^ *\([A-Za-z0-9_-]*\.dll\)$/\1/p' | grep -viE '^(user32|shell32|kernel32)\.dll$' || :)
    [ -z "$needs" ] || fail "it needs $needs"
    needs="Windows 10"
    tool="$(cl 2>&1 | head -1 | tr -d '\r'), Windows SDK $sdk";;
  *) fail "unknown step";;
esac
file=$(ls "$step"/*)
{ echo "tool=$tool"; echo "sources=$(sums src.sha256 | cut -d' ' -f1)"; echo "file=${file#*/}"; echo "size=$(wc -c < "$file" | tr -d ' ')"; echo "sha256=$(sums "$file" | cut -d' ' -f1)"; echo "functions=$(echo "$exports" | grep -c .)"; echo "needs=$needs"; } | tee "$step/build.txt"
