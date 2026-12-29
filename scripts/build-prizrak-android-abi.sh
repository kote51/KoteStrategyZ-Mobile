#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD_DIR="${PRIZRAK_BUILD_DIR:-${TMPDIR:-/tmp}/ksz-prizrak-android-abi}"
CORE_REF="38cb06d3a5ee8205f00d638e7387525636ba0007"
NDK_VERSION="26.1.10909125"
SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
NDK="${ANDROID_NDK_HOME:-${SDK_ROOT}/ndk/${NDK_VERSION}}"

if [[ -z "$SDK_ROOT" || ! -d "$NDK" ]]; then
  echo "Android SDK/NDK not found (expected NDK $NDK_VERSION)" >&2
  exit 1
fi

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR"
git clone --filter=blob:none https://github.com/legiz-ru/Prizrak-Core.git "$BUILD_DIR/upstream"
git -C "$BUILD_DIR/upstream" checkout --detach "$CORE_REF"

for patch in 0001-tun-lifecycle.patch 0002-propagate-tun-error.patch; do
  git -C "$BUILD_DIR/upstream" apply --check "$ROOT/patches/prizrak-core/$patch"
  git -C "$BUILD_DIR/upstream" apply "$ROOT/patches/prizrak-core/$patch"
done
python3 "$ROOT/patches/prizrak-core/0003-serialize-shutdown.py" "$BUILD_DIR/upstream"
python3 "$ROOT/patches/prizrak-core/0004-verify-connected-socket-source.py" "$BUILD_DIR/upstream"
python3 "$ROOT/patches/prizrak-core/0005-connected-listenpacket.py" "$BUILD_DIR/upstream"
python3 "$ROOT/patches/prizrak-core/0006-own-android-tun-fd-on-startup-errors.py" "$BUILD_DIR/upstream"

# Exercise the connected PacketConn adapter on the host before cross-compiling.
(cd "$BUILD_DIR/upstream" && go test ./component/dialer)

cp "$ROOT/prizrak-bridge/android/runtime.go" "$BUILD_DIR/main.go"
cp "$ROOT/prizrak-bridge/android/jni_bridge.c" "$BUILD_DIR/jni_bridge.c"
# The C shim exposes the Go lifecycle ABI to the Kotlin facade; Android-only build tags keep it out of Linux tests.
cat > "$BUILD_DIR/go.mod" <<'GO_MOD'
module ksz-prizrak-android-abi

go 1.22

require github.com/metacubex/mihomo v0.0.0
replace github.com/metacubex/mihomo => ./upstream
GO_MOD

HOST_TAG="linux-x86_64"
CLANG="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin/aarch64-linux-android28-clang"
READELF="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin/llvm-readelf"
if [[ ! -x "$CLANG" || ! -x "$READELF" ]]; then
  echo "Required Android NDK arm64 tools are missing" >&2
  exit 1
fi

(
  cd "$BUILD_DIR"
  export CGO_ENABLED=1 GOOS=android GOARCH=arm64
  export CC="$CLANG"
  export CGO_CFLAGS="--target=aarch64-linux-android28"
  export CGO_LDFLAGS="--target=aarch64-linux-android28"
  go build -mod=mod -trimpath -buildmode=c-shared -o "$BUILD_DIR/libksz_prizrak.so" .
  TUN_GO_FILES="$(go list -f '{{join .GoFiles " "}}' github.com/metacubex/sing-tun)"
  if ! grep -qw 'tun_linux.go' <<<"$TUN_GO_FILES"; then
    echo "Pinned sing-tun does not select its FD-owning Linux TUN implementation for GOOS=android: $TUN_GO_FILES" >&2
    exit 1
  fi
)

ELF_HEADER="$("$READELF" -h "$BUILD_DIR/libksz_prizrak.so")"
printf '%s\n' "$ELF_HEADER"
if ! grep -Eiq 'Class:[[:space:]]+ELF64' <<<"$ELF_HEADER" ||
   ! grep -Eiq 'Machine:.*(AArch64|ARM64|EM_AARCH64)' <<<"$ELF_HEADER"; then
  echo "Prizrak shared library is not an ELF64 AArch64 binary" >&2
  exit 1
fi
echo "Prizrak-Core Android arm64 shared-library ABI probe passed (Core $CORE_REF)."
