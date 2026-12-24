#!/usr/bin/env python3
"""Verify the immutable romanvht/ByeByeDPI source and JNI migration boundary."""
from pathlib import Path
import subprocess
import sys

EXPECTED_UPSTREAM = "0815998d9ed00b9a4e44fde3642a7110b166d8fe"
EXPECTED_NATIVE = "ba532298de7b28cfe854aea83d061369d13ca290"


def git(root: Path, *args: str) -> str:
    return subprocess.check_output(
        ["git", "-C", str(root), *args], text=True, stderr=subprocess.STDOUT
    ).strip()


def require(condition: bool, message: str) -> None:
    if not condition:
        raise SystemExit(message)


def main() -> None:
    if len(sys.argv) != 4:
        raise SystemExit("usage: verify-byebyedpi-upstream.py <repo> <upstream-sha> <native-sha>")
    root = Path(sys.argv[1]).resolve()
    upstream_ref, native_ref = sys.argv[2:]
    require(upstream_ref == EXPECTED_UPSTREAM, "Unexpected ByeByeDPI source pin")
    require(native_ref == EXPECTED_NATIVE, "Unexpected ByeDPI native pin")
    require(git(root, "rev-parse", "HEAD") == EXPECTED_UPSTREAM, "ByeByeDPI checkout SHA mismatch")
    native = root / "app/src/main/cpp/byedpi"
    require(git(native, "rev-parse", "HEAD") == EXPECTED_NATIVE, "ByeDPI submodule SHA mismatch")

    proxy = (root / "app/src/main/java/io/github/romanvht/byedpi/core/ByeDpiProxy.kt").read_text()
    jni = (root / "app/src/main/cpp/byedpi-jni.c").read_text()
    cmake = (root / "app/src/main/cpp/CMakeLists.txt").read_text()
    require("fun startProxy(args: Array<String>)" in proxy, "Unexpected upstream proxy start API")
    require("fun stopProxy()" in proxy, "Unexpected upstream proxy stop API")
    require("Java_io_github_romanvht_byedpi_core_ByeDpiProxy_jniStartProxy" in jni,
            "Upstream JNI start symbol mismatch")
    require("Java_io_github_romanvht_byedpi_core_ByeDpiProxy_jniStopProxy" in jni,
            "Upstream JNI stop symbol mismatch")
    require("byedpi-jni.c" in cmake and "byedpi/*.c" in cmake,
            "Upstream native build inputs changed")
    print(f"ByeByeDPI source verified: {EXPECTED_UPSTREAM}")
    print(f"ByeDPI native submodule verified: {EXPECTED_NATIVE}")
    print("JNI boundary verified: startProxy(Array<String>) / stopProxy()")
    print("VPN service is intentionally not imported by the KSZ worker adapter.")


if __name__ == "__main__":
    main()
