from __future__ import annotations

import argparse
import asyncio
import math
import socket
import sys
import threading
import time
from pathlib import Path

from . import duml
from .camera import HOST, Camera, CameraError
from .follow import STILL, Follower, Settings
from .gimbal import target_frame
from .head import Axes, HeadTracker, conj, mul, rotvec

CONFIG = Path.home() / ".buds2pocket" / "axes.json"


class Keys:
    """不需按 Enter 的單鍵輸入（Windows / macOS / Linux）。"""

    def __enter__(self):
        self._old = None
        if sys.platform != "win32" and sys.stdin.isatty():
            import termios
            import tty
            self._old = termios.tcgetattr(sys.stdin)
            tty.setcbreak(sys.stdin)
        return self

    def __exit__(self, *_):
        if self._old:
            import termios
            termios.tcsetattr(sys.stdin, termios.TCSADRAIN, self._old)

    def get(self) -> str:
        if sys.platform == "win32":
            import msvcrt
            return msvcrt.getwch().lower() if msvcrt.kbhit() else ""
        if self._old is None:
            return ""
        import select
        return sys.stdin.read(1).lower() if select.select([sys.stdin], [], [], 0)[0] else ""


def status(text: str) -> None:
    print("\r\033[K" + text, end="", flush=True)


def load_axes() -> Axes:
    if not CONFIG.exists():
        return Axes()
    try:
        return Axes.load(CONFIG)
    except (ValueError, KeyError, TypeError) as e:
        raise SystemExit(f"校正檔 {CONFIG} 壞了（{e}），請重新執行 calibrate。")


def wait_head(head: HeadTracker, timeout: float = 15) -> None:
    end = time.monotonic() + timeout
    while not head.fresh():
        if time.monotonic() > end:
            raise SystemExit("沒有收到耳機資料。請確認 sony-head-tracker 正在執行 bridge，"
                             "而且 JSON 輸出是 UDP 4243。")
        status("等待耳機資料…")
        time.sleep(0.1)
    status("")
    print(f"耳機已連線：{head.latest.device or '（未提供名稱）'}")


# ---- 指令 -----------------------------------------------------------------

def cmd_monitor(a) -> None:
    head = HeadTracker(a.head_port)
    try:
        wait_head(head)
        axes, q0 = load_axes(), head.latest.q
        print("C 重新置中，Q 離開")
        with Keys() as keys:
            while (k := keys.get()) != "q":
                if s := head.fresh():
                    if k == "c":
                        q0 = s.q
                    r, u = axes.look(s.q, q0)
                    status(f"往右 {r:+7.1f}°   往上 {u:+7.1f}°")
                else:
                    status("耳機資料中斷")
                time.sleep(0.05)
        print()
    finally:
        head.close()


def cmd_calibrate(a) -> None:
    head = HeadTracker(a.head_port)

    def still(prompt: str):
        input(prompt + "，保持不動後按 Enter：")
        end = time.monotonic() + 5
        while time.monotonic() < end:
            s = head.fresh()
            if s and (s.gyro is None or s.gyro < STILL):
                return s.q
            time.sleep(0.02)
        raise SystemExit("頭部沒有穩住，或耳機資料中斷，請重來。")

    try:
        wait_head(head)
        moves = []
        for name in ("往右轉頭約 30°", "抬頭約 20°", "頭往右傾（右耳靠近右肩）約 20°"):
            q0 = still("看向正前方")
            moves.append(rotvec(mul(conj(q0), still(name))))
        try:
            axes = Axes.from_gestures(*moves)
        except ValueError as e:
            raise SystemExit(f"校正失敗：{e}")
        axes.save(CONFIG)
        print(f"校正完成，已存到 {CONFIG}。可用 monitor 檢查方向。")
    finally:
        head.close()


def cmd_test_camera(a) -> None:
    stop = threading.Event()
    ble_thread = start_ble(a, stop) if a.ble else None
    cam = Camera(a.host, a.port, a.tcp_port)
    try:
        cam.open()
        o = cam.wait_pose()
        print(f"雲台：水平 {o.yaw:+.1f}°，俯仰 {o.pitch:+.1f}°")
        cam.prepare()
        for name, dy, dp in (("右 10°", 10, 0), ("回原位", 0, 0), ("上 10°", 0, 10), ("回原位", 0, 0)):
            live = cam.wait_pose()
            f = target_frame(o, live, o.yaw + dy, o.pitch + dp, 0.8)
            if f is None:
                raise CameraError("目前角度太靠近極限，請先把雲台回中。")
            cam.send(f)
            time.sleep(1.6)
            p = cam.wait_pose()
            print(f"{name}：實際移動到 水平 {p.yaw - o.yaw:+.1f}°，俯仰 {p.pitch - o.pitch:+.1f}°")
    finally:
        cam.shutdown()
        stop.set()
        if ble_thread:
            ble_thread.join(3)


