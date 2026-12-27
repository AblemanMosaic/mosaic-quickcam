"""Python Hosted adapter for the Mosaic-compiled QuickCam policy executable.

This module has no camera access. A host must separately admit camera and media effects.
"""
from pathlib import Path
import subprocess


class PolicyHalt(ValueError):
    def __init__(self, code: int):
        super().__init__(f"Mosaic QuickCam policy halted with code {code}")
        self.code = code


class HostedPolicy:
    REQUEST_MICROPHONE = 1
    WITH_AUDIO = 2
    SILENT = 3

    def __init__(self, native_executable: Path):
        self.native_executable = Path(native_executable)

    def invoke(self, operation: int, value: int = 0, flag: int = 0) -> bytes:
        if any(type(part) is not int or not 0 <= part <= 255 for part in (operation, value, flag)):
            raise ValueError("Policy input must be three bytes")
        result = subprocess.run(
            [str(self.native_executable)], input=bytes((operation, value, flag)),
            capture_output=True, check=False, timeout=5,
        )
        if result.returncode:
            raise PolicyHalt(result.returncode)
        return result.stdout

    def normalize_burst(self, requested: int) -> int:
        return self.invoke(1, requested)[0]

    def next_burst(self, current: int) -> int:
        return self.invoke(2, current)[0]

    def video_start(self, microphone_granted: bool, already_prompted: bool) -> int:
        return self.invoke(3, int(microphone_granted), int(already_prompted))[0]

    def burst_schedule(self, count: int) -> tuple[int, ...]:
        return tuple(self.invoke(4, count))
