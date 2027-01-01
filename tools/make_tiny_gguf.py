#!/usr/bin/env python3
"""Generate tiny GGUF test fixtures + NumPy reference outputs.

These fixtures are hand-built (no external model downloads) so the Kotlin
GGUF parser, quantization kernels, tokenizer and inference engine can be
verified end-to-end against an independent NumPy implementation.

Fixture A: llama arch, SentencePiece-style tokenizer, all-F32 weights,
           tied embeddings.
Fixture B: qwen2 arch (GQA + QKV biases), GPT-2 byte-level BPE tokenizer,
           mixed quantized weights (Q8_0/Q4_K/Q4_0/Q6_K/Q5_K/Q5_0/F32).

The reference forward pass runs on the *dequantized* weights decoded from
the exact bytes written to disk, following the ggml block layouts.
Run:  python3 tools/make_tiny_gguf.py
Outputs fixtures into app/src/test/resources/fixtures/ and prints the
expected token ids / logits that the Kotlin tests assert.
"""
import json
import struct
import sys
from pathlib import Path

import numpy as np

OUT_DIR = Path(__file__).resolve().parent.parent / "app/src/test/resources/fixtures"

# ---------------------------------------------------------------------------
# GGUF types
# ---------------------------------------------------------------------------
class GT:
    UINT8, INT8, UINT16, INT16, UINT32, INT32, FLOAT32, BOOL, STRING, ARRAY, UINT64, INT64, FLOAT64 = range(13)

# ggml tensor types we emit
T_F32, T_F16, T_Q4_0, T_Q4_1, T_Q5_0, T_Q5_1, T_Q8_0 = 0, 1, 2, 3, 6, 7, 8
T_Q4_K, T_Q5_K, T_Q6_K = 12, 13, 14

TYPE_NAMES = {0: "F32", 1: "F16", 2: "Q4_0", 3: "Q4_1", 6: "Q5_0", 7: "Q5_1",
              8: "Q8_0", 12: "Q4_K", 13: "Q5_K", 14: "Q6_K"}


def f16(x: float) -> bytes:
    return np.array([x], dtype=np.float16).tobytes()


def from_f16(b: bytes) -> float:
    return float(np.frombuffer(b, dtype=np.float16)[0])


class GgufWriter:
    def __init__(self, alignment=32):
        self.alignment = alignment
        self.kv = []        # (key, gguf_value_type, python value)
        self.tensors = []   # (name, dims(file order), ggml_type, data bytes)

    def add(self, key, value):
        if isinstance(value, bool):
            t = GT.BOOL
        elif isinstance(value, str):
            t = GT.STRING
        elif isinstance(value, float):
            t = GT.FLOAT32
        elif isinstance(value, int):
            t = GT.UINT32
        elif isinstance(value, list):
            t = GT.ARRAY
        else:
            raise TypeError(key)
        self.kv.append((key, t, value))

    def add_f64(self, key, value):
        self.kv.append((key, GT.FLOAT64, value))

    def tensor(self, name, numpy_shape, ggml_type, data: bytes):
        dims = list(reversed(numpy_shape))  # GGUF stores innermost first
        self.tensors.append((name, dims, ggml_type, data))

    @staticmethod
    def _str(s: str) -> bytes:
        b = s.encode("utf-8")
        return struct.pack("<Q", len(b)) + b

    def _value(self, t, v) -> bytes:
        if t == GT.STRING:
            return self._str(v)
        if t == GT.ARRAY:
            if not v:
                return struct.pack("<IQ", GT.UINT8, 0)
            first = v[0]
            et = (GT.STRING if isinstance(first, str) else
                  GT.FLOAT32 if isinstance(first, float) else
                  GT.INT32)
            out = struct.pack("<IQ", et, len(v))
            for e in v:
                out += self._value(et, e)
            return out
        fmt = {GT.UINT8: "<B", GT.INT8: "<b", GT.UINT16: "<H", GT.INT16: "<h",
               GT.UINT32: "<I", GT.INT32: "<i", GT.FLOAT32: "<f", GT.BOOL: "<B",
               GT.UINT64: "<Q", GT.INT64: "<q", GT.FLOAT64: "<d"}[t]
        return struct.pack(fmt, int(v) if t == GT.BOOL else v)

    def build(self) -> bytes:
        out = struct.pack("<IIQQ", 0x46554747, 3, len(self.tensors), len(self.kv))
        for key, t, v in self.kv:
            out += self._str(key) + struct.pack("<I", t) + self._value(t, v)
        # tensor infos with aligned offsets
        offsets = []
        pos = 0
        for _, _, _, data in self.tensors:
            pad = (-pos) % self.alignment
            pos += pad
            offsets.append((pos, pad))
            pos += len(data)
        for (name, dims, tt, _), (off, _) in zip(self.tensors, offsets):
            out += self._str(name)
            out += struct.pack("<I", len(dims))
            for d in dims:
                out += struct.pack("<Q", d)
            out += struct.pack("<I", tt) + struct.pack("<Q", off)
        pad = (-len(out)) % self.alignment
        out += b"\x00" * pad
        for (_, _, _, data), (_, tpad) in zip(self.tensors, offsets):
            out += b"\x00" * tpad + data
        return out


