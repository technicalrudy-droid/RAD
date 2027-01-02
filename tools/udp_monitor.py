#!/usr/bin/env python3
"""Headless RAD UDP control packet monitor and test injector (stdlib only).

Listens on UDP port 45678 and decodes both v1 (0x51, 16 B) and v2 (0x52, 24 B) packets.
Channel and sender IDs are unsigned 1-byte generic slots (`0..255`).
"""

import argparse
import hashlib
import hmac
import secrets
import socket
import struct
import sys
import time

CONTROL_PORT = 45678
MAGIC_V1 = 0x51
MAGIC_V2 = 0x52
MSG_TYPES = {1: "PING", 2: "ACK", 3: "STOP"}


def format_channel(ch_id: int) -> str:
    return "ALL" if ch_id == 0 else f"CH{ch_id}"


def format_sender(sender_id: int) -> str:
    return f"ID{sender_id}"


def derive_key(psk: str) -> bytes:
    return hashlib.sha256(f"squadping-v2:{psk.strip()}".encode("utf-8")).digest()


def compute_v2_tag(frame_prefix: bytes, psk: str) -> bytes:
    signed = bytearray(frame_prefix[:20])
    signed[1] &= 0x0F  # Zero mutable TTL nibble before HMAC
    return hmac.new(derive_key(psk), bytes(signed), hashlib.sha256).digest()[:4]


def encode_control(msg_type: int, channel: int, sender: int, ttl: int, psk: str) -> bytes:
    packet_id = secrets.randbits(64) or 1
    uuid_hash = secrets.randbits(32) or 1
    byte1 = ((ttl & 0x07) << 4) | (msg_type & 0x0F)
    ch_b = channel & 0xFF
    sid_b = sender & 0xFF
    if psk:
        epoch_sec = int(time.time()) & 0xFFFFFFFF
        prefix = struct.pack(">BBBBQII", MAGIC_V2, byte1, ch_b, sid_b, packet_id, uuid_hash, epoch_sec)
        return prefix + compute_v2_tag(prefix, psk)
    return struct.pack(">BBBBQI", MAGIC_V1, byte1, ch_b, sid_b, packet_id, uuid_hash)


def decode_control(data: bytes, psk: str, max_skew: int = 120) -> str:
    if not data:
        return "DROP empty"
    magic = data[0]
    if psk and magic != MAGIC_V2:
        return f"DROP downgrade magic=0x{magic:02X} len={len(data)}"
    if not psk and magic != MAGIC_V1:
        return f"DROP magic=0x{magic:02X} len={len(data)}"

    if magic == MAGIC_V1:
        if len(data) != 16:
            return f"DROP bad-v1-len={len(data)}"
        _, b1, ch, sid, pid, uh = struct.unpack(">BBBBQI", data)
        version, extra = "v1", ""
    else:
        if len(data) != 24:
            return f"DROP bad-v2-len={len(data)}"
        _, b1, ch, sid, pid, uh, ts = struct.unpack(">BBBBQII", data[:20])
        tag_ok = hmac.compare_digest(compute_v2_tag(data[:20], psk), data[20:24])
        skew = int(time.time()) - ts
        if abs(skew) > max_skew:
            return f"DROP stale-v2 skew={skew}s tag_ok={tag_ok}"
        if not tag_ok:
            return f"DROP bad-hmac skew={skew}s"
        version, extra = "v2", f" ts={ts} skew={skew:+d}s hmac=OK"

    ttl, mtype = (b1 >> 4) & 0x0F, b1 & 0x0F
    if ttl > 7 or mtype not in MSG_TYPES:
        return f"DROP invalid-fields ttl={ttl} type={mtype} ch={ch} sender={sid}"
    return (
        f"[{version}] {MSG_TYPES[mtype]:4s} ch={format_channel(ch):5s} "
        f"from={format_sender(sid):5s} ttl={ttl} id=0x{pid:016X} uuid=0x{uh:08X}{extra}"
    )


def main() -> int:
    ap = argparse.ArgumentParser(description="RAD UDP control monitor")
    ap.add_argument("--port", type=int, default=CONTROL_PORT)
    ap.add_argument("--psk", default="", help="Optional shared PSK for v2 HMAC auth")
    ap.add_argument("--max-skew", type=int, default=120)
    ap.add_argument("--send-ping", action="store_true", help="Broadcast one test PING and exit")
    ap.add_argument("--target", default="255.255.255.255", help="Destination IP for --send-ping")
    ap.add_argument("--channel", type=int, default=0, help="Channel byte 0..255 (0=ALL)")
    ap.add_argument("--sender", type=int, default=2, help="Sender ID byte 0..255 (default ID2)")
    args = ap.parse_args()

    if args.send_ping:
        payload = encode_control(1, args.channel, args.sender, 3, args.psk)
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
            s.sendto(payload, (args.target, args.port))
        print(f"Sent {len(payload)}B PING ({format_channel(args.channel)} from {format_sender(args.sender)}) to {args.target}:{args.port} ({'v2' if args.psk else 'v1'})")
        return 0

    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s.bind(("0.0.0.0", args.port))
        mode = "v2 HMAC" if args.psk else "v1 unsigned"
        print(f"Listening on UDP 0.0.0.0:{args.port} ({mode})...")
        try:
            while True:
                data, addr = s.recvfrom(256)
                print(f"{time.strftime('%H:%M:%S')} {addr[0]}:{addr[1]} -> {decode_control(data, args.psk, args.max_skew)}")
        except KeyboardInterrupt:
            print("\nStopped.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
