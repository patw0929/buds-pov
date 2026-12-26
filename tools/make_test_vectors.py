"""用 reference-python 產生 Kotlin 測試的比對資料，輸出到標準輸出，不寫任何檔案。

python3 tools/make_test_vectors.py > app/src/test/resources/python_vectors.csv
"""
import math
import random
import sys
from pathlib import Path

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "reference-python"))
from buds2pocket import duml  # noqa: E402
from buds2pocket.follow import Follower, Settings  # noqa: E402
from buds2pocket.gimbal import Pose, wrap  # noqa: E402
from buds2pocket.head import Axes, Sample  # noqa: E402
from buds2pocket.sim import tracker_quat  # noqa: E402

for name, f in {
    "pin": duml.set_pairing_pin(), "device_info": duml.app_device_info(), "presence": duml.app_presence(),
    "gimbal_init": duml.gimbal_init(), "subscribe": duml.subscribe("cam_status", 0x69DF),
    "live_view": duml.live_view_enable(), "params_get": duml.gimbal_params_get(),
    "tilt_lock": duml.gimbal_set_tilt_lock(1), "speed": duml.gimbal_set_speed(2),
    "recenter": duml.gimbal_recenter(), "stop": duml.gimbal_stop(),
}.items():
    print("frame", name, f.encode(0xA123).hex(), sep=",")

rnd = random.Random(20261226)
for _ in range(300):
    y, p, d = rnd.uniform(-48, 225), rnd.uniform(-250, 250), rnd.randint(1, 255) / 10
    print("target", repr(y), repr(p), repr(d), duml.gimbal_target(y, p, d).payload.hex(), sep=",")
for i in range(-20, 21):  # 剛好在 .5 的捨入
    print("target", repr(i / 20), repr(i / 20), "0.1", duml.gimbal_target(i / 20, i / 20).payload.hex(), sep=",")

# 跟隨：每一段重新校正，之後隨機加入斷訊、換模式、座標重設
for run in range(40):
    cfg = Settings(rnd.choice([1, 1.5, -1]), rnd.choice([1, 0.5]), rnd.choice([30, 120]), 1.5, 0.08, 0.3)
    compact = run % 2 == 1
    yaw, pitch = rnd.uniform(-40, 200), rnd.uniform(-35, 60)
    fol = Follower(Axes(), cfg)
    hr, hu, t, reset, mode, head_at = rnd.uniform(-30, 30), rnd.uniform(-20, 20), 0.0, 0, 2, 0.0
    vr = vu = 0.0

    def pose():
        n = 180 - pitch
        return Pose(yaw, pitch, n if compact else wrap(n), compact, None if compact else mode)
    q = tracker_quat(hr, hu)
    err = fol.center(Sample(q, 0.0, reset, 0.0), pose(), 0.0)
    assert err is None, err
    o = pose()
    print("center", cfg.pan_gain, cfg.tilt_gain, cfg.max_speed, *map(repr, q),
          repr(o.yaw), repr(o.pitch), repr(o.native), int(compact), sep=",")
    for i in range(200):
        t += 0.05 + rnd.uniform(-0.005, 0.02)
        vr = 0.9 * vr + rnd.gauss(0, 30)
        vu = 0.9 * vu + rnd.gauss(0, 12)
        hr += vr * 0.05
        hu = max(-80, min(80, hu + vu * 0.05))
        if i > 150 and rnd.random() < 0.004:
            reset += 1
        if i > 150 and rnd.random() < 0.004:
            mode = 1
        has_head, has_pose = rnd.random() > 0.03, rnd.random() > 0.03
        q = tracker_quat(hr, hu)
        if rnd.random() > 0.2:
            head_at = t - 0.01
        s = Sample(q, 0.0, reset, head_at) if has_head else None
        p = pose() if has_pose else None
        f = fol.update(s, p, t)
        print("update", repr(t), int(has_head), *map(repr, q), reset, repr(head_at), int(has_pose),
              repr(yaw), repr(pitch), repr(pose().native), "" if compact else mode,
              f.payload.hex() if f else "", repr(fol.target[0]), repr(fol.target[1]), int(fol.armed), sep=",")
        if f:  # 假雲台落後一點地跟上
            yaw += (fol.target[0] - yaw) * 0.6
            pitch += (fol.target[1] - pitch) * 0.6
