"""Lossless JPEG (ITU T.81, process 14, "LJ92") for compressed DNGs (Compression 7) – reference for
`engine/src/develop/ljpeg.*`.

Decodes SOF3 with 1–4 components, Huffman tables (DHT), predictors 1–7, point transform, restart markers
(DRI/RSTn) and byte stuffing. Result: rows × (width · components), components interleaved per row, the way DNG
stores a tile or a strip.

The encoder serves only test images: fixed, valid code lengths, selectable predictor.
"""

from __future__ import annotations

import numpy as np


class _Bits:
    def __init__(self, data: bytes, pos: int):
        self.d, self.pos, self.acc, self.n = data, pos, 0, 0
        self.marker: int | None = None

    def _fill(self):
        while self.n <= 24:
            b = 0
            if self.marker is None and self.pos < len(self.d):
                b = self.d[self.pos]
                if b == 0xFF:
                    nxt = self.d[self.pos + 1] if self.pos + 1 < len(self.d) else 0
                    if nxt == 0x00:
                        self.pos += 2
                    else:  # marker: deliver zeros from here on
                        self.marker = nxt
                        b = 0
                else:
                    self.pos += 1
            self.acc = (self.acc << 8) | b
            self.n += 8

    def peek(self, k: int) -> int:
        if self.n < k:
            self._fill()
        return (self.acc >> (self.n - k)) & ((1 << k) - 1)

    def skip(self, k: int):
        self.n -= k
        self.acc &= (1 << self.n) - 1

    def get(self, k: int) -> int:
        if k == 0:
            return 0
        v = self.peek(k)
        self.skip(k)
        return v

    def restart(self):
        """After RSTn: discard the bit buffer, skip the marker."""
        self.acc = self.n = 0
        if self.marker is None:  # fill bits not read yet: advance to the marker
            while self.pos + 1 < len(self.d) and not (self.d[self.pos] == 0xFF and 0xD0 <= self.d[self.pos + 1] <= 0xD7):
                self.pos += 1
            self.marker = self.d[self.pos + 1] if self.pos + 1 < len(self.d) else None
        if self.marker is not None and 0xD0 <= self.marker <= 0xD7:
            self.pos += 2
        self.marker = None


def _huffman(counts: list[int], symbols: list[int]) -> dict[tuple[int, int], int]:
    table, code, k = {}, 0, 0
    for length in range(1, 17):
        for _ in range(counts[length - 1]):
            table[(length, code)] = symbols[k]
            code += 1
            k += 1
        code <<= 1
    return table


def _decode_symbol(bits: _Bits, table: dict[tuple[int, int], int]) -> int:
    code = 0
    for length in range(1, 17):
        code = (code << 1) | bits.get(1)
        sym = table.get((length, code))
        if sym is not None:
            return sym
    raise ValueError("LJ92: invalid Huffman code.")


def decode(data: bytes) -> np.ndarray:
    if data[:2] != b"\xff\xd8":
        raise ValueError("LJ92: no SOI.")
    pos, tables, frame, restart = 2, {}, None, 0
    while pos < len(data):
        if data[pos] != 0xFF:
            raise ValueError("LJ92: marker expected.")
        marker = data[pos + 1]
        pos += 2
        if marker in (0xD8, 0x01) or 0xD0 <= marker <= 0xD7:
            continue
        length = int.from_bytes(data[pos : pos + 2], "big")
        seg = data[pos + 2 : pos + length]
        if marker == 0xC4:  # DHT
            i = 0
            while i < len(seg):
                th = seg[i] & 0x0F
                counts = list(seg[i + 1 : i + 17])
                n = sum(counts)
                tables[th] = _huffman(counts, list(seg[i + 17 : i + 17 + n]))
                i += 17 + n
        elif marker == 0xC3:  # SOF3
            precision, rows, cols, nf = seg[0], int.from_bytes(seg[1:3], "big"), int.from_bytes(seg[3:5], "big"), seg[5]
            comps = [seg[6 + 3 * k] for k in range(nf)]
            frame = (precision, rows, cols, comps)
        elif marker in (0xC0, 0xC1, 0xC2, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF):
            raise ValueError("LJ92: only lossless JPEG (SOF3) is supported.")
        elif marker == 0xDD:  # DRI
            restart = int.from_bytes(seg[0:2], "big")
        elif marker == 0xDA:  # SOS
            if frame is None:
                raise ValueError("LJ92: SOS before SOF3.")
            ns = seg[0]
            sel = {seg[1 + 2 * k]: seg[2 + 2 * k] >> 4 for k in range(ns)}
            pred = seg[1 + 2 * ns]
            pt = seg[3 + 2 * ns] & 0x0F
            return _scan(data, pos + length, frame, [tables[sel[c]] for c in frame[3]], pred, pt, restart)
        elif marker == 0xD9:
            break
        pos += length
    raise ValueError("LJ92: no image data.")


