"""Baseline JPEG decoder (sequential, Huffman, 8 bit) for lossy DNGs (compression 34892, 04 §3).

Reference for `engine/src/develop/jpegdec.cpp`. Computes in integers like libjpeg (6b or libjpeg-turbo) and is
therefore bit-identical with common decoders (test against Pillow):

- inverse DCT "ISLOW" (jidctint.c: CONST_BITS 13, PASS1_BITS 2, shortcut for columns or rows without AC)
- chroma components upsampled "fancy" (jdsample.c: h2v1, h1v2, h2v2 triangular with libjpeg rounding, otherwise
  repeated), edges repeated, only over the actual width or height of the component
- YCbCr → RGB with the tables from jdcolor.c (16-bit fixed point); no conversion for one component or
  when an APP14 marker reports "transform = 0"

Supported: SOF0/SOF1, DHT, DQT (8/16 bit), DRI with restart markers, multiple scans (interleaved or per
component), 1–4 components, sampling factors 1–4. Not supported: progressive, arithmetic, 12 bit.
"""

from __future__ import annotations

import numpy as np

ZIGZAG = np.array([0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5, 12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13,
                   6, 7, 14, 21, 28, 35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51, 58, 59, 52, 45,
                   38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63])

CONST_BITS, PASS1_BITS = 13, 2
F0298, F0390, F0541, F0765 = 2446, 3196, 4433, 6270
F0899, F1175, F1501, F1847 = 7373, 9633, 12299, 15137
F1961, F2053, F2562, F3072 = 16069, 16819, 20995, 25172


def _descale(x, n):
    return (x + (1 << (n - 1))) >> n


def idct_islow(coef: np.ndarray, q: np.ndarray) -> np.ndarray:
    """Blocks (N, 64, natural order) with quantization q (64) → samples (N, 8, 8), 0 … 255."""
    c = coef.reshape(-1, 8, 8).astype(np.int64) * q.reshape(8, 8).astype(np.int64)
    ws = np.empty_like(c)

    def butterfly(v0, v1, v2, v3, v4, v5, v6, v7, even_shift):
        z1 = (v2 + v6) * F0541
        tmp2 = z1 + v6 * (-F1847)
        tmp3 = z1 + v2 * F0765
        tmp0 = (v0 + v4) << CONST_BITS
        tmp1 = (v0 - v4) << CONST_BITS
        tmp10, tmp13, tmp11, tmp12 = tmp0 + tmp3, tmp0 - tmp3, tmp1 + tmp2, tmp1 - tmp2
        t0, t1, t2, t3 = v7, v5, v3, v1
        z1, z2, z3, z4 = t0 + t3, t1 + t2, t0 + t2, t1 + t3
        z5 = (z3 + z4) * F1175
        t0, t1, t2, t3 = t0 * F0298, t1 * F2053, t2 * F3072, t3 * F1501
        z1, z2, z3, z4 = z1 * (-F0899), z2 * (-F2562), z3 * (-F1961), z4 * (-F0390)
        z3 = z3 + z5
        z4 = z4 + z5
        t0 = t0 + z1 + z3
        t1 = t1 + z2 + z4
        t2 = t2 + z2 + z3
        t3 = t3 + z1 + z4
        s = even_shift
        return [_descale(tmp10 + t3, s), _descale(tmp11 + t2, s), _descale(tmp12 + t1, s), _descale(tmp13 + t0, s),
                _descale(tmp13 - t0, s), _descale(tmp12 - t1, s), _descale(tmp11 - t2, s), _descale(tmp10 - t3, s)]

    # Pass 1: columns (index [n, row, column]); without AC: DC << PASS1_BITS
    col = [c[:, k, :] for k in range(8)]
    res = butterfly(*col, CONST_BITS - PASS1_BITS)
    no_ac = np.all(c[:, 1:, :] == 0, axis=1)  # (N, 8) per column
    for k in range(8):
        ws[:, k, :] = np.where(no_ac, c[:, 0, :] << PASS1_BITS, res[k])
    # Pass 2: rows
    row = [ws[:, :, k] for k in range(8)]
    res = butterfly(*row, CONST_BITS + PASS1_BITS + 3)
    no_ac = np.all(ws[:, :, 1:] == 0, axis=2)  # (N, 8) per row
    out = np.empty_like(c)
    for k in range(8):
        out[:, :, k] = np.where(no_ac, _descale(ws[:, :, 0], PASS1_BITS + 3), res[k])
    return np.clip(out + 128, 0, 255).astype(np.uint8)


