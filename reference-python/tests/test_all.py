import json
import math
import struct
import time

import pytest

from buds2pocket import duml
from buds2pocket.__main__ import follow_loop
from buds2pocket.camera import Camera
from buds2pocket.follow import Follower, Settings
from buds2pocket.gimbal import Pose, target_frame
from buds2pocket.head import Axes, HeadTracker, Sample, conj, mul, rotvec
from buds2pocket.sim import FakeBuds, FakePocket, tracker_quat


# ---- 位元組：期望值取自 OpenCine 的測試與真機擷取 ----

def test_crc_and_frames_match_upstream():
    assert duml.crc8(b"\x55\x11\x04") == 0x92 and duml.crc8(b"\x55\x33\x04") == 0xC2
    assert duml.Frame(1, 2, 0x0C, b"\1\1\0\1", seq=0xA000).encode().hex() == "5511049202 0100a040020c01010001b63b".replace(" ", "")
    pin = duml.set_pairing_pin().encode()
    assert len(pin) == 51 and pin[:11].hex() == "553304c202079280400745" and pin[-2:].hex() == "a0b4"


def test_transport_matches_upstream():
    assert duml.transport(5, bytes(29), 0x3A7C, 0xB890)[:8].hex() == "25807c3a90b805ce"
    assert duml.routing(0xB890, 6).hex() == "88b890b80000000006010000"
    hs = duml.transport(0, duml.handshake_payload(0xB887), 0x1234, 0)
    assert len(hs) == 48 and hs[:14].hex() == "308034120000009687b864006400"
    assert hs[8:].hex()[4:] == "64006400c005140000640000019001c005140000640014006400c00514000064000101040102"
    assert duml.ack_payload(0x1234, 0x5678, 0x5678).hex() == "3412341200000000" + "7856785600000000" * 2 + "0000"


def test_gimbal_target_matches_upstream():
    f = duml.gimbal_target(25.3, -151, 5)
    assert list(f.payload) == [253, 0, 0, 0, 26, 250, 5, 50] and f.flags == 0


def test_scan_ignores_corruption():
    raw = duml.gimbal_stop().encode()
    assert len(duml.scan_frames(b"\x55junk" + raw + raw)) == 2
    assert duml.scan_frames(raw[:-1] + b"\0") == []


CAPTURED = {  # OpenCine Fixtures/dji-attitude-pocket3-49.tsv（真機）
    "17F900006EF9800083F800013FCF1A006B040000070005001D72C63C45D7C93D6FAD7EBFF9611D3B000000000000000000": (-176.9, 191.8, -0.7),
    "B70600006EF9800081F80001F3CA1A006B0400009CFF04006FB1903DD563C9BD301C7E3FFE76E53B000000000000000000": (171.9, 191.8, 10.0),
}


def test_captured_attitude():
    for hx, (native, yaw, pitch) in CAPTURED.items():
        p = Pose.parse(bytes.fromhex(hx))
        assert (p.native, p.yaw, p.pitch) == pytest.approx((native, yaw, pitch))
    level, up = (Pose.parse(bytes.fromhex(h)) for h in CAPTURED)
    # 上游同一筆資料：抬頭 10.7° 必須送 -187.6°，不能折回另一側
    f = target_frame(level, up, level.yaw, level.pitch + 10.7)
    assert struct.unpack_from("<h", f.payload, 4)[0] == -1876


def pose(yaw=0.0, pitch=0.0, mode=2):
    return Pose(yaw, pitch, (180 - pitch + 180) % 360 - 180, False, mode)


def test_target_limits():
    y, _, n, *_ = struct.unpack("<hhhBB", target_frame(pose(), pose(), 0, 90).payload)
    assert n == 1100  # 被夾到 70° -> native 110°
    y, *_ = struct.unpack("<hhhBB", target_frame(pose(), pose(), -90, 0).payload)
    assert y == -480
    assert target_frame(pose(), pose(), 200, 0) is None  # 不允許一次跨半圈


# ---- 頭部座標：期望值由 sony-head-tracker 的 OrientationFilter 實際執行得到 ----

SONY = [((-30, 0, 0), (0.965925826, 0, 0, 0.258819045)),
        ((0, 20, 0), (0.984807753, 0, 0.173648178, 0)),
        ((0, 0, 15), (0.991444861, 0.130526192, 0, 0)),
        ((-45, 30, 0), (0.892399101, 0.099045761, 0.239117618, 0.369643811)),
        ((60, -25, 0), (0.845497144, 0.108219807, -0.187442204, -0.488148004)),
        ((-40, 20, 15), (0.909747407, 0.179674177, 0.117815553, 0.355241242))]
I = (1.0, 0.0, 0.0, 0.0)


@pytest.mark.parametrize("move,q", SONY)
def test_look_from_real_tracker_output(move, q):
    assert Axes().look(q, I) == pytest.approx(move[:2], abs=0.01)  # 傾斜不影響視線
    assert tracker_quat(*move) == pytest.approx(q, abs=1e-6)       # 假耳機與真程式一致