# ---------------------------------------------------------------------------
# Quantizers (produce ggml-layout blocks) + matching dequantizers
# ---------------------------------------------------------------------------
def _rows(w: np.ndarray):
    return w.reshape(-1, w.shape[-1]).astype(np.float32)


def quant_q8_0(w):
    r = _rows(w)
    out = bytearray()
    for row in r:
        for i in range(0, len(row), 32):
            blk = row[i:i + 32]
            d = np.max(np.abs(blk)) / 127.0
            if d == 0:
                d = 1.0
            q = np.clip(np.round(blk / d), -127, 127).astype(np.int8)
            out += f16(float(d)) + q.tobytes()
    return bytes(out)


def quant_q4_0(w):
    r = _rows(w)
    out = bytearray()
    for row in r:
        for i in range(0, len(row), 32):
            blk = row[i:i + 32]
            d = np.max(np.abs(blk)) / 7.0 or 1.0
            q = np.clip(np.round(blk / d) + 8, 0, 15).astype(np.uint8)
            qs = bytes((q[j] & 0xF) | ((q[j + 16] & 0xF) << 4) for j in range(16))
            out += f16(float(d)) + qs
    return bytes(out)


def quant_q4_1(w):
    r = _rows(w)
    out = bytearray()
    for row in r:
        for i in range(0, len(row), 32):
            blk = row[i:i + 32]
            mn, mx = float(blk.min()), float(blk.max())
            d = (mx - mn) / 15.0 or 1.0
            q = np.clip(np.round((blk - mn) / d), 0, 15).astype(np.uint8)
            qs = bytes((q[j] & 0xF) | ((q[j + 16] & 0xF) << 4) for j in range(16))
            out += f16(d) + f16(mn) + qs
    return bytes(out)