class _Bits:
    def __init__(self, data: bytes, pos: int):
        self.d, self.p, self.acc, self.n = data, pos, 0, 0

    def _fill(self):
        while self.n <= 24:
            b = 0
            if self.p < len(self.d):
                b = self.d[self.p]
                if b == 0xFF:
                    nxt = self.d[self.p + 1] if self.p + 1 < len(self.d) else 0
                    if nxt == 0x00:
                        self.p += 2
                    else:
                        b = 0  # marker: pad with zeros (like libjpeg)
                else:
                    self.p += 1
            self.acc = (self.acc << 8) | b
            self.n += 8

    def bits(self, k: int) -> int:
        if k == 0:
            return 0
        if self.n < k:
            self._fill()
        self.n -= k
        return (self.acc >> self.n) & ((1 << k) - 1)

    def huff(self, table) -> int:
        code, length = 0, 0
        lookup, maxcode = table
        while True:
            code = (code << 1) | self.bits(1)
            length += 1
            if length > 16:
                raise ValueError("JPEG: invalid Huffman code")
            if code <= maxcode[length]:
                return lookup[(length, code)]

    def restart(self):
        """At the restart marker: discard the bit buffer, skip the marker."""
        self.acc = self.n = 0
        while self.p + 1 < len(self.d) and not (self.d[self.p] == 0xFF and 0xD0 <= self.d[self.p + 1] <= 0xD7):
            self.p += 1
        self.p += 2


def _huff_table(counts, symbols):
    lookup, maxcode = {}, [-1] * 17
    code, k = 0, 0
    for length in range(1, 17):
        for _ in range(counts[length - 1]):
            lookup[(length, code)] = symbols[k]
            code += 1
            k += 1
        maxcode[length] = code - 1 if counts[length - 1] else -1
        code <<= 1
    return lookup, maxcode


def _extend(v: int, s: int) -> int:
    return v - (1 << s) + 1 if s and v < (1 << (s - 1)) else v


