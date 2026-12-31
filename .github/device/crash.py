#!/usr/bin/env python3
"""crash.py <folder>   says of every crash dump of the emulator which signal ended it, in which thread and in which library. Only names and offsets, never memory."""
import glob
import struct
import sys

for path in sorted(glob.glob(sys.argv[1] + "/**/*.dmp", recursive=True)):
    d = open(path, "rb").read()
    u32 = lambda at: struct.unpack_from("<I", d, at)[0]
    u64 = lambda at: struct.unpack_from("<Q", d, at)[0]
    text = lambda at: d[at + 4:at + 4 + u32(at)].decode("utf-16-le", "replace")
    print("==", path.rsplit("/", 2)[-2] + "/" + path.rsplit("/", 1)[-1], len(d), "bytes")
    if d[:4] != b"MDMP":
        print("not a dump")
        continue
    streams = {}
    for n in range(u32(8)):
        kind, size, at = struct.unpack_from("<III", d, u32(12) + 12 * n)
        streams[kind] = at
    modules = []
    if 4 in streams:
        for n in range(u32(streams[4])):
            at = streams[4] + 4 + 108 * n
            modules.append((u64(at), u32(at + 8), text(u32(at + 20)).rsplit("/", 1)[-1]))

    def where(address):
        for base, size, name in modules:
            if base <= address < base + size:
                return f"{name}+0x{address - base:x}"

    names = {}
    if 24 in streams:
        for n in range(u32(streams[24])):
            at = streams[24] + 4 + 12 * n
            names[u32(at)] = text(u64(at + 4))
    if 6 not in streams:
        print("no exception in it")
        continue
    at = streams[6]
    thread, signal, code, address = u32(at), u32(at + 8), u32(at + 12), u64(at + 24)
    rip = u64(u32(at + 164) + 0xF8)
    print(f"signal {signal} (code {code}) at address 0x{address:x}, thread {names.get(thread, '?')!r}, instruction in {where(rip) or 'code outside every library, so made while running'}")
    if 3 in streams:
        for n in range(u32(streams[3])):
            t = streams[3] + 4 + 48 * n
            if u32(t) == thread:
                size, raw = u32(t + 32), u32(t + 36)
                calls = [w for w in (where(u64(raw + k)) for k in range(0, min(size, 1 << 16) - 7, 8)) if w]
                print("on its stack:", *calls[:40], sep="\n  ")
