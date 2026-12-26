"""雲台姿態解碼、可動範圍與目標角度編碼。"""
# 移植並改寫自 OpenCine / OpenPocketCine（Copyright 2026 Erik Sutton and OpenPocketCine contributors，Apache-2.0），見 NOTICE。
from __future__ import annotations

import struct
from dataclasses import dataclass

from . import duml

# OpenPocketCine 實測的可動範圍（度）。水平 0 = 正前方，正向經過自拍面到 +225。
PAN_MIN, PAN_MAX, TILT_MIN, TILT_MAX = -48.0, 225.0, -44.0, 70.0
GAP_MID = (PAN_MAX + PAN_MIN - 360) / 2
FOLLOW_FAMILY = 2
MODE_NAMES = {0: "方向鎖定", 1: "FPV", 2: "跟隨"}


def clamp(v: float, lo: float, hi: float) -> float:
    return min(max(v, lo), hi)


def wrap(deg: float) -> float:
    d = (deg + 180) % 360 - 180
    return 180.0 if d == -180 else d


@dataclass(frozen=True)
class Pose:
    yaw: float      # 展開到 PAN_MIN…PAN_MAX 的水平角
    pitch: float    # 往上看為正
    native: float   # 0x04/0x14 使用的 pitch 座標（水平時約 180°）
    compact: bool   # 49 位元組格式：native 必須連續，不能折回 ±180
    mode: int | None

    @staticmethod
    def parse(p: bytes) -> "Pose | None":
        if len(p) not in (49, 50):
            return None
        native, = struct.unpack_from("<h", p, 0)
        yaw, = struct.unpack_from("<h", p, 4)
        pitch, = struct.unpack_from("<h", p, 20)
        y = yaw / 10
        compact = len(p) == 49
        return Pose(y + 360 if y < GAP_MID else y, -pitch / 10, native / 10, compact,
                    None if compact else p[6] >> 6)

    @property
    def in_reach(self) -> bool:
        return PAN_MIN <= self.yaw <= PAN_MAX and TILT_MIN <= self.pitch <= TILT_MAX


def target_frame(origin: Pose, live: Pose, yaw: float, pitch: float,
                 duration: float = 0.1) -> duml.Frame | None:
    """把（水平, 俯仰）目標編成指令；不安全就回傳 None。"""
    yaw, pitch = clamp(yaw, PAN_MIN, PAN_MAX), clamp(pitch, TILT_MIN, TILT_MAX)
    if not live.in_reach or abs(yaw - live.yaw) >= 175:
        return None
    native = origin.native - (pitch - origin.pitch)
    if not live.compact:
        native = wrap(native)
    elif abs(wrap(native - live.native)) > TILT_MAX - TILT_MIN:
        return None
    return duml.gimbal_target(yaw, native, duration)
