"""Local APK inspection, without loading signing passwords or unpacking secrets."""
from __future__ import annotations
import hashlib
import json
import os
from pathlib import Path
import struct
import subprocess
import zipfile


def main():
    root = Path(__file__).resolve().parents[3]
    tools = root / ".tools/android"
    apk = root / "mobile/android/app/build/outputs/apk/beta/app-beta.apk"
    out = tools / "beta-package"
    out.mkdir(parents=True, exist_ok=True)
    env = os.environ.copy()
    env.setdefault("JAVA_HOME", str(tools / "jdk-21.0.13+9"))
    sdk = Path(env.get("ANDROID_HOME", tools / "sdk")) / "build-tools/35.0.0"
    suffix = ".bat" if os.name == "nt" else ""
    def run(tool, *args):
        result = subprocess.run([str(sdk / tool), *map(str, args)], capture_output=True,
                                text=True, env=env, check=True)
        return result.stdout
    signature = run("apksigner" + suffix, "verify", "--verbose", "--print-certs", apk)
    (out / "signature.txt").write_text(signature, encoding="utf-8")
    if "Verified using v2 scheme (APK Signature Scheme v2): true" not in signature:
        raise RuntimeError("APK lacks verified v2 signature")
    zipalign = run("zipalign.exe" if os.name == "nt" else "zipalign", "-c", "-P", "16", "-v", "4", apk)
    (out / "zipalign.txt").write_text(zipalign, encoding="utf-8")
    libraries = []
    with zipfile.ZipFile(apk) as archive:
        forbidden = [n for n in archive.namelist() if n.endswith((".keystore", ".p12", ".jks")) or n.endswith("signing.json")]
        if forbidden:
            raise RuntimeError("Signing material in APK")
        for name in archive.namelist():
            if not name.endswith(".so"):
                continue
            data = archive.read(name)
            if data[:6] != b"\x7fELF\x02\x01":
                raise RuntimeError("Expected little-endian ELF64: " + name)
            phoff = struct.unpack_from("<Q", data, 32)[0]
            entsize, count = struct.unpack_from("<HH", data, 54)
            loads = [struct.unpack_from("<IIQQQQQQ", data, phoff + i * entsize) for i in range(count)]
            loads = [p for p in loads if p[0] == 1]
            if not loads or any(p[7] < 16384 or p[2] % 16384 != p[3] % 16384 for p in loads):
                raise RuntimeError("ELF load segments are not 16 KiB aligned: " + name)
            libraries.append(dict(name=name, load_alignments=[p[7] for p in loads],
                                  sha256=hashlib.sha256(data).hexdigest(), compressed=archive.getinfo(name).compress_type != 0))
    abis = sorted({item["name"].split("/")[1] for item in libraries})
    if abis != ["arm64-v8a", "x86_64"]:
        raise RuntimeError("Unexpected ABI set: " + str(abis))
    result = dict(passed=True, apk_sha256=hashlib.sha256(apk.read_bytes()).hexdigest(),
                  apk_bytes=apk.stat().st_size, abis=abis, native_libraries=libraries,
                  signature_verified=True, zipalign_16k=True, elf_16k=True,
                  runtime_16k_tested=False, distribution="LOCAL_TEST_ONLY")
    (out / "result.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
    print(f"PASS beta signature, ZIP/ELF alignment and ABI checks: {len(libraries)} libraries; 16 KiB runtime remains untested")


if __name__ == "__main__":
    main()
