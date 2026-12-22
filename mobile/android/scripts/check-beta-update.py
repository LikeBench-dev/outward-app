"""Destructive ONLY to the named, dedicated Outward_API35 emulator package.

Checks genuine A6 -> beta install -r, retained Keystore/data, bad inputs,
signature rejection and downgrade rejection. Never exports profile contents.
"""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import subprocess


def main():
    root = Path(__file__).resolve().parents[3]
    tools = root / ".tools/android"
    output = root / "installer-output/android/a7-baseline"
    output.mkdir(parents=True, exist_ok=True)
    runtime = tools / "beta-update"
    runtime.mkdir(parents=True, exist_ok=True)
    result_file = runtime / "result.json"
    result_file.write_text(json.dumps({"passed": False}), encoding="utf-8")
    adb = tools / "sdk/platform-tools/adb.exe"
    signer = tools / "sdk/build-tools/35.0.0/apksigner.bat"
    baseline = output / "A6-original-debug.apk"
    candidate = root / "mobile/android/app/build/outputs/apk/beta/app-beta.apk"
    tests = root / "mobile/android/app/build/outputs/apk/androidTest/beta/app-beta-androidTest.apk"
    env = os.environ.copy()
    env.setdefault("JAVA_HOME", str(tools / "jdk-21.0.13+9"))
    config = json.loads((tools / "beta-signing/signing.json").read_text(encoding="utf-8-sig"))
    if config["purpose"] != "LOCAL_VALIDATION_ONLY_NOT_PUBLIC_RELEASE":
        raise RuntimeError("Expected local test signer")
    env.update(A7_STORE_PASSWORD=config["storePassword"], A7_KEY_PASSWORD=config["keyPassword"])
    log = []

    def run(command, *, check=True, timeout=90):
        proc = subprocess.run([str(x) for x in command], capture_output=True, text=True,
                              encoding="utf-8", errors="replace", env=env, timeout=timeout,
                              creationflags=subprocess.CREATE_NO_WINDOW)
        response = proc.stdout + proc.stderr
        if check and proc.returncode:
            raise RuntimeError(response)
        return proc.returncode, response

    def android(*args, **kwargs):
        return run([adb, "-s", "emulator-5554", *args], **kwargs)

    if android("emu", "avd", "name")[1].splitlines()[0].strip() != "Outward_API35":
        raise RuntimeError("Refusing package resets outside the dedicated Outward_API35 AVD")
    android("uninstall", "app.outward.android.test", check=False)
    original_sha = hashlib.sha256(baseline.read_bytes()).hexdigest()
    if original_sha != "35b29f51e5ae28087c7bbb2030207147ade3a0d4af8ce0c3aab09ffc001eb001":
        raise RuntimeError("A6 baseline is not the preserved, verified APK")
    signed_baseline = output / "A6-local-test-signed.apk"
    run([signer, "sign", "--ks", config["storeFile"], "--ks-key-alias", config["keyAlias"],
         "--ks-pass", "env:A7_STORE_PASSWORD", "--key-pass", "env:A7_KEY_PASSWORD",
         "--out", signed_baseline, baseline])
    wrong_signer = output / "beta-wrong-signer.apk"
    env["A7_DEBUG_PASSWORD"] = "android"
    run([signer, "sign", "--ks", tools / "debug.keystore", "--ks-key-alias", "androiddebugkey",
         "--ks-pass", "env:A7_DEBUG_PASSWORD", "--key-pass", "env:A7_DEBUG_PASSWORD",
         "--out", wrong_signer, candidate])
    for apk in (signed_baseline, candidate, tests):
        run([signer, "verify", "--verbose", apk])

    candidate_code = str(json.loads((candidate.parent / "output-metadata.json").read_text())["elements"][0]["versionCode"])
    def instrument(mode, scenario, version=None):
        _, text = android("shell", "am", "instrument", "-w", "-r", "-e", "class",
                          "app.outward.android.UpgradeFixtureTest", "-e", "mode", mode,
                          "-e", "scenario", scenario, "-e", "expectedVersion", version or candidate_code,
                          "app.outward.android.test/androidx.test.runner.AndroidJUnitRunner")
        log.append(text)
        (runtime / "instrumentation.log").write_text("\n".join(log), encoding="utf-8")
        if "OK (1 test)" not in text:
            raise RuntimeError(text)

    outcomes = []
    for scenario in ("valid", "legacy", "tampered", "future", "missing-key"):
        android("uninstall", "app.outward.android", check=False)
        android("install", str(signed_baseline))
        android("install", "-r", "-t", str(tests))
        instrument("seed", scenario)
        if scenario == "valid":
            code, text = android("install", "-r", str(wrong_signer), check=False)
            if code == 0 or "INSTALL_FAILED_UPDATE_INCOMPATIBLE" not in text:
                raise RuntimeError("Wrong certificate was not rejected: " + text)
            instrument("verify", scenario, "1")
        android("install", "-r", str(candidate))
        instrument("verify", scenario)
        if scenario == "valid":
            code, text = android("install", "-r", str(signed_baseline), check=False)
            if code == 0 or "INSTALL_FAILED_VERSION_DOWNGRADE" not in text:
                raise RuntimeError("Downgrade was not rejected: " + text)
            instrument("verify", scenario)
        outcomes.append(scenario)
        print(f"PASS A6 -> beta: {scenario}", flush=True)
    # Leave a clean candidate, rather than the intentionally unreadable fixture.
    android("uninstall", "app.outward.android")
    android("install", str(candidate))
    _, text = android("shell", "am", "instrument", "-w", "-r", "-e", "class",
                      "app.outward.android.BetaPackageTest",
                      "app.outward.android.test/androidx.test.runner.AndroidJUnitRunner")
    log.append(text)
    (runtime / "instrumentation.log").write_text("\n".join(log), encoding="utf-8")
    if "OK (1 test)" not in text:
        raise RuntimeError(text)
    result_file.write_text(json.dumps(dict(passed=True, scenarios=outcomes,
        wrong_signature_rejected=True, downgrade_rejected=True, package_security=True,
        original_a6_sha256=original_sha, candidate_sha256=hashlib.sha256(candidate.read_bytes()).hexdigest()), indent=2), encoding="utf-8")
    print("PASS beta package policy, incompatible signer and downgrade rejection", flush=True)


if __name__ == "__main__":
    main()
