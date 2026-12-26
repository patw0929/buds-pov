"""Pocket 4 的 Wi-Fi 控制連線：TCP 7001 啟動、UDP 9004 控制。"""
# 移植並改寫自 OpenCine / OpenPocketCine（Copyright 2026 Erik Sutton and OpenPocketCine contributors，Apache-2.0），見 NOTICE。
from __future__ import annotations

import random
import socket
import struct
import threading
import time
from typing import Callable

from . import duml
from .gimbal import Pose

HOST = "192.168.2.1"
KEYS = ("cam_status",)  # 只訂閱一個狀態；姿態是相機主動推送的


class CameraError(Exception):
    pass


class Camera:
    def __init__(self, host: str = HOST, port: int = 9004, tcp_port: int = 7001,
                 log: Callable[[str], None] = print):
        self.host, self.port, self.tcp_port, self.log = host, port, tcp_port, log
        self.pose: Pose | None = None
        self.pose_at = self.rx_at = 0.0
        self.tilt_lock: int | None = None
        self.speed: int | None = None
        self._saved: tuple[int, int] | None = None
        self._lock = threading.RLock()
        self._tcp: socket.socket | None = None
        self._udp: socket.socket | None = None
        self._stop = threading.Event()
        self._threads: list[threading.Thread] = []
        self._reset()

    def _reset(self) -> None:
        self._session = random.randint(0x1000, 0xFFFD)
        self._base = random.randint(0x1000, 0xEFFF) & 0xFFF8
        self._seq, self._dseq, self._counter = 0, 0xA000, 0
        self._acked_hs, self._window = False, None
        self._video: int | None = None
        self._tele_video = 0
        self._acked: int | None = None
        self._extra: int | None = None

    # ---- 連線 ----
    def open(self, timeout: float = 20.0) -> None:
        self._poke()
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            self._bind()
            for _ in range(20):
                with self._lock:
                    self._udp.send(duml.transport(
                        duml.PKT_HANDSHAKE, duml.handshake_payload(self._base), self._session, self._seq))
                    self._seq = (self._seq + 8) & 0xFFFF
                until = min(time.monotonic() + 0.35, deadline)
                while time.monotonic() < until and not self._ready:
                    time.sleep(0.01)
                if self._ready or time.monotonic() >= deadline:
                    break
            if self._ready:
                break
            self._close_udp()
        else:
            self.close()
            raise CameraError("相機沒有回應 UDP 握手。請確認電腦已連上相機的 Wi-Fi、VPN 已關閉，"
                              "而且手機上的 DJI Mimo 沒有佔用相機。")
        if not self._ready:
            self.close()
            raise CameraError("相機沒有回應 UDP 握手。")
        with self._lock:
            # 指令序號必須從相機給的視窗開始，否則寫入會被默默丟掉。
            self._seq = self._window
        self._ack()
        for f in (duml.app_device_info(), duml.app_presence(), duml.gimbal_init()):
            self.send(f)
            self._ack()
        for i, key in enumerate(KEYS):
            self.send(duml.subscribe(key, 0x69DF + i))
        t = threading.Thread(target=self._pump, args=(self._stop,), daemon=True)
        t.start()
        self._threads.append(t)

    @property
    def _ready(self) -> bool:
        return self._acked_hs and self._window is not None

    def _poke(self) -> None:
        err: Exception | None = None
        for _ in range(4):
            s = None
            try:
                s = socket.create_connection((self.host, self.tcp_port), 2)
                s.sendall(duml.set_pairing_pin().encode())
                time.sleep(0.4)
                self._tcp = s  # 整段連線期間都要保持開啟
                threading.Thread(target=self._drain, args=(s,), daemon=True).start()
                return
            except OSError as e:
                err = e
                if s:
                    s.close()
                time.sleep(0.35)
        raise CameraError(f"連不到相機 {self.host}:{self.tcp_port}（{err}）。請先讓電腦連上相機的 Wi-Fi。")

    @staticmethod
    def _drain(s: socket.socket) -> None:
        try:
            s.settimeout(None)
            while s.recv(65536):
                pass
        except OSError:
            pass

    def _bind(self) -> None:
        self._reset()
        self._stop = threading.Event()
        u = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        u.settimeout(0.25)
        u.connect((self.host, self.port))
        self._udp = u
        t = threading.Thread(target=self._receive, args=(u, self._stop), daemon=True)
        t.start()
        self._threads = [t]

    def _close_udp(self) -> None:
        self._stop.set()
        for t in self._threads:
            if t is not threading.current_thread():
                t.join(0.6)
        if self._udp:
            self._udp.close()
        self._udp = None

    def close(self) -> None:
        self._close_udp()
        if self._tcp:
            try:
                self._tcp.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            self._tcp.close()
        self._tcp = None

    # ---- 傳送 ----
    def send(self, frame: duml.Frame) -> bool:
        with self._lock:
            if not self._udp:
                return False
            self._counter = (self._counter + 1) & 0xFF
            body = duml.routing(self._seq, self._counter) + frame.encode(self._dseq)
            pkt = duml.transport(duml.PKT_COMMAND, body, self._session, self._seq)
            try:
                self._udp.send(pkt)
            except OSError:
                return False
            self._dseq = (self._dseq + 1) & 0xFFFF
            self._seq = (self._seq + 8) & 0xFFFF
            return True

    def _ack(self) -> None:
        with self._lock:
            if not self._udp:
                return
            p = duml.ack_payload(
                self._tele_video if self._video is None else self._video,
                self._base if self._acked is None else self._acked,
                self._base if self._extra is None else self._extra)
            try:
                self._udp.send(duml.transport(duml.PKT_ACK, p, self._session, 0))
            except OSError:
                pass

    def _pump(self, stop: threading.Event) -> None:
        n = 0
        while not stop.wait(0.025):
            self._ack()
            n += 1
            if n % 40 == 0:
                self.send(duml.app_presence())

    # ---- 接收 ----
    def _receive(self, u: socket.socket, stop: threading.Event) -> None:
        while not stop.is_set():
            try:
                d = u.recv(4096)
            except TimeoutError:
                continue
            except OSError:
                # Windows 上收到 ICMP 拒絕也會進來；握手期間要能繼續等。
                if stop.wait(0.05):
                    return
                continue
            self._ingest(d)

    def _forward(self, seq: int) -> None:
        if self._acked is None or 0 < (seq - self._acked) & 0xFFFF < 0x8000:
            self._acked = seq

    def _ingest(self, d: bytes) -> None:
        if len(d) < 8:
            return
        now, kind = time.monotonic(), d[6]
        self.rx_at = now
        with self._lock:
            if kind == duml.PKT_HANDSHAKE:
                self._acked_hs = True
            elif kind == duml.PKT_TELEMETRY and len(d) == 34:
                if self._window is None:
                    self._window = (struct.unpack_from("<H", d, 8)[0] + 8) & 0xFFFF
                self._tele_video, = struct.unpack_from("<H", d, 10)
                self._forward(struct.unpack_from("<H", d, 18)[0])
                self._extra, = struct.unpack_from("<H", d, 26)
            elif kind == duml.PKT_VIDEO:
                self._video, = struct.unpack_from("<H", d, 4)
                return
            elif kind == duml.PKT_ACKED:
                self._forward(struct.unpack_from("<H", d, 4)[0])
        for f in duml.scan_frames(d):
            if f.key == (0x04, 0x05):
                pose = Pose.parse(f.payload)
                if pose:
                    self.pose, self.pose_at = pose, now
            elif f.key == (0x04, 0x50) and f.flags in (duml.RESPONSE, duml.ACK80):
                p = f.payload
                if len(p) >= 8 and p[0] == 0 and p[2] == 4 and p[5] == 5:
                    self.tilt_lock, self.speed = p[4], p[7]

    # ---- 雲台 ----
    def fresh_pose(self, max_age: float = 0.3) -> Pose | None:
        return self.pose if time.monotonic() - self.pose_at <= max_age else None

    def wait_pose(self, timeout: float = 3.0) -> Pose:
        for attempt in range(2):
            end = time.monotonic() + timeout
            while time.monotonic() < end:
                if p := self.fresh_pose():
                    return p
                time.sleep(0.02)
            if attempt == 0:
                self.log("還沒收到雲台姿態，改為啟動即時預覽後再等一次…")
                self.send(duml.live_view_enable())
        raise CameraError("已連線，但收不到雲台姿態（0x04/0x05）。")

    def prepare(self) -> None:
        """記住使用者的雲台設定，再切到快速、解除俯仰鎖定。"""
        if self._saved is None:
            for _ in range(5):
                self.send(duml.gimbal_params_get())
                end = time.monotonic() + 0.3
                while time.monotonic() < end and self.speed is None:
                    time.sleep(0.01)
                if self.speed is not None:
                    self._saved = (self.tilt_lock, self.speed)
                    break
            else:
                self.log("讀不到原本的雲台速度設定，結束時不會還原。")
        self.send(duml.gimbal_set_tilt_lock(0))
        self.send(duml.gimbal_set_speed(0))

    def restore(self) -> None:
        if self._saved:
            self.send(duml.gimbal_set_tilt_lock(self._saved[0]))
            self.send(duml.gimbal_set_speed(self._saved[1]))
            self._saved = None

    def shutdown(self) -> None:
        self.send(duml.gimbal_stop())
        self.restore()
        time.sleep(0.15)
        self.close()