def start_ble(a, stop: threading.Event) -> threading.Thread:
    from . import ble
    ready, failed = threading.Event(), []

    def on_ready(ssid: str, password: str) -> None:
        print(f"\n請把這台電腦的 Wi-Fi 連到：\n  名稱：{ssid}\n  密碼：{password}\n")
        ready.set()

    def run() -> None:
        try:
            asyncio.run(ble.session(on_ready, stop))
        except Exception as e:
            if not ready.is_set():
                failed.append(e)
                ready.set()

    t = threading.Thread(target=run, daemon=True)
    t.start()
    while not ready.wait(0.2):
        pass
    if failed:
        raise SystemExit(f"藍牙連線失敗：{failed[0] or type(failed[0]).__name__}")
    end = time.monotonic() + 180
    # 只看路由，不碰 TCP 7001；那條連線要留給正式連線使用。
    while not on_camera_network(a.host):
        if time.monotonic() > end:
            raise SystemExit("等了 3 分鐘，電腦還沒連上相機的 Wi-Fi。")
        status("等待電腦連上相機 Wi-Fi…")
        time.sleep(1)
    status("")
    return t


def on_camera_network(host: str) -> bool:
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect((host, 9))
        return s.getsockname()[0].rsplit(".", 1)[0] == host.rsplit(".", 1)[0]
    except OSError:
        return False
    finally:
        s.close()


def follow_loop(cam: Camera, head: HeadTracker, fol: Follower, keys, until: float = math.inf,
                on_tick=None) -> None:
    paused = False
    center_until = 0.0
    last_payload, last_sent, shown = None, 0.0, 0.0
    moving = False
    while time.monotonic() < until:
        t0 = time.monotonic()
        k = keys.get()
        if k == "q":
            return
        if k == "c":
            center_until, paused = t0 + 3, False
        elif k == " " and fol.armed:
            paused = not paused
        elif k == "r":
            fol.disarm("雲台回中，完成後看向前方按 C")
            center_until = 0.0
            cam.send(duml.gimbal_stop())
            cam.send(duml.gimbal_recenter())
            moving = False
        if t0 - cam.rx_at > 5:
            raise CameraError("相機連線中斷")
        hs, pose = head.fresh(), cam.fresh_pose()
        if center_until:
            why = fol.center(hs, pose, t0)
            if why is None:
                center_until, last_payload = 0.0, None
                cam.prepare()
            elif t0 > center_until:
                center_until = 0.0
                fol.disarm(f"校正失敗：{why}")
        if paused and fol.armed:
            fol.hold("已暫停（空白鍵繼續）")
            frame = None
        else:
            frame = fol.update(hs, pose, t0)
        if frame:
            # 相同目標不重送，除非鏡頭過了半秒還沒到位（可能掉包）。
            late = pose and t0 - last_sent > 0.5 and max(
                abs(pose.yaw - fol.target[0]), abs(pose.pitch - fol.target[1])) > 1
            if frame.payload != last_payload or late:
                cam.send(frame)
                last_payload, last_sent, moving = frame.payload, t0, True
        elif moving:
            cam.send(duml.gimbal_stop())
            moving, last_payload = False, None
        if on_tick:
            on_tick(t0, fol, pose)
        if t0 - shown > 0.1:
            shown = t0
            if fol.armed and not fol.reason and pose:
                status(f"跟隨中  頭 {fol.look[0]:+6.1f}/{fol.look[1]:+6.1f}°  "
                       f"鏡頭 {pose.yaw:+6.1f}/{pose.pitch:+6.1f}°")
            else:
                status(f"停止：{fol.reason}")
        time.sleep(max(0.0, 0.05 - (time.monotonic() - t0)))


def settings_from(a) -> Settings:
    return Settings(a.pan_gain * (-1 if a.reverse_pan else 1), a.tilt_gain, a.max_speed,
                    a.smooth, a.beta, a.deadband)