def test_gestures_find_axes_in_any_mapping():
    g = [rotvec(tracker_quat(*m)) for m in ((30, 0, 0), (0, 20, 0), (0, 0, 20))]
    a = Axes.from_gestures(*g)
    assert a.invert and a.look(tracker_quat(40, 25), I) == pytest.approx((40, 25), abs=0.01)
    # 沒有鏡射的來源（直接給實際旋轉）也要正確
    g = [rotvec(conj(tracker_quat(*m))) for m in ((30, 0, 0), (0, 20, 0), (0, 0, 20))]
    b = Axes.from_gestures(*g)
    assert not b.invert and b.look(conj(tracker_quat(40, 25)), I) == pytest.approx((40, 25), abs=0.01)
    with pytest.raises(ValueError):
        Axes.from_gestures(g[0], g[0], g[2])


def test_axes_roundtrip(tmp_path):
    a = Axes()
    a.save(tmp_path / "x" / "a.json")
    assert Axes.load(tmp_path / "x" / "a.json") == a


def test_bad_json_is_ignored():
    for raw in (b"", b"[]", b"{}", b'{"quaternion":[0,0,0,0]}', b'{"quaternion":[1,0,0]}', b'{"quaternion":["a",0,0,0]}'):
        assert Sample.parse(raw, 0) is None


# ---- 跟隨邏輯 ----

def s(right, up, at, gyro=0.0, reset=0):
    return Sample(tracker_quat(right, up), gyro, reset, at)


def fol(**kw):
    f = Follower(Axes(), Settings(**kw))
    assert f.center(s(5, 3, 0), pose(10, 5), 0) is None
    return f


def test_center_does_not_move_then_follows():
    f = fol()
    f.update(s(5, 3, .05), pose(10, 5), .05)
    assert f.target == pytest.approx((10, 5), abs=.05)
    t = .05
    for _ in range(100):
        t += .05
        f.update(s(25, 3, t), pose(*f.target), t)
    assert f.target == pytest.approx((30, 5), abs=.6)


def test_speed_limit():
    f = fol(max_speed=60, min_cutoff=50)
    f.update(s(90, 3, .05), pose(10, 5), .05)
    assert f.target[0] - 10 <= 60 * .05 + 1e-6


def test_center_refusals():
    f = Follower(Axes(), Settings())
    assert f.center(None, pose(), 0) and f.center(s(0, 0, 0), None, 0)
    assert "不動" in f.center(s(0, 0, 0, gyro=1), pose(), 0)
    assert "FPV" in f.center(s(0, 0, 0), pose(mode=1), 0)
    assert "範圍" in f.center(s(0, 0, 0), pose(pitch=80), 0)
    assert not f.armed


def test_stops():
    f = fol()
    assert f.update(None, pose(10, 5), .1) is None and f.armed      # 斷訊：保留校正
    f.update(s(65, 3, .2), pose(12, 5), .2)
    assert abs(f.target[0] - 12) <= 120 * .05 + .01                  # 恢復時不會猛甩
    assert f.update(s(5, 3, .3, reset=1), pose(12, 5), .3) is None and not f.armed
    f = fol()
    assert f.update(s(5, 3, .1), pose(10, 5, mode=1), .1) is None and not f.armed


# ---- 端對端（真的走 UDP/TCP，對象是假相機）----

class Script:
    def __init__(self, *events):
        self.t0, self.events = time.monotonic(), list(events)

    def get(self):
        if self.events and time.monotonic() - self.t0 >= self.events[0][0]:
            return self.events.pop(0)[1]
        return ""


@pytest.fixture
def rig():
    parts = []

    def make(motion, **kw):
        p, h = FakePocket(**kw), HeadTracker(0)
        b = FakeBuds(h._sock.getsockname()[1], motion)
        c = Camera("127.0.0.1", p.port, p.tcp_port, log=lambda _: None)
        c.open(5)
        c.wait_pose()
        parts.extend((b, h, c, p))
        return p, h, b, c
    yield make
    for x in parts:
        x.close()


@pytest.mark.parametrize("size", [50, 49])
def test_end_to_end(rig, size):
    # 1.5 秒後轉向右 30°、上 15°
    p, h, b, c = rig(lambda t: (30.0, 15.0) if t > 1.5 else (0.0, 0.0), size=size)
    f = Follower(Axes(), Settings())
    follow_loop(c, h, f, Script((0.3, "c")), time.monotonic() + 4)
    assert (p.yaw, p.pitch) == pytest.approx((30, 15), abs=1)
    assert p.rejected == 0 and p.acks > 60
    assert (p.speed, p.tilt_lock) == (0, 0)
    c.shutdown()
    time.sleep(.1)
    assert (p.speed, p.tilt_lock) == (1, 1), "離開時要還原使用者設定"


def test_dropout_sends_stop_and_recovers(rig):
    p, h, b, c = rig(lambda t: (20 * math.sin(max(0, t - 1) * 2), 0.0))
    f = Follower(Axes(), Settings())
    keys = Script((0.2, "c"))
    follow_loop(c, h, f, keys, time.monotonic() + 1.8)
    b.paused = True
    n = len(p.commands)
    follow_loop(c, h, f, keys, time.monotonic() + .8)
    gimbal = [x for x in p.commands[n:] if x.key == (4, 0x14)]
    assert f.armed and f.reason
    b.paused = False
    follow_loop(c, h, f, keys, time.monotonic() + .8)
    assert not f.reason
    assert any(x.payload == duml.gimbal_stop().payload for x in p.commands[n - 2:])
    assert len(gimbal) < 10