def _scan(data, start, frame, huff, pred, pt, restart) -> np.ndarray:
    precision, rows, cols, comps = frame
    nf = len(comps)
    out = np.zeros((rows, cols * nf), dtype=np.int64)
    bits = _Bits(data, start)
    initial = 1 << (precision - pt - 1)
    count = 0
    diffs = [0] * (cols * nf)
    for y in range(rows):
        # Columns at which a restart interval begins in this row (row 0: column 0). From the first on, the rules of
        # the first row apply; every interval starts with the initial value (T.81 H.1.2.1).
        starts = [0] if y == 0 else []
        for x in range(cols):  # Huffman stays serial
            if restart and count and count % restart == 0:
                bits.restart()
                starts.append(x)
            count += 1
            for c in range(nf):
                s = _decode_symbol(bits, huff[c])
                if s == 16:
                    diff = 32768
                else:
                    v = bits.get(s)
                    diff = v - (1 << s) + 1 if s and v < (1 << (s - 1)) else v
                diffs[x * nf + c] = diff
        _predict_row(out, y, np.array(diffs, dtype=np.int64).reshape(cols, nf), starts, pred, nf, initial)
    return (out << pt).astype(np.uint16)


def _predict_row(out: np.ndarray, y: int, d: np.ndarray, starts: list[int], pred: int, nf: int,
                 initial: int) -> None:
    """Prediction of one row, vectorized over the columns (all components at once). Predictors that depend linearly on
    the left neighbor (1, 4, 5) are computed as a cumulative sum: modulo 2¹⁶ this is bit-identical to
    step-by-step masking. starts: ascending columns at which a restart interval begins; before them the
    rules of the following rows apply."""
    mask = (1 << 16) - 1
    cols = d.shape[0]
    row = np.zeros((cols, nf), dtype=np.int64)
    n = starts[0] if starts else cols  # columns with the rules of the following rows
    if n:
        rb = out[y - 1].reshape(cols, nf)[:n]
        rc = np.concatenate([rb[:1], rb[:-1]])  # top left; unused at x = 0
        dn = d[:n]
        if pred == 2:
            row[:n] = rb + dn
        elif pred == 3:
            row[:n] = rc + dn
            row[0] = rb[0] + dn[0]
        elif pred in (1, 4, 5):
            step = dn.copy()
            if pred == 4:
                step[1:] += rb[1:] - rc[1:]
            elif pred == 5:
                step[1:] += (rb[1:] - rc[1:]) >> 1
            step[0] += rb[0]  # x = 0: value from above
            row[:n] = np.cumsum(step, axis=0)
        elif pred in (6, 7):
            row[0] = (rb[0] + dn[0]) & mask
            for x in range(1, n):
                ra = row[x - 1]
                p = rb[x] + ((ra - rc[x]) >> 1) if pred == 6 else (ra + rb[x]) >> 1
                row[x] = (p + dn[x]) & mask
        else:
            raise ValueError(f"LJ92: unknown predictor {pred}.")
        row[:n] &= mask
    for a, b in zip(starts, starts[1:] + [cols]):  # per restart interval: left, the initial value at the start
        step = d[a:b].copy()
        step[0] += initial
        row[a:b] = np.cumsum(step, axis=0) & mask
    out[y] = row.reshape(-1)


# --- Encoder (test images) -----------------------------------------------------------------------------------------

LENGTHS = [2, 3, 3, 3, 3, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15]  # Kraft sum < 1, 18 slots