def cmd_run(a) -> None:
    ble_stop, ble_thread = threading.Event(), None
    head = HeadTracker(a.head_port)
    try:
        if not CONFIG.exists():
            print("還沒執行過 calibrate，先使用 sony-head-tracker 的預設軸向。")
        wait_head(head)
        if a.ble:
            ble_thread = start_ble(a, ble_stop)
        fol = Follower(load_axes(), settings_from(a))
        print("C 校正並開始　空白鍵 暫停/繼續　R 雲台回中　Q 離開")
        with Keys() as keys:
            fails = 0
            while True:
                cam = Camera(a.host, a.port, a.tcp_port)
                try:
                    cam.open()
                    cam.wait_pose()
                    fails = 0
                    print("相機已連線")
                    follow_loop(cam, head, fol, keys)
                    return
                except CameraError as e:
                    fails += 1
                    fol.disarm("相機重新連線，請重新校正（C）")
                    if fails >= 3:
                        raise
                    print(f"\n{e}\n2 秒後重試（{fails}/2）…")
                    time.sleep(2)
                finally:
                    cam.shutdown()
    finally:
        print()
        ble_stop.set()
        if ble_thread:
            ble_thread.join(3)
        head.close()


def cmd_demo(a) -> None:
    from .sim import FakeBuds, FakePocket
    pocket = FakePocket()
    head = HeadTracker(0)
    port = head._sock.getsockname()[1]

    def motion(t: float) -> tuple[float, float]:
        t = max(0.0, t - 3)
        return 35 * math.sin(t * 1.2), 18 * math.sin(t * 0.8)
    buds = FakeBuds(port, motion)
    cam = Camera("127.0.0.1", pocket.port, pocket.tcp_port)

    class Auto:
        first = True

        def get(self) -> str:
            k, self.first = ("c" if self.first else ""), False
            return k
    errs: list[float] = []
    try:
        wait_head(head)
        cam.open()
        cam.wait_pose()

        def tick(_, fol, pose):
            if fol.armed and pose:
                errs.append(math.hypot(pose.yaw - fol.look[0], pose.pitch - fol.look[1]))
        follow_loop(cam, head, Follower(Axes(), Settings()), Auto(), time.monotonic() + a.seconds, tick)
        n = len([f for f in pocket.commands if f.key == (4, 0x14)])
        print(f"\n模擬完成：送出 {n} 個角度指令，平均落後 {sum(errs) / max(len(errs), 1):.1f}°，"
              f"被拒絕的封包 {pocket.rejected} 個")
    finally:
        cam.shutdown()
        buds.close()
        head.close()
        pocket.close()


def main() -> None:
    p = argparse.ArgumentParser(prog="buds2pocket", description="用 LinkBuds S 的頭部動作控制 DJI Pocket 4 雲台")
    sub = p.add_subparsers(dest="cmd", required=True)

    def add(name, fn, text, head=False, cam=False):
        s = sub.add_parser(name, help=text)
        s.set_defaults(fn=fn)
        if head:
            s.add_argument("--head-port", type=int, default=4243, help="sony-head-tracker 的 JSON 連接埠")
        if cam:
            s.add_argument("--host", default=HOST)
            s.add_argument("--port", type=int, default=9004)
            s.add_argument("--tcp-port", type=int, default=7001)
            s.add_argument("--ble", action="store_true", help="先用藍牙喚醒相機並取得 Wi-Fi 密碼")
        return s

    d = add("demo", cmd_demo, "不用硬體，模擬整條流程")
    d.add_argument("--seconds", type=float, default=12)
    add("monitor", cmd_monitor, "只看頭部角度，不連相機", head=True)
    add("calibrate", cmd_calibrate, "用三個動作校正耳機軸向", head=True)
    add("test-camera", cmd_test_camera, "不用耳機，讓雲台右/上各動 10° 再回來", cam=True)
    r = add("run", cmd_run, "開始用頭部控制雲台", head=True, cam=True)
    r.add_argument("--pan-gain", type=float, default=1.0, help="水平倍率")
    r.add_argument("--tilt-gain", type=float, default=1.0, help="俯仰倍率")
    r.add_argument("--reverse-pan", action="store_true", help="左右相反（鏡頭面向自己時使用）")
    r.add_argument("--max-speed", type=float, default=120.0, help="最高轉速，度/秒")
    r.add_argument("--smooth", type=float, default=1.5, help="平滑截止頻率 Hz，越小越穩")
    r.add_argument("--beta", type=float, default=0.08, help="越大，快速轉頭時延遲越低")
    r.add_argument("--deadband", type=float, default=0.3, help="忽略小於此角度的抖動")
    a = p.parse_args()
    if a.cmd == "run" and not (a.max_speed > 0 and a.smooth > 0 and a.beta >= 0 and a.deadband >= 0):
        p.error("--max-speed 與 --smooth 必須大於 0，--beta 與 --deadband 不能是負數")
    try:
        a.fn(a)
    except KeyboardInterrupt:
        print("\n已中止")
    except (CameraError, OSError) as e:
        raise SystemExit(f"\n錯誤：{e}")


if __name__ == "__main__":
    main()
