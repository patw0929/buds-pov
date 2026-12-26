"""頭部 -> 雲台的跟隨邏輯（不含 I/O，時間由外部傳入，方便測試）。"""
from __future__ import annotations

import math
from dataclasses import dataclass

from .gimbal import FOLLOW_FAMILY, MODE_NAMES, PAN_MAX, PAN_MIN, TILT_MAX, TILT_MIN, Pose, clamp, target_frame, wrap
from .head import Axes, Sample

STILL = 0.08  # rad/s，校正時頭要穩住


@dataclass
class Settings:
    pan_gain: float = 1.0
    tilt_gain: float = 1.0
    max_speed: float = 120.0   # 度/秒
    min_cutoff: float = 1.5    # One Euro：越小越平滑、延遲越高
    beta: float = 0.08         # One Euro：越大，快速動作的延遲越低
    deadband: float = 0.3      # 度，忽略小於這個值的抖動


class OneEuro:
    def __init__(self, cutoff: float, beta: float):
        self.cutoff, self.beta, self.x, self.dx = cutoff, beta, None, 0.0

    def __call__(self, x: float, dt: float) -> float:
        if self.x is None:
            self.x = x
        elif dt > 0:
            def a(fc: float) -> float:
                return 1 / (1 + 1 / (2 * math.pi * fc * dt))
            self.dx += a(1.0) * ((x - self.x) / dt - self.dx)
            self.x += a(self.cutoff + self.beta * abs(self.dx)) * (x - self.x)
        return self.x


class Follower:
    def __init__(self, axes: Axes, settings: Settings):
        self.axes, self.cfg = axes, settings
        self.origin: Pose | None = None
        self.reason = "尚未校正，請看向前方後按 C"
        self.look = (0.0, 0.0)

    @property
    def armed(self) -> bool:
        return self.origin is not None

    def disarm(self, reason: str) -> None:
        self.origin, self.reason = None, reason

    def center(self, head: Sample | None, pose: Pose | None, now: float) -> str | None:
        """把目前的頭部方向與鏡頭方向設成共同的「正前方」。失敗時回傳原因。"""
        if head is None:
            return "沒有收到耳機資料"
        if pose is None:
            return "沒有收到雲台姿態"
        if pose.mode not in (None, FOLLOW_FAMILY):
            return f"雲台在「{MODE_NAMES.get(pose.mode, '未知')}」模式，請在相機上切到跟隨"
        if not pose.in_reach:
            return "雲台超出可控範圍，請先按 R 回中"
        if head.gyro is not None and head.gyro >= STILL:
            return "頭還在動，請保持不動"
        self.origin, self._q0, self._reset = pose, head.q, head.reset
        self._raw = self.look = (0.0, 0.0)
        self._out = (pose.yaw, pose.pitch)
        self._goal = self._out
        self._fx = OneEuro(self.cfg.min_cutoff, self.cfg.beta)
        self._fy = OneEuro(self.cfg.min_cutoff, self.cfg.beta)
        self._at, self._head_at, self._held = now, head.at, False
        self.reason = ""
        return None

    def hold(self, reason: str) -> None:
        """暫停輸出但保留校正；恢復時會從鏡頭目前的位置限速追上。"""
        self._held, self.reason = True, reason

    def update(self, head: Sample | None, pose: Pose | None, now: float):
        """回傳要送出的指令；沒有東西要送時回傳 None，並在 reason 說明。"""
        o = self.origin
        if o is None:
            return None
        if head is None or pose is None:
            self.hold("耳機資料中斷" if head is None else "雲台姿態中斷")
            return None
        if head.reset != self._reset:
            self.disarm("耳機重設了參考座標，請重新校正（C）")
            return None
        if pose.mode not in (None, FOLLOW_FAMILY):
            self.disarm(f"雲台切到「{MODE_NAMES.get(pose.mode, '未知')}」，已停止")
            return None
        if self._held:
            self._out, self._held, self.reason = (pose.yaw, pose.pitch), False, ""
            self._goal = (math.inf, math.inf)
            self._at = now - 0.05
        if head.at > self._head_at:
            r, u = self.axes.look(head.q, self._q0)
            r = self._raw[0] + wrap(r - self._raw[0])  # 跨過 ±180° 時保持連續
            self._raw = (r, u)
            dt = min(head.at - self._head_at, 0.2)
            self.look = self._fx(r, dt), self._fy(u, dt)
            self._head_at = head.at
        want = (clamp(o.yaw + self.look[0] * self.cfg.pan_gain, PAN_MIN, PAN_MAX),
                clamp(o.pitch + self.look[1] * self.cfg.tilt_gain, TILT_MIN, TILT_MAX))
        if max(abs(a - b) for a, b in zip(want, self._goal)) >= self.cfg.deadband:
            self._goal = want
        dt = clamp(now - self._at, 0.0, 0.1)
        self._at = now
        dx, dy = self._goal[0] - self._out[0], self._goal[1] - self._out[1]
        dist, step = math.hypot(dx, dy), self.cfg.max_speed * dt
        k = 1.0 if dist <= step else step / dist
        self._out = self._out[0] + dx * k, self._out[1] + dy * k
        frame = target_frame(o, pose, *self._out)
        if frame is None:
            self.disarm("目標超出安全範圍，已停止。請重新校正（C）")
        return frame

    @property
    def target(self) -> tuple[float, float]:
        return self._out