def _pack_q5(vals_q: np.ndarray) -> bytes:
    # qs bytes: low nibble = low 4 bits of elements 0..15, high nibble = low 4 bits of 16..31.
    nib = bytes((vals_q[j] & 0xF) | ((vals_q[j + 16] & 0xF) << 4) for j in range(16))
    qh = bytearray(4)
    for i in range(32):
        if vals_q[i] & 0x10:
            qh[i // 8] |= (1 << (i % 8))
    return nib + bytes(qh)


def quant_q5_0(w):
    r = _rows(w)
    out = bytearray()
    for row in r:
        for i in range(0, len(row), 32):
            blk = row[i:i + 32]
            d = np.max(np.abs(blk)) / 15.0 or 1.0
            q = np.clip(np.round(blk / d) + 16, 0, 31).astype(np.uint8)
            out += f16(float(d)) + _pack_q5(q)
    return bytes(out)


def quant_q5_1(w):
    r = _rows(w)
    out = bytearray()
    for row in r:
        for i in range(0, len(row), 32):
            blk = row[i:i + 32]
            mn, mx = float(blk.min()), float(blk.max())
            d = (mx - mn) / 31.0 or 1.0
            q = np.clip(np.round((blk - mn) / d), 0, 31).astype(np.uint8)
            out += f16(d) + f16(mn) + _pack_q5(q)
    return bytes(out)


def _pack_scales_k(sc: list, mn: list) -> bytes:
    s = bytearray(12)
    for j in range(8):
        ls, lm = int(sc[j]), int(mn[j])
        if j < 4:
            s[j] = ls
            s[j + 4] = lm
        else:
            s[j + 4] = (ls & 0xF) | ((lm & 0xF) << 4)
            s[j - 4] |= (ls >> 4) << 6
            s[j] |= (lm >> 4) << 6
    return bytes(s)


def _quant_k_superblock(blk256, bits):
    """Returns (packed bytes for q4_K or q5_K superblock)."""
    levels = (1 << bits) - 1
    mn_all, mx_all = float(blk256.min()), float(blk256.max())
    d = (mx_all - mn_all) / 63.0 or 1.0
    dmin = (-mn_all) / 63.0 if mn_all < 0 else 0.0
    sc, lm, quants = [], [], np.zeros(256, dtype=np.uint8)
    for s in range(8):
        sub = blk256[s * 32:(s + 1) * 32]
        sub_mn, sub_mx = float(sub.min()), float(sub.max())
        lsc = int(round((sub_mx - mn_all) / (63.0 * d))) if d > 0 else 0
        lsc = max(0, min(63, lsc))
        if dmin > 0:
            llm = int(round((-sub_mn) / (63.0 * dmin)))
        else:
            llm = 0
        llm = max(0, min(63, llm))
        sc.append(lsc)
        lm.append(llm)
        denom = d * lsc
        for i, x in enumerate(sub):
            if denom == 0:
                quants[s * 32 + i] = 0
            else:
                quants[s * 32 + i] = int(max(0, min(levels, round((float(x) + dmin * llm) / denom))))
    packed_scales = _pack_scales_k(sc, lm)
    out = bytearray()
    out += f16(float(d)) + f16(float(dmin)) + packed_scales
    if bits == 5:
        qh = bytearray(32)
        for g in range(4):
            for s in range(2):
                bit = g * 2 + s
                for l in range(32):
                    if quants[g * 64 + s * 32 + l] & 0x10:
                        qh[l] |= (1 << bit)
        out += bytes(qh)
        # qs follow after qh in block_q5_K struct: scales, qh, qs
        qs = bytearray()
        for g in range(4):
            for l in range(32):
                lo = quants[g * 64 + l] & 0xF
                hi = quants[g * 64 + 32 + l] & 0xF
                qs.append(lo | (hi << 4))
        out += bytes(qs)
    else:
        qs = bytearray()
        for g in range(4):
            for l in range(32):
                lo = quants[g * 64 + l] & 0xF
                hi = quants[g * 64 + 32 + l] & 0xF
                qs.append(lo | (hi << 4))
        out += bytes(qs)
    return bytes(out)


def quant_q4_k(w):
    r = _rows(w)
    out = bytearray()
    for row in r:
        for i in range(0, len(row), 256):
            out += _quant_k_superblock(row[i:i + 256], 4)
    return bytes(out)


def quant_q5_k(w):
    r = _rows(w)
    out = bytearray()
    for row in r:
        for i in range(0, len(row), 256):
            out += _quant_k_superblock(row[i:i + 256], 5)
    return bytes(out)


def quant_q6_k(w):
    r = _rows(w)
    out = bytearray()
    for row in r:
        for i in range(0, len(row), 256):
            blk = row[i:i + 256]
            d = float(np.max(np.abs(blk))) / (31.0 * 127.0) or 1.0
            sc = np.zeros(16, dtype=np.int8)
            q = np.zeros(256, dtype=np.int16)
            for s in range(16):
                sub = blk[s * 16:(s + 1) * 16]
                ls = int(round(float(np.max(np.abs(sub))) / (31.0 * d)))
                ls = max(1, min(127, ls))
                sc[s] = ls
                for k, x in enumerate(sub):
                    q[s * 16 + k] = int(max(-32, min(31, round(float(x) / (d * ls)))))
            ql = bytearray(128)
            qh = bytearray(64)
            for half in range(2):
                base_e = half * 128
                base_q = half * 64
                base_h = half * 32
                for l in range(32):
                    q1 = int(q[base_e + l]) + 32
                    q2 = int(q[base_e + 32 + l]) + 32
                    q3 = int(q[base_e + 64 + l]) + 32
                    q4 = int(q[base_e + 96 + l]) + 32
                    ql[base_q + l] = (q1 & 0xF) | ((q3 & 0xF) << 4)
                    ql[base_q + 32 + l] = (q2 & 0xF) | ((q4 & 0xF) << 4)
                    qh[base_h + l] = ((q1 >> 4) & 3) | (((q2 >> 4) & 3) << 2) | (((q3 >> 4) & 3) << 4) | (((q4 >> 4) & 3) << 6)
            out += bytes(ql) + bytes(qh) + sc.tobytes() + f16(d)
    return bytes(out)


QUANTIZERS = {T_Q8_0: quant_q8_0, T_Q4_0: quant_q4_0, T_Q4_1: quant_q4_1,
              T_Q5_0: quant_q5_0, T_Q5_1: quant_q5_1, T_Q4_K: quant_q4_k,
              T_Q5_K: quant_q5_k, T_Q6_K: quant_q6_k}


def encode_tensor(w: np.ndarray, ggml_type: int):
    """Returns (bytes, dequantized float32 array with same shape)."""
    if ggml_type == T_F32:
        data = w.astype(np.float32).tobytes()
        return data, w.astype(np.float32)
    fn = QUANTIZERS[ggml_type]
    data = fn(w)
    return data, dequantize(data, ggml_type, w.shape)


def dequantize(data: bytes, ggml_type: int, shape) -> np.ndarray:
    """Decode ggml-layout blocks back to float32 (reference)."""
    n = int(np.prod(shape))
    if ggml_type == T_F32:
        return np.frombuffer(data, dtype=np.float32)[:n].reshape(shape).copy()
    if ggml_type == T_Q8_0:
        out = np.zeros(n, dtype=np.float32)
        bs, nb = 34, n // 32
        for b in range(nb):
            d = from_f16(data[b * bs:b * bs + 2])
            q = np.frombuffer(data[b * bs + 2:b * bs + 34], dtype=np.int8).astype(np.float32)
            out[b * 32:(b + 1) * 32] = q * d
        return out.reshape(-1, shape[-1]).reshape(shape)
    if ggml_type in (T_Q4_0, T_Q4_1, T_Q5_0, T_Q5_1):
        bs = {T_Q4_0: 18, T_Q4_1: 20, T_Q5_0: 22, T_Q5_1: 24}[ggml_type]
        out = np.zeros(n, dtype=np.float32)
        for b in range(n // 32):
            o = b * bs
            d = from_f16(data[o:o + 2])
            off = o + 2
            m = 0.0
            if ggml_type in (T_Q4_1, T_Q5_1):
                m = from_f16(data[off:off + 2])
                off += 2
            qs = np.frombuffer(data[off:off + 16], dtype=np.uint8)
            if ggml_type in (T_Q5_0, T_Q5_1):
                qh = int.from_bytes(data[off + 16:off + 20], "little")
            else:
                qh = 0
            for j in range(16):
                v0 = int(qs[j] & 0xF) | (((qh >> j) & 1) << 4)
                v1 = int(qs[j] >> 4) | (((qh >> (j + 16)) & 1) << 4)
                if ggml_type == T_Q4_0:
                    v0 -= 8; v1 -= 8
                elif ggml_type == T_Q5_0:
                    v0 -= 16; v1 -= 16
                out[b * 32 + j] = v0 * d + m
                out[b * 32 + 16 + j] = v1 * d + m
        return out.reshape(-1, shape[-1]).reshape(shape)
    if ggml_type in (T_Q4_K, T_Q5_K):
        bs = 144 if ggml_type == T_Q4_K else 176
        out = np.zeros(n, dtype=np.float32)
        for b in range(n // 256):
            o = b * bs
            d = from_f16(data[o:o + 2])
            dmin = from_f16(data[o + 2:o + 4])
            scales = data[o + 4:o + 16]
            if ggml_type == T_Q5_K:
                qh = data[o + 16:o + 48]
                qs_off = o + 48
            else:
                qh = None
                qs_off = o + 16
            sc = []
            for j in range(8):
                if j < 4:
                    sc.append((scales[j] & 63, scales[j + 4] & 63))
                else:
                    sc.append(((scales[j + 4] & 0xF) | ((scales[j - 4] >> 6) << 4),
                               (scales[j + 4] >> 4) | ((scales[j] >> 6) << 4)))
            for g in range(4):
                for s in range(2):
                    lsc, lm = sc[g * 2 + s]
                    dd, mm = d * lsc, dmin * lm
                    for l in range(32):
                        byte = data[qs_off + g * 32 + l]
                        v = (byte & 0xF) if s == 0 else (byte >> 4)
                        if qh is not None and (qh[l] >> (g * 2 + s)) & 1:
                            v += 16
                        out[b * 256 + g * 64 + s * 32 + l] = dd * v - mm
        return out.reshape(-1, shape[-1]).reshape(shape)
    if ggml_type == T_Q6_K:
        bs = 210
        out = np.zeros(n, dtype=np.float32)
        for b in range(n // 256):
            o = b * bs
            ql = data[o:o + 128]
            qh = data[o + 128:o + 192]
            sc = np.frombuffer(data[o + 192:o + 208], dtype=np.int8).astype(np.float32)
            d = from_f16(data[o + 208:o + 210])
            for half in range(2):
                be = half * 128
                bq = half * 64
                bh = half * 32
                bs_ = half * 8  # ggml advances sc += 8 for the second half
                for l in range(32):
                    isx = l // 16
                    q1 = ((ql[bq + l] & 0xF) | (((qh[bh + l] >> 0) & 3) << 4)) - 32
                    q2 = ((ql[bq + 32 + l] & 0xF) | (((qh[bh + l] >> 2) & 3) << 4)) - 32
                    q3 = ((ql[bq + l] >> 4) | (((qh[bh + l] >> 4) & 3) << 4)) - 32
                    q4 = ((ql[bq + 32 + l] >> 4) | (((qh[bh + l] >> 6) & 3) << 4)) - 32
                    out[b * 256 + be + l] = d * sc[bs_ + isx] * q1
                    out[b * 256 + be + 32 + l] = d * sc[bs_ + isx + 2] * q2
                    out[b * 256 + be + 64 + l] = d * sc[bs_ + isx + 4] * q3
                    out[b * 256 + be + 96 + l] = d * sc[bs_ + isx + 6] * q4
        return out.reshape(-1, shape[-1]).reshape(shape)
    raise ValueError(f"dequantize unsupported type {ggml_type}")


# ---------------------------------------------------------------------------
# Tokenizers (reference semantics mirrored by the Kotlin implementation)
# ---------------------------------------------------------------------------
SPM_PIECES = ["▁hello", "▁world", "▁the", "▁cat", "▁sat", "▁a", "▁is", "▁test",
              "▁model", "▁says", "▁hi", "▁bye", "▁one", "▁two", "▁foo", "▁bar",
              "hello", "world", "cat", "sat", "test", "model", "says"]
SPM_UNK, SPM_BOS, SPM_EOS = 0, 1, 2


def spm_vocab():
    tokens = ["<unk>", "<s>", "</s>"]
    types = [2, 3, 3]
    for byte in range(256):
        tokens.append(f"<0x{byte:02X}>")
        types.append(6)
    for p in SPM_PIECES:
        tokens.append(p)
        types.append(1)
    return tokens, types


def spm_encode(text: str, tokens: list):
    piece_ids = {}
    byte_ids = {}
    for i, t in enumerate(tokens):
        if t.startswith("<0x") and t.endswith(">"):
            byte_ids[int(t[3:5], 16)] = i
        elif i >= 3:
            piece_ids[t] = i
    s = "▁" + text.replace(" ", "▁")
    maxlen = max(len(p) for p in piece_ids)
    out = [SPM_BOS]
    i = 0
    while i < len(s):
        matched = None
        for ln in range(min(maxlen, len(s) - i), 0, -1):
            cand = s[i:i + ln]
            if cand in piece_ids:
                matched = (piece_ids[cand], ln)
                break
        if matched:
            out.append(matched[0])
            i += matched[1]
        else:
            ch = s[i]
            for byte in ch.encode("utf-8"):
                out.append(byte_ids.get(byte, SPM_UNK))
            i += 1
    return out


def gpt2_bytes_to_unicode():
    bs = list(range(ord("!"), ord("~") + 1)) + list(range(ord("¡"), ord("¬") + 1)) + list(range(ord("®"), ord("ÿ") + 1))
    cs = bs[:]
    n = 0
    for b in range(256):
        if b not in bs:
            bs.append(b)
            cs.append(256 + n)
            n += 1
    return {b: chr(c) for b, c in zip(bs, cs)}


BPE_SPECIALS = ["<|endoftext|>", "<|im_end|>"]


def bpe_vocab():
    b2u = gpt2_bytes_to_unicode()
    inv = {v: k for k, v in b2u.items()}
    tokens = list(BPE_SPECIALS)
    types = [3, 3]
    charset = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 .,!?'\n"
    for ch in charset:
        for byte in ch.encode("utf-8"):
            u = b2u[byte]
            if u not in tokens:
                tokens.append(u)
                types.append(1)
    merges_raw = [
        ("h", "e"), ("he", "l"), ("hel", "l"), ("hell", "o"),
        ("Ġh", "e"), ("Ġhe", "l"), ("Ġhel", "l"), ("Ġhell", "o"),
        ("w", "o"), ("wo", "r"), ("wor", "l"), ("worl", "d"),
        ("Ġw", "o"), ("Ġwo", "r"), ("Ġwor", "l"), ("Ġworl", "d"),
        ("t", "h"), ("th", "e"), ("Ġt", "h"), ("Ġth", "e"),
        ("c", "a"), ("ca", "t"), ("Ġc", "a"), ("Ġca", "t"),
        ("m", "o"), ("mo", "d"), ("mod", "e"), ("mod", "el"),
        ("Ġm", "o"), ("Ġmo", "d"), ("Ġmod", "el"),
        ("t", "e"), ("te", "s"), ("tes", "t"), ("Ġte", "s"), ("Ġtes", "t"),
        ("i", "s"), ("Ġi", "s"),
        ("n", "g"), ("i", "ng"),
    ]
    merges = []
    for m in merges_raw:
        if len(m) == 2:
            a, b = m
            merges.append((a, b))
            joined = a + b
            if joined not in tokens:
                tokens.append(joined)
                types.append(1)
    # fix the 3-tuple accident above: rebuild cleanly
    return tokens, types, merges


def bpe_encode(text: str, tokens: list, merges: list):
    import re
    b2u = gpt2_bytes_to_unicode()
    vocab = {t: i for i, t in enumerate(tokens)}
    ranks = {p: i for i, p in enumerate(merges)}
    pattern = re.compile(r"'(?:s|t|re|ve|m|ll|d)| ?\w+| ?[^\s\w]+|\s+(?!\S)|\s+", re.UNICODE)
    out = []
    for chunk in pattern.findall(text):
        word = [b2u[b] for b in chunk.encode("utf-8")]
        if len(word) == 1:
            out.append(vocab[word[0]])
            continue
        symbols = word
        while len(symbols) >= 2:
            pairs = [(symbols[i], symbols[i + 1]) for i in range(len(symbols) - 1)]
            best = min(pairs, key=lambda p: ranks.get(p, 1 << 30))
            if best not in ranks:
                break
            new_symbols = []
            i = 0
            while i < len(symbols):
                if i < len(symbols) - 1 and (symbols[i], symbols[i + 1]) == best:
                    new_symbols.append(symbols[i] + symbols[i + 1])
                    i += 2
                else:
                    new_symbols.append(symbols[i])
                    i += 1
            symbols = new_symbols
            if len(symbols) == 1:
                break
        for sym in symbols:
            out.append(vocab[sym])
    return out


# ---------------------------------------------------------------------------
# Reference forward pass (llama/qwen2 generic, NEOX RoPE)
# ---------------------------------------------------------------------------
def rms_norm(x, w, eps):
    x = x.astype(np.float32)
    ms = np.mean(x * x, dtype=np.float32) + np.float32(eps)
    return (x / np.sqrt(ms)).astype(np.float32) * w


def silu(x):
    return (x / (1.0 + np.exp(-x))).astype(np.float32)


class RefModel:
    def __init__(self, weights, cfg):
        self.w = weights
        self.cfg = cfg
        self.kv = [None] * cfg["layers"]  # (k_cache list per pos, v...)
        self.k_cache = [[None] * cfg["ctx"] for _ in range(cfg["layers"])]
        self.v_cache = [[None] * cfg["ctx"] for _ in range(cfg["layers"])]
        self.pos = 0

    def rope(self, v, pos):
        # v: (heads, head_dim); NEOX rotate-half over rope_dim dims
        rd = self.cfg["rope_dim"]
        base = self.cfg["rope_base"]
        half = rd // 2
        freqs = base ** (-2.0 * np.arange(half, dtype=np.float64) / rd)
        ang = (freqs * pos).astype(np.float32)
        cos, sin = np.cos(ang), np.sin(ang)
        x1 = v[:, :half].copy()
        x2 = v[:, half:rd].copy()
        v[:, :half] = x1 * cos - x2 * sin
        v[:, half:rd] = x2 * cos + x1 * sin
        return v

    def forward_token(self, token_id):
        cfg, w = self.cfg, self.w
        hd, nh, nkv = cfg["head_dim"], cfg["heads"], cfg["kv_heads"]
        group = nh // nkv
        x = w["token_embd"][token_id].astype(np.float32).copy()
        for li in range(cfg["layers"]):
            p = f"blk.{li}."
            h = rms_norm(x, w[p + "attn_norm"], cfg["eps"])
            q = (w[p + "attn_q"] @ h).reshape(nh, hd)
            k = (w[p + "attn_k"] @ h).reshape(nkv, hd)
            v = (w[p + "attn_v"] @ h).reshape(nkv, hd)
            if p + "attn_q.bias" in w:
                q = q + w[p + "attn_q.bias"].reshape(nh, hd)
                k = k + w[p + "attn_k.bias"].reshape(nkv, hd)
                v = v + w[p + "attn_v.bias"].reshape(nkv, hd)
            q = self.rope(q, self.pos)
            k = self.rope(k, self.pos)
            self.k_cache[li][self.pos] = k.copy()
            self.v_cache[li][self.pos] = v.copy()
            attn_out = np.zeros(nh * hd, dtype=np.float32)
            scale = np.float32(1.0 / np.sqrt(float(hd)))
            for head in range(nh):
                kvh = head // group
                scores = np.array([
                    np.dot(q[head], self.k_cache[li][t][kvh]) * scale
                    for t in range(self.pos + 1)], dtype=np.float32)
                scores = scores - scores.max()
                e = np.exp(scores)
                probs = e / e.sum()
                o = np.zeros(hd, dtype=np.float32)
                for t in range(self.pos + 1):
                    o += probs[t] * self.v_cache[li][t][kvh]
                attn_out[head * hd:(head + 1) * hd] = o
            x = x + (w[p + "attn_output"] @ attn_out).astype(np.float32)
            h2 = rms_norm(x, w[p + "ffn_norm"], cfg["eps"])
            gate = silu(w[p + "ffn_gate"] @ h2)
            up = w[p + "ffn_up"] @ h2
            x = x + (w[p + "ffn_down"] @ (gate * up)).astype(np.float32)
        h = rms_norm(x, w["output_norm"], cfg["eps"])
        out_w = w.get("output", w["token_embd"])
        logits = (out_w @ h).astype(np.float32)
        self.pos += 1
        return logits

    def generate(self, prompt_ids, n):
        logits = None
        for tid in prompt_ids:
            logits = self.forward_token(tid)
        first_logits = logits.copy()
        toks = []
        cur = logits
        for _ in range(n):
            nxt = int(np.argmax(cur))
            toks.append(nxt)
            if _ == n - 1:
                break
            cur = self.forward_token(nxt)
        return toks, first_logits


def topk_info(logits, k=3):
    idx = np.argsort(-logits)[:k]
    vals = [float(logits[i]) for i in idx]
    gap = float(vals[0] - vals[1]) if len(vals) > 1 else 0.0
    return {"ids": [int(i) for i in idx], "values": vals, "top1_top2_gap": gap}


# ---------------------------------------------------------------------------
# Fixture construction
# ---------------------------------------------------------------------------
def build_fixture_a():
    rng = np.random.default_rng(1234)
    tokens, types = spm_vocab()
    vocab = len(tokens)
    dim, layers, heads, kv_heads, ff, ctx = 32, 2, 4, 2, 64, 128
    head_dim = dim // heads

    def mat(rows, cols, scale=0.09):
        return (rng.standard_normal((rows, cols)) * scale).astype(np.float32)

    def norm(n):
        return (1.0 + rng.standard_normal(n) * 0.01).astype(np.float32)

    weights = {"token_embd": mat(vocab, dim), "output_norm": norm(dim)}
    for li in range(layers):
        p = f"blk.{li}."
        weights[p + "attn_norm"] = norm(dim)
        weights[p + "attn_q"] = mat(heads * head_dim, dim)
        weights[p + "attn_k"] = mat(kv_heads * head_dim, dim)
        weights[p + "attn_v"] = mat(kv_heads * head_dim, dim)
        weights[p + "attn_output"] = mat(dim, heads * head_dim)
        weights[p + "ffn_norm"] = norm(dim)
        weights[p + "ffn_gate"] = mat(ff, dim)
        weights[p + "ffn_up"] = mat(ff, dim)
        weights[p + "ffn_down"] = mat(dim, ff)

    gw = GgufWriter()
    gw.add("general.architecture", "llama")
    gw.add("general.name", "tiny-llama-spm-f32")
    gw.add("general.file_type", 0)
    gw.add("llama.context_length", ctx)
    gw.add("llama.embedding_length", dim)
    gw.add("llama.block_count", layers)
    gw.add("llama.attention.head_count", heads)
    gw.add("llama.attention.head_count_kv", kv_heads)
    gw.add("llama.feed_forward_length", ff)
    gw.add("llama.attention.layer_norm_rms_epsilon", 1e-5)
    gw.add("llama.rope.dimension_count", head_dim)
    gw.add_f64("llama.rope.freq_base", 10000.0)
    gw.add("llama.vocab_size", vocab)
    gw.add("tokenizer.ggml.model", "llama")
    gw.add("tokenizer.ggml.tokens", tokens)
    gw.add("tokenizer.ggml.token_type", types)
    gw.add("tokenizer.ggml.scores", [0.0] * vocab)
    gw.add("tokenizer.ggml.bos_token_id", SPM_BOS)
    gw.add("tokenizer.ggml.eos_token_id", SPM_EOS)
    gw.add("tokenizer.ggml.unknown_token_id", SPM_UNK)
    gw.add("tokenizer.ggml.add_bos_token", True)
    gw.add("tokenizer.ggml.add_space_prefix", True)
    deq = {}
    for name, arr in weights.items():
        data, dq = encode_tensor(arr, T_F32)
        gw.tensor(name, arr.shape, T_F32, data)
        deq[name] = dq

    cfg = dict(layers=layers, heads=heads, kv_heads=kv_heads, head_dim=head_dim,
               rope_dim=head_dim, rope_base=10000.0, eps=1e-5, ctx=ctx)
    prompt_ids = spm_encode("hello world", tokens)
    model = RefModel(deq, cfg)
    gen, first_logits = model.generate(prompt_ids, 10)

    data = gw.build()
    path = OUT_DIR / "tiny-llama-spm-f32.gguf"
    path.write_bytes(data)
    expect = {
        "prompt": "hello world",
        "prompt_ids": prompt_ids,
        "generated_ids": gen,
        "first_logits_top3": topk_info(first_logits),
        "vocab_size": vocab,
    }
    print(f"[A] wrote {path} ({len(data)} bytes)")
    print(json.dumps(expect, indent=1))
    return expect


def build_fixture_b():
    rng = np.random.default_rng(777)
    tokens, types, merges = bpe_vocab()
    vocab = len(tokens)
    dim, layers, heads, kv_heads, ff, ctx = 64, 2, 4, 2, 128, 256
    head_dim = dim // heads

    def mat(rows, cols, scale=0.09):
        return (rng.standard_normal((rows, cols)) * scale).astype(np.float32)

    def norm(n):
        return (1.0 + rng.standard_normal(n) * 0.01).astype(np.float32)

    raw = {"token_embd": mat(vocab, dim), "output_norm": norm(dim), "output": mat(vocab, dim)}
    quants = {"token_embd": T_Q8_0, "output": T_F32}
    for li in range(layers):
        p = f"blk.{li}."
        raw[p + "attn_norm"] = norm(dim)
        raw[p + "attn_q"] = mat(heads * head_dim, dim)
        raw[p + "attn_k"] = mat(kv_heads * head_dim, dim)
        raw[p + "attn_v"] = mat(kv_heads * head_dim, dim)
        raw[p + "attn_q.bias"] = (rng.standard_normal(heads * head_dim) * 0.01).astype(np.float32)
        raw[p + "attn_k.bias"] = (rng.standard_normal(kv_heads * head_dim) * 0.01).astype(np.float32)
        raw[p + "attn_v.bias"] = (rng.standard_normal(kv_heads * head_dim) * 0.01).astype(np.float32)
        raw[p + "attn_output"] = mat(dim, heads * head_dim)
        raw[p + "ffn_norm"] = norm(dim)
        raw[p + "ffn_gate"] = mat(ff, dim)
        raw[p + "ffn_up"] = mat(ff, dim)
        raw[p + "ffn_down"] = mat(dim, ff)
        # K-quants need row length % 256 == 0; dim=64 here, so use 32-block quants.
        # (K-quants are covered end-to-end by fixture C.)
        quants[p + "attn_q"] = T_Q5_1
        quants[p + "attn_k"] = T_Q4_0
        quants[p + "attn_v"] = T_Q5_0
        quants[p + "attn_output"] = T_Q4_1
        quants[p + "ffn_gate"] = T_Q4_1
        quants[p + "ffn_up"] = T_Q8_0
        quants[p + "ffn_down"] = T_Q5_0

    gw = GgufWriter()
    gw.add("general.architecture", "qwen2")
    gw.add("general.name", "tiny-qwen2-bpe-quants")
    gw.add("general.file_type", 7)
    gw.add("qwen2.context_length", ctx)
    gw.add("qwen2.embedding_length", dim)
    gw.add("qwen2.block_count", layers)
    gw.add("qwen2.attention.head_count", heads)
    gw.add("qwen2.attention.head_count_kv", kv_heads)
    gw.add("qwen2.feed_forward_length", ff)
    gw.add("qwen2.attention.layer_norm_rms_epsilon", 1e-6)
    gw.add("qwen2.rope.dimension_count", head_dim)
    gw.add_f64("qwen2.rope.freq_base", 1000000.0)
    gw.add("qwen2.vocab_size", vocab)
    gw.add("tokenizer.ggml.model", "gpt2")
    gw.add("tokenizer.ggml.tokens", tokens)
    gw.add("tokenizer.ggml.token_type", types)
    gw.add("tokenizer.ggml.merges", [f"{a} {b}" for a, b in merges])
    gw.add("tokenizer.ggml.bos_token_id", 0)
    gw.add("tokenizer.ggml.eos_token_id", 1)
    gw.add("tokenizer.ggml.unknown_token_id", 0)
    gw.add("tokenizer.ggml.add_bos_token", False)
    template = ("{% for message in messages %}<|im_start|>{{ message.role }}\n"
                "{{ message.content }}<|im_end|>\n{% endfor %}"
                "{% if add_generation_prompt %}<|im_start|>assistant\n{% endif %}")
    gw.add("tokenizer.chat_template", template)
    deq = {}
    for name, arr in raw.items():
        t = quants.get(name, T_F32)
        data, dq = encode_tensor(arr, t)
        gw.tensor(name, arr.shape, t, data)
        deq[name] = dq

    cfg = dict(layers=layers, heads=heads, kv_heads=kv_heads, head_dim=head_dim,
               rope_dim=head_dim, rope_base=1000000.0, eps=1e-6, ctx=ctx)
    prompt_ids = bpe_encode("hello model", tokens, merges)
    model = RefModel(deq, cfg)
    gen, first_logits = model.generate(prompt_ids, 10)

    data = gw.build()
    path = OUT_DIR / "tiny-qwen2-bpe-quants.gguf"
    path.write_bytes(data)
    expect = {
        "prompt": "hello model",
        "prompt_ids": prompt_ids,
        "generated_ids": gen,
        "first_logits_top3": topk_info(first_logits),
        "vocab_size": vocab,
        "merges": [f"{a} {b}" for a, b in merges],
    }
    print(f"[B] wrote {path} ({len(data)} bytes)")
    print(json.dumps(expect, indent=1))
    return expect


def build_fixture_c():
    """K-quant fixture: dim=256 so Q4_K/Q5_K/Q6_K rows are valid."""
    rng = np.random.default_rng(4242)
    tokens, types = spm_vocab()
    vocab = len(tokens)
    dim, layers, heads, kv_heads, ff, ctx = 256, 1, 2, 1, 256, 128
    head_dim = dim // heads

    def mat(rows, cols, scale=0.05):
        return (rng.standard_normal((rows, cols)) * scale).astype(np.float32)

    def norm(n):
        return (1.0 + rng.standard_normal(n) * 0.01).astype(np.float32)

    raw = {"token_embd": mat(vocab, dim), "output_norm": norm(dim)}
    quants = {"token_embd": T_Q8_0}  # tied output embeddings
    for li in range(layers):
        p = f"blk.{li}."
        raw[p + "attn_norm"] = norm(dim)
        raw[p + "attn_q"] = mat(heads * head_dim, dim)
        raw[p + "attn_k"] = mat(kv_heads * head_dim, dim)
        raw[p + "attn_v"] = mat(kv_heads * head_dim, dim)
        raw[p + "attn_output"] = mat(dim, heads * head_dim)
        raw[p + "ffn_norm"] = norm(dim)
        raw[p + "ffn_gate"] = mat(ff, dim)
        raw[p + "ffn_up"] = mat(ff, dim)
        raw[p + "ffn_down"] = mat(dim, ff)
        quants[p + "attn_q"] = T_Q4_K
        quants[p + "attn_k"] = T_Q5_K
        quants[p + "attn_v"] = T_Q6_K
        quants[p + "attn_output"] = T_Q4_K
        quants[p + "ffn_gate"] = T_Q4_K
        quants[p + "ffn_up"] = T_Q6_K
        quants[p + "ffn_down"] = T_Q5_K

    gw = GgufWriter()
    gw.add("general.architecture", "llama")
    gw.add("general.name", "tiny-llama-kquants")
    gw.add("general.file_type", 15)
    gw.add("llama.context_length", ctx)
    gw.add("llama.embedding_length", dim)
    gw.add("llama.block_count", layers)
    gw.add("llama.attention.head_count", heads)
    gw.add("llama.attention.head_count_kv", kv_heads)
    gw.add("llama.feed_forward_length", ff)
    gw.add("llama.attention.layer_norm_rms_epsilon", 1e-5)
    gw.add("llama.rope.dimension_count", head_dim)
    gw.add_f64("llama.rope.freq_base", 500000.0)
    gw.add("llama.vocab_size", vocab)
    gw.add("tokenizer.ggml.model", "llama")
    gw.add("tokenizer.ggml.tokens", tokens)
    gw.add("tokenizer.ggml.token_type", types)
    gw.add("tokenizer.ggml.scores", [0.0] * vocab)
    gw.add("tokenizer.ggml.bos_token_id", SPM_BOS)
    gw.add("tokenizer.ggml.eos_token_id", SPM_EOS)
    gw.add("tokenizer.ggml.unknown_token_id", SPM_UNK)
    gw.add("tokenizer.ggml.add_bos_token", True)
    gw.add("tokenizer.ggml.add_space_prefix", True)
    deq = {}
    for name, arr in raw.items():
        t = quants.get(name, T_F32)
        data, dq = encode_tensor(arr, t)
        gw.tensor(name, arr.shape, t, data)
        deq[name] = dq

    cfg = dict(layers=layers, heads=heads, kv_heads=kv_heads, head_dim=head_dim,
               rope_dim=head_dim, rope_base=500000.0, eps=1e-5, ctx=ctx)
    prompt_ids = spm_encode("hello world", tokens)
    model = RefModel(deq, cfg)
    gen, first_logits = model.generate(prompt_ids, 10)

    data = gw.build()
    path = OUT_DIR / "tiny-llama-kquants.gguf"
    path.write_bytes(data)
    expect = {
        "prompt": "hello world",
        "prompt_ids": prompt_ids,
        "generated_ids": gen,
        "first_logits_top3": topk_info(first_logits),
        "vocab_size": vocab,
    }
    print(f"[C] wrote {path} ({len(data)} bytes)")
    print(json.dumps(expect, indent=1))
    return expect


def main():
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    a = build_fixture_a()
    b = build_fixture_b()
    c = build_fixture_c()
    for name, e in (("A", a), ("B", b), ("C", c)):
        gap = e["first_logits_top3"]["top1_top2_gap"]
        print(f"[{name}] first-step top1-top2 logit gap = {gap:.6f}")
        if gap < 1e-3:
            print(f"WARNING: [{name}] margin too small for cross-implementation token comparison", file=sys.stderr)


if __name__ == "__main__":
    main()
