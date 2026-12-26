"""DJI DUML 封包與 UDP 傳輸層（純位元組運算，不碰 socket）。

移植自 OpenCine / OpenPocketCine（Apache-2.0）的 Sources/OpenCineDJI。
"""
from __future__ import annotations

import struct
from dataclasses import dataclass

APP, RX_CAMERA, RX_GIMBAL, RX_WIFI, RX_SESSION, RX_1C = 0x02, 0x01, 0x04, 0x07, 0xF0, 0x1C
REQUEST, RESPONSE, ACK80, NOTIFY = 0x40, 0xC0, 0x80, 0x00
PKT_HANDSHAKE, PKT_TELEMETRY, PKT_VIDEO, PKT_ACKED, PKT_ACK, PKT_COMMAND = range(6)
IDENTIFIER = "284ae5b8d76b3375a04a6417ad71bea3"  # OpenPocketCine 使用的 App 識別碼


def crc8(data: bytes) -> int:
    c = 0x77
    for b in data:
        c ^= b
        for _ in range(8):
            c = (c >> 1) ^ 0x8C if c & 1 else c >> 1
    return c


def crc16(data: bytes) -> int:
    c = 0x3692
    for b in data:
        c ^= b
        for _ in range(8):
            c = (c >> 1) ^ 0x8408 if c & 1 else c >> 1
    return c


@dataclass(frozen=True)
class Frame:
    receiver: int
    cmd_set: int
    cmd_id: int
    payload: bytes = b""
    flags: int = REQUEST
    seq: int = 0
    sender: int = APP

    @property
    def key(self) -> tuple[int, int]:
        return self.cmd_set, self.cmd_id

    def encode(self, seq: int | None = None) -> bytes:
        total = 13 + len(self.payload)
        head = bytes([0x55, total & 0xFF, (1 << 2) | (total >> 8 & 3)])
        body = head + bytes([crc8(head)]) + struct.pack(
            "<BBHBBB", self.sender, self.receiver, self.seq if seq is None else seq,
            self.flags, self.cmd_set, self.cmd_id) + self.payload
        return body + struct.pack("<H", crc16(body))


def scan_frames(raw: bytes) -> list[Frame]:
    """找出 raw 裡所有 CRC 正確的 DUML 封包。"""
    out, i = [], raw.find(0x55)
    while 0 <= i <= len(raw) - 13:
        total = raw[i + 1] | (raw[i + 2] & 3) << 8
        end = i + total
        if (raw[i + 2] >> 2 == 1 and total >= 13 and end <= len(raw)
                and crc8(raw[i:i + 3]) == raw[i + 3]
                and crc16(raw[i:end - 2]) == struct.unpack_from("<H", raw, end - 2)[0]):
            snd, rcv, seq, flags, cs, ci = struct.unpack_from("<BBHBBB", raw, i + 4)
            out.append(Frame(rcv, cs, ci, bytes(raw[i + 11:end - 2]), flags, seq, snd))
        i = raw.find(0x55, i + 1)
    return out


# ---- 傳輸層 ---------------------------------------------------------------

def transport(pkt_type: int, payload: bytes, session: int, seq: int) -> bytes:
    head = struct.pack("<HHHB", 0x8000 | (8 + len(payload)) & 0x3FFF, session, seq, pkt_type)
    x = 0
    for b in head:
        x ^= b
    return head + bytes([x]) + payload


def routing(seq: int, counter: int) -> bytes:
    return struct.pack("<HHIBBBB", (seq - 8) & 0xFFFF, seq, 0, counter, 1, 0, 0)


def handshake_payload(base_seq: int) -> bytes:
    return struct.pack("<H", base_seq) + bytes.fromhex(
        "64006400c0051400006400000190" "01c005140000640014006400c0051400" "0064000101040102")


def ack_payload(video: int, acked: int, extra: int) -> bytes:
    return b"".join(struct.pack("<HHI", v, v, 0) for v in (video, acked, extra)) + b"\0\0"


# ---- 指令 -----------------------------------------------------------------

def pack_string(s: str) -> bytes:
    b = s.encode()
    return bytes([len(b)]) + b


def unpack_status_string(p: bytes) -> str:
    return p[2:2 + p[1]].decode("utf-8", "replace") if len(p) >= 2 else ""


def set_pairing_pin(pin: str = "osmo") -> Frame:
    return Frame(RX_WIFI, 0x07, 0x45, pack_string(IDENTIFIER) + pack_string(pin), seq=0x8092)


def app_device_info() -> Frame:
    b = bytearray(62)
    b[1:4] = b"APP"
    b[41], b[50], b[51] = 0x02, 0x02, 0x08
    return Frame(2 << 5 | 8, 0x00, 0x81, bytes(b), ACK80)


def app_presence() -> Frame:
    return Frame(1 << 5 | 8, 0x00, 0x88, bytes.fromhex("170046237c415050000000000002"))


def gimbal_init() -> Frame:
    return Frame(0x03, 0x03, 0xDA, b"\x05\xff\xff\xff\xff")


def subscribe(key: str, sub_id: int) -> Frame:
    n = key.encode()
    p = b"\x02\x02\0\0" + struct.pack("<I", sub_id) + b"\0\0\0"
    p += struct.pack("<HH", len(n) + 6, len(n)) + n + b"\0\0\0\0"
    return Frame(1 << 5 | 8, 0x00, 0x99, p)


def live_view_enable() -> Frame:
    return Frame(0x08, 0x09, 0xA8, bytes.fromhex("00040200000000000000"))


def gimbal_params_get() -> Frame:
    return Frame(RX_GIMBAL, 0x04, 0x50, b"\x01\x04\x05")


def gimbal_set_tilt_lock(v: int) -> Frame:
    return Frame(RX_GIMBAL, 0x04, 0x50, bytes([0, 4, 1, v]))


def gimbal_set_speed(v: int) -> Frame:
    """0 快 / 1 預設 / 2 慢"""
    return Frame(RX_GIMBAL, 0x04, 0x50, bytes([0, 5, 1, v]))


def gimbal_recenter() -> Frame:
    return Frame(RX_GIMBAL, 0x04, 0x4C, b"\xfe\x08")


def gimbal_target(yaw_deg: float, native_pitch_deg: float, duration: float = 0.1) -> Frame:
    """絕對角度指令 0x04/0x14 mode 5；角度單位 0.1°，時間單位 0.1 秒。"""
    ds = round(duration * 10)
    if not 1 <= ds <= 255:
        raise ValueError("duration 必須在 0.1 到 25.5 秒之間")
    p = struct.pack("<hhhBB", round(yaw_deg * 10), 0, round(native_pitch_deg * 10), 5, ds)
    return Frame(RX_GIMBAL, 0x04, 0x14, p, NOTIFY)


def gimbal_stop() -> Frame:
    return Frame(RX_GIMBAL, 0x04, 0x14, bytes([0, 0, 0, 0, 0, 0, 4, 1]), NOTIFY)
