"""用藍牙喚醒相機 Wi-Fi 並讀出名稱與密碼（選用，需要 bleak）。"""
# 移植並改寫自 OpenCine / OpenPocketCine（Copyright 2026 Erik Sutton and OpenPocketCine contributors，Apache-2.0），見 NOTICE。
from __future__ import annotations

import asyncio
import threading
from typing import Callable

from . import duml

FFF4 = "0000fff4-0000-1000-8000-00805f9b34fb"
FFF5 = "0000fff5-0000-1000-8000-00805f9b34fb"
DJI_IDS = (0x08AA, 0xF7AA)


class BleError(Exception):
    pass


class _Link:
    def __init__(self, client):
        self.client, self.buf, self.inbox = client, {}, asyncio.Queue()

    def notified(self, char, data: bytearray) -> None:
        # 一個 DUML 封包可能分成好幾個通知。
        b = self.buf.get(char.uuid, b"") + bytes(data)
        while (i := b.find(0x55)) >= 0:
            b = b[i:]
            if len(b) < 4:
                break
            total = b[1] | (b[2] & 3) << 8
            if b[2] >> 2 != 1 or total < 13 or duml.crc8(b[:3]) != b[3]:
                b = b[1:]
                continue
            if len(b) < total:
                break
            for f in duml.scan_frames(b[:total])[:1]:
                self.inbox.put_nowait(f)
            b = b[total:]
        else:
            b = b""
        self.buf[char.uuid] = b

    async def send(self, f: duml.Frame) -> None:
        await self.client.write_gatt_char(FFF5, f.encode(), response=False)
        await asyncio.sleep(0.12)  # 連續寫入會被相機丟掉

    async def wait(self, *keys: tuple[int, int], timeout: float) -> duml.Frame:
        async with asyncio.timeout(timeout):
            while True:
                f = await self.inbox.get()
                if f.key == (7, 0x46) and f.flags & 0x40 and not f.flags & 0x80:
                    await self.send(duml.Frame(duml.RX_WIFI, 7, 0x46, b"\0", duml.RESPONSE, f.seq))
                if f.key in keys:
                    return f

    async def wifi_string(self, cmd: int) -> str:
        for _ in range(8):  # 熱點還沒起來時會回空字串
            await self.send(duml.Frame(duml.RX_WIFI, 7, cmd, seq=0x8000 | cmd))
            try:
                f = await self.wait((7, cmd), timeout=3)
                if f.payload[:1] == b"\0" and (s := duml.unpack_status_string(f.payload)):
                    return s
            except TimeoutError:
                pass
            await asyncio.sleep(0.5)
        raise BleError("相機沒有給 Wi-Fi 資訊。請關閉手機上的 DJI Mimo，重新開機後再試。")


async def session(on_ready: Callable[[str, str], None], stop: threading.Event,
                  log: Callable[[str], None] = print) -> None:
    try:
        from bleak import BleakClient, BleakScanner
    except ImportError as e:
        raise BleError("需要 bleak：請執行 pip install bleak") from e

    def is_pocket(dev, adv) -> bool:
        name = (adv.local_name or dev.name or "").lower()
        return any(i in adv.manufacturer_data for i in DJI_IDS) or "pocket" in name or "osmo" in name

    log("正在用藍牙尋找相機…")
    dev = await BleakScanner.find_device_by_filter(is_pocket, timeout=20)
    if dev is None:
        raise BleError("找不到相機。請開機、靠近電腦，並關閉手機上的 DJI Mimo。")
    log(f"找到 {dev.name or dev.address}，連線中…")
    async with BleakClient(dev) as client:
        link = _Link(client)
        await client.start_notify(FFF4, link.notified)
        try:
            await client.start_notify(FFF5, link.notified)
        except Exception:  # 有些機型的 fff5 不支援通知
            pass
        await client.write_gatt_char(FFF4, b"\x01\x00", response=True)
        await link.send(duml.Frame(duml.RX_SESSION, 0, 0x2B, b"\x04\0", seq=0x802B))
        await link.send(duml.set_pairing_pin())
        log("若相機螢幕出現配對要求，請按同意。")
        f = await link.wait((7, 0x45), (7, 0x46), timeout=90)
        if f.key == (7, 0x45) and len(f.payload) >= 2:
            if f.payload[1] == 6:
                raise BleError("相機暫時拒絕配對，請等幾秒再試。")
            if f.payload[1] == 2:
                await link.wait((7, 0x46), timeout=90)
        await link.send(duml.Frame(duml.RX_1C, 0x53, 0x10, bytes(4), seq=0x8053))
        try:
            await link.wait((0x53, 0x10), timeout=2)
        except TimeoutError:
            pass
        await asyncio.sleep(0.6)
        on_ready(await link.wifi_string(0x07), await link.wifi_string(0x0E))
        while not stop.is_set() and client.is_connected:
            await link.send(duml.Frame(duml.RX_SESSION, 0, 0x2B, b"\x01\x01", seq=0x802B))
            await asyncio.sleep(0.9)
