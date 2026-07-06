# libffmpeg.so

This is a **statically linked ffmpeg 7.0.2 CLI binary** (not a JNI library),
cross-compiled for Android with the NDK and executed by `AudioFixer` from
`nativeLibraryDir` (the only app-writable-adjacent location Android allows
`exec()` from).

Why a custom build:

- ffmpeg-kit was retired in 2025 and its Maven binaries were removed.
- glibc-based static builds (e.g. johnvansickle) die with SIGSYS (exit code
  159) inside an app process: Android's seccomp filter only allows bionic's
  syscall set. This binary is built against **bionic**, so it runs fine.

Rebuild recipe (NDK r27, ffmpeg 7.0.2 source):

```sh
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64

# bionic requires the PT_TLS segment to be 64-byte aligned on arm64;
# clang < API 29 defaults to emulated TLS, so force one real TLS symbol:
cat > tlspad.c <<'EOF'
__attribute__((used, aligned(64))) __thread char __sd_tls_pad[64];
EOF
$TC/bin/aarch64-linux-android26-clang -fno-emulated-tls -c tlspad.c -o /tmp/tlspad.o

./configure \
  --target-os=android --arch=aarch64 --cpu=armv8-a --enable-cross-compile \
  --cc=$TC/bin/aarch64-linux-android26-clang \
  --cxx=$TC/bin/aarch64-linux-android26-clang++ \
  --ar=$TC/bin/llvm-ar --nm=$TC/bin/llvm-nm \
  --ranlib=$TC/bin/llvm-ranlib --strip=$TC/bin/llvm-strip \
  --disable-shared --enable-static \
  --extra-ldflags="-static /tmp/tlspad.o" \
  --disable-doc --disable-ffplay --disable-ffprobe --disable-avdevice \
  --disable-postproc --disable-debug --disable-symver --disable-vulkan
make -j$(nproc) ffmpeg
cp ffmpeg app/src/main/jniLibs/arm64-v8a/libffmpeg.so
```

`packaging { jniLibs.useLegacyPackaging = true }` in `app/build.gradle.kts`
makes Android extract it to `nativeLibraryDir` at install time.
