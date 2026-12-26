"""假相機與假耳機，用來在沒有硬體時測試整條流程。

假相機依照 OpenPocketCine 文件描述的行為撰寫，不是從真機錄下來的。
"""
from __future__ import annotations

import json
import math
import socket
import struct
import threading
import time

from . import duml
from .gimbal import PAN_MAX, PAN_MIN, TILT_MAX, TILT_MIN, clamp, wrap
from .head import Quat, conj, mul


class FakePocket:
    def __init__(self, max_rate: float = 180.0, size: int = 50):
        self.yaw = self.pitch = 0.0
        self.max_rate, self.size = max_rate, size
        self.speed, self.tilt_lock, self.mode = 1, 1, 2
        self.commands: list[duml.Frame] = []
        self.rejected = self.acks = 0
        self.push = True
        self._goal, self._until = (0.0, 0.0), 0.0
        self._peer, self._session, self._next = None, 0, 0x4008
        self._tx = 0x6000
        self._stop = threading.Event()
        self._udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self._udp.bind(("127.0.0.1", 0))
        self._udp.settimeout(0.02)
        self._tcp = socket.create_server(("127.0.0.1", 0))
        self._tcp.settimeout(0.1)
        self.poked = False
        self.port, self.tcp_port = self._udp.getsockname()[1], self._tcp.getsockname()[1]
        self._threads = [threading.Thread(target=f, daemon=True) for f in (self._serve_tcp, self._serve)]
        for t in self._threads:
            t.start()

    @property
    def native(self) -> float:
        return wrap(180.0 - self.pitch)

    def _serve_tcp(self) -> None:
        conns = []
        while not self._stop.is_set():
            try:
                c, _ = self._tcp.accept()
                c.settimeout(1)
                self.poked = any(f.key == (7, 0x45) for f in duml.scan_frames(c.recv(256)))
                conns.append(c)
            except OSError:
                pass
        for c in conns:
            c.close()

    def _reply(self, kind: int, body: bytes) -> None:
        if self._peer:
            self._tx = (self._tx + 8) & 0xFFFF
            self._udp.sendto(duml.transport(kind, body, self._session, self._tx), self._peer)

    def _serve(self) -> None:
        last = pushed = time.monotonic()
        while not self._stop.is_set():
            try:
                d, peer = self._udp.recvfrom(4096)
                self._handle(d, peer)
            except (TimeoutError, OSError):
                pass
            now = time.monotonic()
            self._move(now, now - last)
            last = now
            if self.push and now - pushed >= 0.1:
                pushed = now
                p = bytearray(self.size)
                struct.pack_into("<h", p, 0, round(self.native * 10))
                struct.pack_into("<h", p, 4, round(wrap(self.yaw) * 10))
                struct.pack_into("<h", p, 20, round(-self.pitch * 10))
                p[6] = self.mode << 6
                self._reply(1, duml.Frame(2, 4, 5, bytes(p), 0, sender=4).encode())

    def _move(self, now: float, dt: float) -> None:
        left = max(self._until - now, dt, 1e-3)
        for i, name in enumerate(("yaw", "pitch")):
            cur = getattr(self, name)
            step = clamp((self._goal[i] - cur) * min(dt / left, 1), -self.max_rate * dt, self.max_rate * dt)
            setattr(self, name, cur + step)

    def _handle(self, d: bytes, peer) -> None:
        kind = d[6]
        if kind == duml.PKT_HANDSHAKE and self.poked:
            self._peer, self._session, self._next = peer, struct.unpack_from("<H", d, 2)[0], 0x4008
            self._reply(0, b"\1" + bytes(6))
            self._reply(1, duml.ack_payload(0x4000, 0x5000, 0x5800))
        elif kind == duml.PKT_ACK:
            self.acks += 1
        elif kind == duml.PKT_COMMAND:
            seq, = struct.unpack_from("<H", d, 4)
            if seq != self._next or struct.unpack_from("<HH", d, 8) != ((seq - 8) & 0xFFFF, seq):
                self.rejected += 1  # 真機會默默丟掉序號錯誤的寫入
                return
            self._next = (seq + 8) & 0xFFFF
            for f in duml.scan_frames(d):
                self._command(f)

    def _command(self, f: duml.Frame) -> None:
        self.commands.append(f)
        p = f.payload
        if f.key == (4, 0x50):
            if p[0] == 1:
                out = bytes([0, 1, 4, 1, self.tilt_lock, 5, 1, self.speed])
            else:
                out = b"\0\0"
                if p[1] == 4:
                    self.tilt_lock = p[3]
                else:
                    self.speed = p[3]
            self._reply(3, duml.Frame(2, 4, 0x50, out, duml.ACK80, f.seq, 4).encode())
        elif f.key == (4, 0x14):
            yaw, _, native, mode, ds = struct.unpack("<hhhBB", p)
            if mode == 4:
                self._goal = (self.yaw, self.pitch)
            else:
                pitch = self.pitch - wrap(native / 10 - self.native)
                self._goal = clamp(yaw / 10, PAN_MIN, PAN_MAX), clamp(pitch, TILT_MIN, TILT_MAX)
                self._until = time.monotonic() + ds / 10
        elif f.key == (4, 0x4C) and p == b"\xfe\x08":
            self._goal, self._until = (0.0, 0.0), time.monotonic() + 0.5

    def close(self) -> None:
        self._stop.set()
        for t in self._threads:
            t.join(1)
        self._udp.close()
        self._tcp.close()


def tracker_quat(right: float, up: float, roll: float = 0.0) -> Quat:
    """sony-head-tracker 預設設定下，頭部往右/往上/右傾時會輸出的四元數。"""
    def ax(axis: int, deg: float) -> Quat:
        q = [math.cos(math.radians(deg) / 2), 0.0, 0.0, 0.0]
        q[axis] = math.sin(math.radians(deg) / 2)
        return tuple(q)
    # 共軛後的座標：右 = -Y、上 = -Z、前 = -X
    physical = mul(mul(ax(3, right), ax(2, -up)), ax(1, -roll))
    return conj(physical)


class FakeBuds:
    """以 25 Hz 傳送假的頭部資料。motion(t) -> (往右, 往上)"""

    def __init__(self, port: int, motion):
        self._stop = threading.Event()
        self.paused = False
        self.reset = 0

        def run() -> None:
            s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            t0 = time.monotonic()
            while not self._stop.wait(0.04):
                if self.paused:
                    continue
                t = time.monotonic() - t0
                a, b = motion(t), motion(t + 0.01)
                rate = math.radians(math.dist(a, b) / 0.01)
                s.sendto(json.dumps({
                    "version": 2, "device": "模擬 LinkBuds S", "quaternion": tracker_quat(*a),
                    "gyroscope": [rate, 0, 0], "resetCounter": self.reset}).encode(), ("127.0.0.1", port))
            s.close()
        self._t = threading.Thread(target=run, daemon=True)
        self._t.start()

    def close(self) -> None:
        self._stop.set()
        self._t.join(1)
