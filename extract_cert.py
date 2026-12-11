#!/usr/bin/env python3
"""Extract X.509 signer certificates from an APK's v2/v3 signing block."""
import struct, sys

def eocd_offset(data):
    # End of Central Directory record signature 0x06054b50
    idx = data.rfind(b'\x50\x4b\x05\x06')
    if idx < 0:
        raise SystemExit("EOCD not found")
    return idx

def u32(b, o): return struct.unpack_from('<I', b, o)[0]
def u64(b, o): return struct.unpack_from('<Q', b, o)[0]

def extract_certs(apk_path):
    with open(apk_path, 'rb') as f:
        data = f.read()
    eocd = eocd_offset(data)
    cd_off = u32(data, eocd + 16)
    # footer size + magic just before CD
    magic = data[cd_off-16:cd_off]
    if magic != b'APK Sig Block 42':
        raise SystemExit("No APK signing block found (magic=%r)" % magic)
    block_size = u64(data, cd_off - 24)
    block_start = cd_off - block_size - 8
    # walk pairs: [u64 size][u32 id][value]
    off = block_start + 8
    pairs = {}
    end = cd_off - 24
    while off < end:
        size = u64(data, off)
        pid = u32(data, off + 8)
        val = data[off + 12: off + 8 + size]
        pairs.setdefault(pid, val)
        off += 8 + size
    certs = {}
    print("signing block pair IDs:", [hex(k) for k in pairs])
    for pid, name in ((0x7109871a, 'v2'), (0xf05368c0, 'v3'), (0x1b93ad61, 'v3.1')):
        if pid in pairs:
            v = pairs[pid]
            # signed data: [u32 len][signed-data blob][u32 len][signatures][u32 len]publickey
            # signed-data blob: [u32 len] digests, [u32 len] certificates, [u32 len] attributes
            try:
                o = 0
                seq = u32(v, o); o += 4        # signer sequence length
                signer = u32(v, o); o += 4     # first signer length
                n = u32(v, o); o += 4 + n      # digests
                print(f"{name}: len(v)={len(v)} seq={seq} signer={signer} digests_len={n}")
                n = u32(v, o)                  # certificates seq length
                o += 4
                print(f"{name}: certseq_len={n}")
                seq_end = o + n
                cert_list = []
                while o < seq_end:
                    cl = u32(v, o); o += 4
                    cert_list.append(v[o:o+cl]); o += cl
                certs[name] = cert_list
            except Exception as e:
                print(f"{name} parse failed: {e}")
    return certs

if __name__ == '__main__':
    apk = sys.argv[1]
    res = extract_certs(apk)
    for scheme, cl in res.items():
        print(f"{scheme}: {len(cl)} cert(s)")
        for i, c in enumerate(cl):
            out = sys.argv[2] if len(sys.argv) > 2 else f"orig_cert_{scheme}_{i}.der"
            with open(out, 'wb') as f:
                f.write(c)
            print(f"  wrote {out} ({len(c)} bytes)")
        break  # only first scheme (v2 preferred by insertion order)
