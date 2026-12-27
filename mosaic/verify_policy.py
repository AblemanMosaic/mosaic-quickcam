"""Check one QuickCam Calima policy across Tessera, native, WASM, Hosted and Android core.

All compiler and Java invocations are external development steps, not MosaiCOS Build.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import sys

from HostedPolicy import HostedPolicy, PolicyHalt


CASES = [
    {"input": [1, value, 0], "halt": 0, "output": [expected]}
    for value, expected in [(0, 6), (3, 6), (6, 6), (10, 10), (20, 20), (30, 30), (255, 6)]
] + [
    {"input": [2, value, 0], "halt": 0, "output": [expected]}
    for value, expected in [(0, 10), (3, 10), (6, 10), (10, 20), (20, 30), (30, 6), (255, 10)]
] + [
    {"input": [3, granted, prompted], "halt": 0, "output": [expected]}
    for granted, prompted, expected in [(0, 0, 1), (0, 1, 3), (1, 0, 2), (1, 1, 2), (2, 255, 2), (0, 2, 3)]
] + [
    {"input": [4, count, 0], "halt": 0, "output": list(range(count))}
    for count in (6, 10, 20, 30)
] + [
    {"input": [5, value, 0], "halt": 0, "output": [expected]}
    for value, expected in [(0, 1), (1, 2), (2, 3), (3, 4), (4, 0), (255, 0)]
] + [
    {"input": [6, value, 0], "halt": 0, "output": [expected]}
    for value, expected in [(0, 2), (1, 1), (2, 2), (3, 3), (4, 4), (255, 2)]
] + [
    {"input": [7, value, 0], "halt": 0, "output": [expected]}
    for value, expected in [(0, 3), (3, 3), (6, 3), (7, 7), (10, 10), (20, 20), (30, 30), (255, 3)]
] + [
    {"input": [8, count, 0], "halt": 0, "output": list(range(count))}
    for count in (3, 7, 10, 20, 30)
] + [
    {"input": [4, value, 0], "halt": 13, "output": []}
    for value in (0, 9, 31)
] + [
    {"input": [8, value, 0], "halt": 13, "output": []}
    for value in (0, 6, 31)
] + [
    {"input": [operation, 0, 0], "halt": 13, "output": []}
    for operation in (0, 9)
] + [
    {"input": [1, 3], "halt": 13, "output": []},
    {"input": [1, 3, 0, 0], "halt": 2, "output": []},
]


def run(argv: list[str], *, input_bytes: bytes | None = None) -> subprocess.CompletedProcess:
    return subprocess.run(argv, input=input_bytes, capture_output=True, check=False, timeout=30)


def require_ok(result: subprocess.CompletedProcess, step: str) -> bytes:
    if result.returncode:
        raise AssertionError(f"{step} failed ({result.returncode}): {result.stderr.decode(errors='replace')}")
    return result.stdout


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compiler-root", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    args = parser.parse_args()
    compiler_root = args.compiler_root.resolve(strict=True)
    output_dir = args.output_dir.resolve()
    output_dir.mkdir(parents=True, exist_ok=True)
    root = Path(__file__).resolve().parents[1]
    calima = root / "mosaic/quickcam_policy.calima"
    hlir = root / "mosaic/quickcam_policy.hlir"
    native = output_dir / "quickcam_policy.exe"
    wasm = output_dir / "quickcam_policy.wasm"
    cases_path = output_dir / "policy-cases.json"
    compiler_exe = compiler_root / "build/mosaic-compiler.exe"

    generated = require_ok(run([
        "node", str(compiler_root / "calima/calima.mjs"), "compile", str(calima),
        "--fuel", "1000",
    ]), "Calima lowering")
    source = hlir.read_bytes()
    if generated != source:
        raise AssertionError("Committed Tessera differs from the Calima source")

    native.write_bytes(require_ok(run([str(compiler_exe)], input_bytes=source), "native compile"))
    wasm.write_bytes(require_ok(run([str(compiler_exe)], input_bytes=b"(target wasm)\n" + source), "WASM compile"))
    cases_path.write_text(json.dumps(CASES, indent=2) + "\n", encoding="utf-8")

    hosted = HostedPolicy(native)
    java_classes = output_dir / "java-classes"
    java_classes.mkdir(exist_ok=True)
    java_base = root / "app/src/main/java/com/mosaic/quickcam/core/QuickCamPolicy.java"
    java_probe = root / "app/src/coreTest/java/com/mosaic/quickcam/core/QuickCamPolicyProbe.java"
    require_ok(run(["javac", "-d", str(java_classes), str(java_base), str(java_probe)]), "Android policy compile")

    for case in CASES:
        packet = bytes(case["input"])
        observed = run([str(native)], input_bytes=packet)
        if observed.returncode != case["halt"] or list(observed.stdout) != case["output"]:
            raise AssertionError(f"native mismatch: {case}, got {observed.returncode} {list(observed.stdout)}")
        if case["halt"]:
            try:
                if len(packet) == 3:
                    hosted.invoke(*packet)
            except PolicyHalt as error:
                if error.code != case["halt"]:
                    raise
            else:
                if len(packet) == 3:
                    raise AssertionError(f"Hosted did not report halt: {case}")
            continue
        if list(hosted.invoke(*packet)) != case["output"]:
            raise AssertionError(f"Hosted mismatch: {case}")
        java = require_ok(run([
            "java", "-cp", str(java_classes), "com.mosaic.quickcam.core.QuickCamPolicyProbe",
            *map(str, case["input"]),
        ]), "Android policy probe")
        if json.loads(java) != case["output"]:
            raise AssertionError(f"Android policy mismatch: {case}, got {java!r}")

    require_ok(run([
        "node", str(root / "mosaic/verify_wasm.cjs"), str(compiler_root), str(hlir),
        str(wasm), str(cases_path),
    ]), "WASM check")
    summary = {
        "standing": "EXTERNAL_LOCAL_CANDIDATE",
        "case_count": len(CASES),
        "calima_sha256": hashlib.sha256(calima.read_bytes()).hexdigest(),
        "tessera_sha256": hashlib.sha256(source).hexdigest(),
        "compiler_sha256": hashlib.sha256(compiler_exe.read_bytes()).hexdigest(),
        "native_sha256": hashlib.sha256(native.read_bytes()).hexdigest(),
        "wasm_sha256": hashlib.sha256(wasm.read_bytes()).hexdigest(),
        "native_wasm_hosted_android_core": "PASS",
        "android_apk": "NOT_PART_OF_POLICY_CHECK",
        "camera_effects": "NOT_EXERCISED",
        "authority_effect": "NONE",
    }
    (output_dir / "policy-check.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(summary, indent=2))


if __name__ == "__main__":
    main()