def decode_coefficients(data: bytes):
    """Header and entropy decoding: (components, width, height, APP14 transform). Component =
    dict(id, h, v, q, coef (BlocksY, BlocksX, 64) natural order, without dequantization)."""
    if data[:2] != b"\xff\xd8":
        raise ValueError("JPEG: no SOI")
    pos = 2
    qt, dc, ac = {}, {}, {}
    comps, width, height, restart, transform = [], 0, 0, 0, None
    hmax = vmax = 1
    while pos < len(data):
        if data[pos] != 0xFF:
            pos += 1
            continue
        marker = data[pos + 1]
        pos += 2
        if marker in (0xD8, 0x01) or 0xD0 <= marker <= 0xD7:
            continue
        if marker == 0xD9:
            break
        length = (data[pos] << 8) | data[pos + 1]
        seg = data[pos + 2 : pos + length]
        if marker in (0xC0, 0xC1):
            if seg[0] != 8:
                raise ValueError("JPEG: 8 bit only")
            height, width = (seg[1] << 8) | seg[2], (seg[3] << 8) | seg[4]
            for i in range(seg[5]):
                cid, hv, tq = seg[6 + 3 * i : 9 + 3 * i]
                comps.append({"id": cid, "h": hv >> 4, "v": hv & 15, "tq": tq})
            hmax = max(c["h"] for c in comps)
            vmax = max(c["v"] for c in comps)
            mcux, mcuy = -(-width // (8 * hmax)), -(-height // (8 * vmax))
            for c in comps:
                c["bx"], c["by"] = mcux * c["h"], mcuy * c["v"]
                c["coef"] = np.zeros((c["by"], c["bx"], 64), dtype=np.int32)
                c["w"] = -(-width * c["h"] // hmax)  # actual size of the component
                c["hgt"] = -(-height * c["v"] // vmax)
        elif marker in (0xC2, 0xC3) or 0xC5 <= marker <= 0xCF and marker not in (0xC8, 0xCC):
            raise ValueError("JPEG: only sequential baseline JPEG with Huffman")
        elif marker == 0xC4:
            p = 0
            while p < len(seg):
                tc, th = seg[p] >> 4, seg[p] & 15
                counts = list(seg[p + 1 : p + 17])
                n = sum(counts)
                (dc if tc == 0 else ac)[th] = _huff_table(counts, list(seg[p + 17 : p + 17 + n]))
                p += 17 + n
        elif marker == 0xDB:
            p = 0
            while p < len(seg):
                pq, tq = seg[p] >> 4, seg[p] & 15
                if pq:
                    vals = [(seg[p + 1 + 2 * i] << 8) | seg[p + 2 + 2 * i] for i in range(64)]
                    p += 129
                else:
                    vals = list(seg[p + 1 : p + 65])
                    p += 65
                q = np.zeros(64, dtype=np.int32)
                q[ZIGZAG] = vals
                qt[tq] = q
        elif marker == 0xDD:
            restart = (seg[0] << 8) | seg[1]
        elif marker == 0xEE and seg[:5] == b"Adobe" and len(seg) >= 12:
            transform = seg[11]
        elif marker == 0xDA:
            ns = seg[0]
            scomp = []
            for i in range(ns):
                cid, t = seg[1 + 2 * i], seg[2 + 2 * i]
                c = next(cc for cc in comps if cc["id"] == cid)
                scomp.append((c, dc[t >> 4], ac[t & 15]))
            pos = pos + length
            pos = _decode_scan(data, pos, scomp, width, height, hmax, vmax, restart)
            continue
        pos += length
    for c in comps:
        c["q"] = qt[c["tq"]]
    return comps, width, height, transform


def _decode_scan(data, pos, scomp, width, height, hmax, vmax, restart) -> int:
    bits = _Bits(data, pos)
    pred = [0] * len(scomp)

    def block(k, out):
        c, dct, act = scomp[k]
        s = bits.huff(dct)
        pred[k] += _extend(bits.bits(s), s)
        out[0] = pred[k]
        i = 1
        while i < 64:
            rs = bits.huff(act)
            r, s = rs >> 4, rs & 15
            if s == 0:
                if r != 15:
                    break
                i += 16
                continue
            i += r
            out[ZIGZAG[i]] = _extend(bits.bits(s), s)
            i += 1

    if len(scomp) == 1:  # not interleaved: blocks over the actual size of the component
        c = scomp[0][0]
        nbx, nby = -(-c["w"] // 8), -(-c["hgt"] // 8)
        units = [(by, bx) for by in range(nby) for bx in range(nbx)]
        for n, (by, bx) in enumerate(units):
            if restart and n and n % restart == 0:
                bits.restart()
                pred[0] = 0
            block(0, c["coef"][by, bx])
    else:
        mcux, mcuy = -(-width // (8 * hmax)), -(-height // (8 * vmax))
        for n in range(mcux * mcuy):
            if restart and n and n % restart == 0:
                bits.restart()
                pred = [0] * len(scomp)
            my, mx = divmod(n, mcux)
            for k, (c, _d, _a) in enumerate(scomp):
                for v in range(c["v"]):
                    for h in range(c["h"]):
                        block(k, c["coef"][my * c["v"] + v, mx * c["h"] + h])
    # Position after the entropy data: next marker that is not a restart
    p = bits.p
    while p + 1 < len(data) and not (data[p] == 0xFF and data[p + 1] not in (0x00,) and not 0xD0 <= data[p + 1] <= 0xD7):
        p += 1
    return p


def _upsample(plane: np.ndarray, fh: int, fv: int) -> np.ndarray:
    """Upsample like libjpeg (jdsample.c); plane in the actual size of the component."""
    p = plane.astype(np.int32)
    if (fh, fv) == (1, 1):
        return p
    if (fh, fv) == (2, 1):
        return _h2v1(p)
    if (fh, fv) == (1, 2):
        up, dn = np.vstack([p[:1], p[:-1]]), np.vstack([p[1:], p[-1:]])
        out = np.empty((2 * p.shape[0], p.shape[1]), np.int32)
        out[0::2] = (3 * p + up + 1) >> 2
        out[1::2] = (3 * p + dn + 2) >> 2
        return out
    if (fh, fv) == (2, 2):
        up, dn = np.vstack([p[:1], p[:-1]]), np.vstack([p[1:], p[-1:]])
        out = np.empty((2 * p.shape[0], 2 * p.shape[1]), np.int32)
        for v, other in ((0, up), (1, dn)):
            cs = 3 * p + other  # column sums
            left = np.hstack([cs[:, :1], cs[:, :-1]])
            right = np.hstack([cs[:, 1:], cs[:, -1:]])
            even = (3 * cs + left + 8) >> 4
            odd = (3 * cs + right + 7) >> 4
            even[:, 0] = (4 * cs[:, 0] + 8) >> 4
            odd[:, -1] = (4 * cs[:, -1] + 7) >> 4
            out[v::2, 0::2] = even
            out[v::2, 1::2] = odd
        return out
    return np.repeat(np.repeat(p, fv, axis=0), fh, axis=1)


def _h2v1(p: np.ndarray) -> np.ndarray:
    left = np.hstack([p[:, :1], p[:, :-1]])
    right = np.hstack([p[:, 1:], p[:, -1:]])
    out = np.empty((p.shape[0], 2 * p.shape[1]), np.int32)
    out[:, 0::2] = (3 * p + left + 1) >> 2
    out[:, 1::2] = (3 * p + right + 2) >> 2
    out[:, 0] = p[:, 0]
    out[:, -1] = p[:, -1]
    return out


def _ycc_tables():
    x = np.arange(256, dtype=np.int64) - 128
    fix = lambda v: int(v * (1 << 16) + 0.5)  # noqa: E731
    cr_r = (fix(1.40200) * x + (1 << 15)) >> 16
    cb_b = (fix(1.77200) * x + (1 << 15)) >> 16
    cr_g = -fix(0.71414) * x
    cb_g = -fix(0.34414) * x + (1 << 15)
    return cr_r, cb_b, cr_g, cb_g


def decode(data: bytes) -> np.ndarray:
    """JPEG → uint8 (H, W, components)."""
    comps, width, height, transform = decode_coefficients(data)
    hmax = max(c["h"] for c in comps)
    vmax = max(c["v"] for c in comps)
    planes = []
    for c in comps:
        by, bx = c["coef"].shape[:2]
        blocks = idct_islow(c["coef"].reshape(-1, 64), c["q"]).reshape(by, bx, 8, 8)
        plane = blocks.transpose(0, 2, 1, 3).reshape(by * 8, bx * 8)[: c["hgt"], : c["w"]]
        up = _upsample(plane, hmax // c["h"], vmax // c["v"])
        planes.append(up[:height, :width])
    if len(comps) == 3 and transform != 0:
        y, cb, cr = (p.astype(np.int64) for p in planes)
        cr_r, cb_b, cr_g, cb_g = _ycc_tables()
        r = y + cr_r[cr]
        g = y + ((cb_g[cb] + cr_g[cr]) >> 16)
        b = y + cb_b[cb]
        planes = [r, g, b]
    return np.clip(np.stack(planes, axis=-1), 0, 255).astype(np.uint8)
