"""讀取 sony-head-tracker 的 JSON 串流，換算成「往右看 / 往上看」的角度。

不直接使用串流裡的 yprDegrees：它的預設軸對應是鏡射（行列式 -1），單軸動作正確，
但斜看時會失真（實際 45°/30° 會讀成 49.1°/20.7°）。這裡改用四元數計算鼻尖方向。
"""
from __future__ import annotations

import json
import math
import socket
import threading
import time
from dataclasses import dataclass
from pathlib import Path

Quat = tuple[float, float, float, float]
Vec = tuple[float, float, float]


def conj(q: Quat) -> Quat:
    return q[0], -q[1], -q[2], -q[3]


def mul(a: Quat, b: Quat) -> Quat:
    aw, ax, ay, az = a
    bw, bx, by, bz = b
    return (aw * bw - ax * bx - ay * by - az * bz, aw * bx + ax * bw + ay * bz - az * by,
            aw * by - ax * bz + ay * bw + az * bx, aw * bz + ax * by - ay * bx + az * bw)


def rotate(q: Quat, v: Vec) -> Vec:
    return mul(mul(q, (0.0, *v)), conj(q))[1:]


def dot(a: Vec, b: Vec) -> float:
    return sum(x * y for x, y in zip(a, b))


def cross(a: Vec, b: Vec) -> Vec:
    return a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]


def unit(v: Vec) -> Vec:
    n = math.sqrt(dot(v, v))
    if n < 1e-9:
        raise ValueError("向量長度為零")
    return v[0] / n, v[1] / n, v[2] / n


def rotvec(q: Quat) -> Vec:
    """旋轉向量（度）。"""
    if q[0] < 0:
        q = (-q[0], -q[1], -q[2], -q[3])
    s = math.sqrt(q[1] ** 2 + q[2] ** 2 + q[3] ** 2)
    if s < 1e-12:
        return 0.0, 0.0, 0.0
    k = math.degrees(2 * math.atan2(s, q[0])) / s
    return q[1] * k, q[2] * k, q[3] * k


@dataclass(frozen=True)
class Axes:
    """追蹤器座標裡的 右 / 上 方向，以及四元數是否要取共軛。"""
    right: Vec = (0.0, -1.0, 0.0)
    up: Vec = (0.0, 0.0, -1.0)
    invert: bool = True  # sony-head-tracker 預設軸對應（YXZ, 反轉 XZ）

    def look(self, q: Quat, q0: Quat) -> tuple[float, float]:
        """相對於 q0 的 (往右, 往上) 角度。"""
        if self.invert:
            q, q0 = conj(q), conj(q0)
        fwd = cross(self.up, self.right)
        v = rotate(mul(conj(q0), q), fwd)
        r, u, f = dot(v, self.right), dot(v, self.up), dot(v, fwd)
        return math.degrees(math.atan2(r, f)), math.degrees(math.atan2(u, math.hypot(r, f)))

    @staticmethod
    def from_gestures(turn_right: Vec, look_up: Vec, tilt_right: Vec) -> "Axes":
        """三個動作的旋轉向量（右轉、抬頭、右耳靠肩）推出座標系與左右手性。"""
        for name, v in (("右轉", turn_right), ("抬頭", look_up), ("右傾", tilt_right)):
            if math.sqrt(dot(v, v)) < 10:
                raise ValueError(f"「{name}」的幅度太小（要大於 10°）")
        down, r = unit(turn_right), unit(look_up)
        if abs(dot(down, r)) > 0.6:
            raise ValueError("「右轉」和「抬頭」的方向太接近，請重做")
        r = unit(tuple(a - dot(r, down) * b for a, b in zip(r, down)))
        up = tuple(-x for x in down)
        side = dot(unit(tilt_right), cross(up, r))
        if abs(side) < 0.5:
            raise ValueError("「右傾」混入太多轉頭或點頭，請重做")
        if side > 0:
            return Axes(r, up, False)
        # 鏡射座標：取共軛後所有旋轉向量反向。
        return Axes(tuple(-x for x in r), down, True)

    def save(self, path: Path) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(self.__dict__), "utf-8")

    @staticmethod
    def load(path: Path) -> "Axes":
        d = json.loads(path.read_text("utf-8"))
        return Axes(tuple(d["right"]), tuple(d["up"]), bool(d["invert"]))


@dataclass(frozen=True)
class Sample:
    q: Quat
    gyro: float | None  # 角速度大小 rad/s
    reset: int
    at: float
    device: str | None = None

    @staticmethod
    def parse(data: bytes, at: float) -> "Sample | None":
        try:
            d = json.loads(data)
            q = tuple(float(x) for x in d["quaternion"])
            n = math.sqrt(sum(x * x for x in q))
            if len(q) != 4 or not math.isfinite(n) or not 0.9 < n < 1.1:
                return None
            g = d.get("gyroscope")
            gyro = math.sqrt(sum(float(x) ** 2 for x in g)) if g else None
            return Sample(tuple(x / n for x in q), gyro, int(d.get("resetCounter", 0)), at, d.get("device"))
        except (ValueError, KeyError, TypeError, AttributeError):
            return None


class HeadTracker:
    def __init__(self, port: int = 4243):
        self._sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            self._sock.bind(("127.0.0.1", port))
        except OSError as e:
            self._sock.close()
            raise OSError(f"無法使用 UDP {port}，可能有別的程式正在接收頭部資料（{e}）") from e
        self._sock.settimeout(0.25)
        self.latest: Sample | None = None
        self.count = 0
        self._stop = threading.Event()
        self._thread = threading.Thread(target=self._run, daemon=True)
        self._thread.start()

    def _run(self) -> None:
        while not self._stop.is_set():
            try:
                data = self._sock.recv(4096)
            except TimeoutError:
                continue
            except OSError:
                if self._stop.wait(0.05):
                    return
                continue
            if s := Sample.parse(data, time.monotonic()):
                self.latest = s
                self.count += 1

    def fresh(self, max_age: float = 0.2) -> Sample | None:
        s = self.latest
        return s if s and time.monotonic() - s.at <= max_age else None

    def close(self) -> None:
        self._stop.set()
        self._thread.join(0.6)
        self._sock.close()
