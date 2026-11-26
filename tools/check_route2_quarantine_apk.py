"""Reject a route-two quarantine artifact unless its framework callbacks only null-check and return.
Usage: python3 tools/check_route2_quarantine_apk.py path/to/Shelf.apk
This conservative allowlist is for this project's current Kotlin/D8 build, not a generic DEX verifier.
"""
from pathlib import Path
from zipfile import ZipFile
import struct, sys

CLASS = 'Ldev/roy/applibrary/AppLibraryModule;'
CALLBACKS = {'onModuleLoaded', 'onPackageReady'}

def inspect(d):
    def u32(p): return struct.unpack_from('<I', d, p)[0]
    def leb(p):
        v = 0
        for shift in range(0, 35, 7):
            b = d[p]; p += 1; v |= (b & 127) << shift
            if b < 128: return v, p
        raise ValueError('invalid uleb')
    def string(i):
        _, p = leb(u32(u32(60) + 4*i)); return d[p:d.index(0,p)].decode(errors='replace')
    def typ(i): return string(u32(u32(68) + 4*i))
    def method(i):
        cls, _, n = struct.unpack_from('<HHI',d,u32(92)+8*i); return typ(cls), string(n)
    for i in range(u32(96)):
        off = u32(100)+32*i
        if typ(u32(off)) != CLASS: continue
        p = u32(off+24); counts = []
        for _ in range(4): n,p = leb(p); counts.append(n)
        for _ in range(sum(counts[:2])): _,p = leb(p); _,p = leb(p)
        found = []
        for n in counts[2:]:
            idx = 0
            for _ in range(n):
                delta,p = leb(p); idx += delta; _,p = leb(p); code,p = leb(p)
                _,name = method(idx)
                if name not in CALLBACKS: continue
                if not code or struct.unpack_from('<H',d,code+6)[0]: raise ValueError(name+' unexpected code/handler')
                words = struct.unpack_from('<'+'H'*u32(code+12),d,code+16)
                j = 0
                while j < len(words):
                    op = words[j]&255
                    if op == 0x1a: j += 2  # const-string (parameter name)
                    elif op == 0x71 and method(words[j+1]) == ('Lkotlin/jvm/internal/Intrinsics;', 'checkNotNullParameter'): j += 3
                    elif words[j] == 0x000e and j == len(words)-1: break  # return-void
                    else: raise ValueError(f'{name}: unexpected opcode 0x{op:02x} at code unit {j}')
                if j != len(words)-1: raise ValueError(name+': no terminal return')
                found.append(name)
        yield found

def entrypoints(archive):
    files = archive.namelist()
    java = 'META-INF/xposed/java_init.list'
    if files.count(java) != 1 or archive.read(java).decode().split() != ['dev.roy.applibrary.AppLibraryModule']:
        raise ValueError('unexpected framework entry point')
    if set(files) & {'META-INF/xposed/native_init.list', 'assets/xposed_init', 'assets/native_init'}:
        raise ValueError('alternate legacy or native framework entry point present')
    dexes = [f for f in files if f.endswith('.dex')]
    if len(dexes) != len(set(dexes)):
        raise ValueError('ambiguous duplicate DEX entries')
    return dexes


def verify(apk):
    with ZipFile(apk) as archive:
        matches = [found for f in entrypoints(archive) for found in inspect(archive.read(f))]
        if len(matches)!=1 or sorted(matches[0]) != sorted(CALLBACKS): raise ValueError('unexpected callback declarations')
    print('OK: packaged entrypoints only check Kotlin parameters and return; no host/framework calls')

if __name__ == '__main__': verify(Path(sys.argv[1]))