def encode(img: np.ndarray, components: int = 2, predictor: int = 1, precision: int = 16,
           restart_rows: int = 0, restart_interval: int = 0) -> bytes:
    """img: rows × (width · components), uint16. One Huffman table for all components. Restart every
    restart_rows rows or every restart_interval pixels (also in the middle of a row)."""
    rows, total = img.shape
    cols = total // components
    interval = restart_interval or restart_rows * cols
    a = img.astype(np.int64)
    diffs = np.zeros_like(a)
    initial = 1 << (precision - 1)
    first = 0
    for y in range(rows):
        for x in range(cols):
            begins = interval and (y * cols + x) % interval == 0
            if begins:
                first = y
            for c in range(components):
                i = x * components + c
                if y == first and (begins or (y == 0 and x == 0)):
                    p = initial
                elif y == first:
                    p = a[y, i - components]
                elif x == 0:
                    p = a[y - 1, i]
                else:
                    ra, rb, rc = a[y, i - components], a[y - 1, i], a[y - 1, i - components]
                    p = {1: ra, 2: rb, 3: rc, 4: ra + rb - rc, 5: ra + ((rb - rc) >> 1), 6: rb + ((ra - rc) >> 1),
                         7: (ra + rb) >> 1}[predictor]
                d = (a[y, i] - p) & 0xFFFF
                diffs[y, i] = d - 65536 if d >= 32768 else d
    ssss = np.where(diffs == 0, 0, np.ceil(np.log2(np.abs(diffs) + 1)).astype(int))
    ssss = np.where(diffs == -32768, 16, ssss)
    freq = np.bincount(ssss.ravel(), minlength=17)
    order = sorted(range(17), key=lambda s: (-freq[s], s))
    symbols = sorted(order, key=lambda s: LENGTHS[order.index(s)])
    sizes = {s: LENGTHS[order.index(s)] for s in range(17)}
    counts = [0] * 16
    for s in symbols:
        counts[sizes[s] - 1] += 1
    codes, code, prev = {}, 0, 0
    for s in symbols:
        code <<= sizes[s] - prev
        prev = sizes[s]
        codes[s] = code
        code += 1
    out = bytearray(b"\xff\xd8")
    out += b"\xff\xc4" + (2 + 17 + 17).to_bytes(2, "big") + bytes([0x00]) + bytes(counts) + bytes(symbols)
    sof = bytes([precision]) + rows.to_bytes(2, "big") + cols.to_bytes(2, "big") + bytes([components])
    for c in range(components):
        sof += bytes([c + 1, 0x11, 0])
    out += b"\xff\xc3" + (2 + len(sof)).to_bytes(2, "big") + sof
    if interval:
        out += b"\xff\xdd" + (4).to_bytes(2, "big") + interval.to_bytes(2, "big")
    sos = bytes([components]) + b"".join(bytes([c + 1, 0x00]) for c in range(components)) + bytes([predictor, 0, 0])
    out += b"\xff\xda" + (2 + len(sos)).to_bytes(2, "big") + sos
    acc, n, rst = 0, 0, 0

    def flush_bits(final: bool):
        nonlocal acc, n
        while n >= 8:
            b = (acc >> (n - 8)) & 0xFF
            out.append(b)
            if b == 0xFF:
                out.append(0)
            n -= 8
        if final and n:
            b = ((acc << (8 - n)) | ((1 << (8 - n)) - 1)) & 0xFF
            out.append(b)
            if b == 0xFF:
                out.append(0)
            n = 0
        acc &= (1 << n) - 1

    for y in range(rows):
        for i in range(total):
            k = y * cols + i // components
            if interval and k and i % components == 0 and k % interval == 0:
                flush_bits(True)
                out += bytes([0xFF, 0xD0 + (rst % 8)])
                rst += 1
            s = int(ssss[y, i])
            acc = (acc << sizes[s]) | codes[s]
            n += sizes[s]
            if 0 < s < 16:
                d = int(diffs[y, i])
                v = d if d > 0 else d - 1 + (1 << s)
                acc = (acc << s) | (v & ((1 << s) - 1))
                n += s
            flush_bits(False)
    flush_bits(True)
    out += b"\xff\xd9"
    return bytes(out)
