#include "util/crypto.h"

#include <cstring>
#include <vector>

#include "util/crypto_tables.h"

namespace nlg::crypto {
namespace {

// --- SHA-256 / SHA-512 ------------------------------------------------------------------------------------------
inline uint32_t rotr32(uint32_t x, int n) { return (x >> n) | (x << (32 - n)); }
inline uint64_t rotr64(uint64_t x, int n) { return (x >> n) | (x << (64 - n)); }

void sha256_block(uint32_t h[8], const uint8_t* p) {
    uint32_t w[64];
    for (int i = 0; i < 16; ++i)
        w[i] = (uint32_t(p[4 * i]) << 24) | (uint32_t(p[4 * i + 1]) << 16) | (uint32_t(p[4 * i + 2]) << 8) | p[4 * i + 3];
    for (int i = 16; i < 64; ++i) {
        const uint32_t s0 = rotr32(w[i - 15], 7) ^ rotr32(w[i - 15], 18) ^ (w[i - 15] >> 3);
        const uint32_t s1 = rotr32(w[i - 2], 17) ^ rotr32(w[i - 2], 19) ^ (w[i - 2] >> 10);
        w[i] = w[i - 16] + s0 + w[i - 7] + s1;
    }
    uint32_t a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], k = h[7];
    for (int i = 0; i < 64; ++i) {
        const uint32_t s1 = rotr32(e, 6) ^ rotr32(e, 11) ^ rotr32(e, 25);
        const uint32_t ch = (e & f) ^ (~e & g);
        const uint32_t t1 = k + s1 + ch + uint32_t(kSha512K[i] >> 32) + w[i];
        const uint32_t s0 = rotr32(a, 2) ^ rotr32(a, 13) ^ rotr32(a, 22);
        const uint32_t mj = (a & b) ^ (a & c) ^ (b & c);
        const uint32_t t2 = s0 + mj;
        k = g;
        g = f;
        f = e;
        e = d + t1;
        d = c;
        c = b;
        b = a;
        a = t1 + t2;
    }
    h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += k;
}

void sha512_block(uint64_t h[8], const uint8_t* p) {
    uint64_t w[80];
    for (int i = 0; i < 16; ++i) {
        w[i] = 0;
        for (int b = 0; b < 8; ++b) w[i] = (w[i] << 8) | p[8 * i + b];
    }
    for (int i = 16; i < 80; ++i) {
        const uint64_t s0 = rotr64(w[i - 15], 1) ^ rotr64(w[i - 15], 8) ^ (w[i - 15] >> 7);
        const uint64_t s1 = rotr64(w[i - 2], 19) ^ rotr64(w[i - 2], 61) ^ (w[i - 2] >> 6);
        w[i] = w[i - 16] + s0 + w[i - 7] + s1;
    }
    uint64_t a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], k = h[7];
    for (int i = 0; i < 80; ++i) {
        const uint64_t s1 = rotr64(e, 14) ^ rotr64(e, 18) ^ rotr64(e, 41);
        const uint64_t ch = (e & f) ^ (~e & g);
        const uint64_t t1 = k + s1 + ch + kSha512K[i] + w[i];
        const uint64_t s0 = rotr64(a, 28) ^ rotr64(a, 34) ^ rotr64(a, 39);
        const uint64_t mj = (a & b) ^ (a & c) ^ (b & c);
        const uint64_t t2 = s0 + mj;
        k = g;
        g = f;
        f = e;
        e = d + t1;
        d = c;
        c = b;
        b = a;
        a = t1 + t2;
    }
    h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += k;
}

// --- Ed25519 (Method after TweetNaCl) ---------------------------------------------------------------------------
using gf = int64_t[16];

void set(gf r, const gf a) { std::memcpy(r, a, sizeof(gf)); }

void car(gf o) {
    for (int i = 0; i < 16; ++i) {
        o[i] += (int64_t(1) << 16);
        const int64_t c = o[i] >> 16;
        o[(i + 1) * (i < 15)] += c - 1 + 37 * (c - 1) * (i == 15);
        o[i] -= c * (int64_t(1) << 16);
    }
}

void sel(gf p, gf q, int b) {
    const int64_t c = ~(int64_t(b) - 1);
    for (int i = 0; i < 16; ++i) {
        const int64_t t = c & (p[i] ^ q[i]);
        p[i] ^= t;
        q[i] ^= t;
    }
}

void pack25519(uint8_t* o, const gf n) {
    gf m, t;
    set(t, n);
    car(t);
    car(t);
    car(t);
    for (int j = 0; j < 2; ++j) {
        m[0] = t[0] - 0xffed;
        for (int i = 1; i < 15; ++i) {
            m[i] = t[i] - 0xffff - ((m[i - 1] >> 16) & 1);
            m[i - 1] &= 0xffff;
        }
        m[15] = t[15] - 0x7fff - ((m[14] >> 16) & 1);
        const int b = int((m[15] >> 16) & 1);
        m[14] &= 0xffff;
        sel(t, m, 1 - b);
    }
    for (int i = 0; i < 16; ++i) {
        o[2 * i] = uint8_t(t[i] & 0xff);
        o[2 * i + 1] = uint8_t(t[i] >> 8);
    }
}

bool neq(const gf a, const gf b) {
    uint8_t c[32], d[32];
    pack25519(c, a);
    pack25519(d, b);
    return std::memcmp(c, d, 32) != 0;
}

uint8_t par(const gf a) {
    uint8_t d[32];
    pack25519(d, a);
    return d[0] & 1;
}

void unpack25519(gf o, const uint8_t* n) {
    for (int i = 0; i < 16; ++i) o[i] = n[2 * i] + (int64_t(n[2 * i + 1]) << 8);
    o[15] &= 0x7fff;
}

void A(gf o, const gf a, const gf b) { for (int i = 0; i < 16; ++i) o[i] = a[i] + b[i]; }
void Z(gf o, const gf a, const gf b) { for (int i = 0; i < 16; ++i) o[i] = a[i] - b[i]; }

void M(gf o, const gf a, const gf b) {
    int64_t t[31] = {0};
    for (int i = 0; i < 16; ++i)
        for (int j = 0; j < 16; ++j) t[i + j] += a[i] * b[j];
    for (int i = 0; i < 15; ++i) t[i] += 38 * t[i + 16];
    for (int i = 0; i < 16; ++i) o[i] = t[i];
    car(o);
    car(o);
}

void S(gf o, const gf a) { M(o, a, a); }

void inv(gf o, const gf i) {
    gf c;
    set(c, i);
    for (int a = 253; a >= 0; --a) {
        S(c, c);
        if (a != 2 && a != 4) M(c, c, i);
    }
    set(o, c);
}

void pow2523(gf o, const gf i) {
    gf c;
    set(c, i);
    for (int a = 250; a >= 0; --a) {
        S(c, c);
        if (a != 1) M(c, c, i);
    }
    set(o, c);
}

struct Curve {
    gf zero{}, one{}, d{}, d2{}, sqrtm1{};
    gf bx{}, by{};
};

void small(gf o, int64_t v) {
    for (int i = 0; i < 16; ++i) o[i] = 0;
    o[0] = v;
}

// Curve constants from their definition: d = −121665/121666, √−1 = 2^((p−1)/4), base point y = 4/5 with even x
const Curve& curve();

void add(gf p[4], gf q[4]) {
    const Curve& k = curve();
    gf a, b, c, d, t, e, f, g, h;
    Z(a, p[1], p[0]);
    Z(t, q[1], q[0]);
    M(a, a, t);
    A(b, p[0], p[1]);
    A(t, q[0], q[1]);
    M(b, b, t);
    M(c, p[3], q[3]);
    M(c, c, k.d2);
    M(d, p[2], q[2]);
    A(d, d, d);
    Z(e, b, a);
    Z(f, d, c);
    A(g, d, c);
    A(h, b, a);
    M(p[0], e, f);
    M(p[1], h, g);
    M(p[2], g, f);
    M(p[3], e, h);
}

void cswap(gf p[4], gf q[4], uint8_t b) {
    for (int i = 0; i < 4; ++i) sel(p[i], q[i], b);
}

void pack(uint8_t* r, gf p[4]) {
    gf tx, ty, zi;
    inv(zi, p[2]);
    M(tx, p[0], zi);
    M(ty, p[1], zi);
    pack25519(r, ty);
    r[31] ^= uint8_t(par(tx) << 7);
}

void scalarmult(gf p[4], gf q[4], const uint8_t* s) {
    const Curve& k = curve();
    set(p[0], k.zero);
    set(p[1], k.one);
    set(p[2], k.one);
    set(p[3], k.zero);
    for (int i = 255; i >= 0; --i) {
        const uint8_t b = (s[i / 8] >> (i & 7)) & 1;
        cswap(p, q, b);
        add(q, p);
        add(p, p);
        cswap(p, q, b);
    }
}

void scalarbase(gf p[4], const uint8_t* s) {
    const Curve& k = curve();
    gf q[4];
    set(q[0], k.bx);
    set(q[1], k.by);
    set(q[2], k.one);
    M(q[3], k.bx, k.by);
    scalarmult(p, q, s);
}

constexpr int64_t kL[32] = {0xed, 0xd3, 0xf5, 0x5c, 0x1a, 0x63, 0x12, 0x58, 0xd6, 0x9c, 0xf7, 0xa2, 0xde, 0xf9, 0xde, 0x14,
                            0,    0,    0,    0,    0,    0,    0,    0,    0,    0,    0,    0,    0,    0,    0,    0x10};

void mod_l(uint8_t* r, int64_t x[64]) {
    for (int i = 63; i >= 32; --i) {
        int64_t carry = 0;
        int j;
        for (j = i - 32; j < i - 12; ++j) {
            x[j] += carry - 16 * x[i] * kL[j - (i - 32)];
            carry = (x[j] + 128) >> 8;
            x[j] -= carry * 256;
        }
        x[j] += carry;
        x[i] = 0;
    }
    int64_t carry = 0;
    for (int j = 0; j < 32; ++j) {
        x[j] += carry - (x[31] >> 4) * kL[j];
        carry = x[j] >> 8;
        x[j] &= 255;
    }
    for (int j = 0; j < 32; ++j) x[j] -= carry * kL[j];
    for (int i = 0; i < 32; ++i) {
        x[i + 1] += x[i] >> 8;
        r[i] = uint8_t(x[i] & 255);
    }
}

void reduce(uint8_t* r) {
    int64_t x[64];
    for (int i = 0; i < 64; ++i) x[i] = int64_t(uint64_t(r[i]));
    for (int i = 0; i < 64; ++i) r[i] = 0;
    mod_l(r, x);
}

// x from y on the curve (−x² + y² = 1 + d x² y²) with sign sign (parity of x); false if there is no x.
// Method like TweetNaCl unpackneg: x = num · den³ · (num · den⁷)^((p−5)/8), if necessary times √−1.
bool decompress(gf x, const gf y, int sign, const Curve& k) {
    gf t, chk, num, den, den2, den4, den6;
    S(num, y);
    M(den, num, k.d);
    Z(num, num, k.one);
    A(den, k.one, den);
    S(den2, den);
    S(den4, den2);
    M(den6, den4, den2);
    M(t, den6, num);
    M(t, t, den);
    pow2523(t, t);
    M(t, t, num);
    M(t, t, den);
    M(t, t, den);
    M(x, t, den);
    S(chk, x);
    M(chk, chk, den);
    if (neq(chk, num)) M(x, x, k.sqrtm1);
    S(chk, x);
    M(chk, chk, den);
    if (neq(chk, num)) return false;
    if (par(x) != sign) Z(x, k.zero, x);
    return true;
}

// Point from 32 bytes, negated (for verification: h·(−A) + S·B)
bool unpackneg(gf r[4], const uint8_t p[32]) {
    const Curve& k = curve();
    set(r[2], k.one);
    unpack25519(r[1], p);
    if (!decompress(r[0], r[1], p[31] >> 7, k)) return false;
    Z(r[0], k.zero, r[0]);
    M(r[3], r[0], r[1]);
    return true;
}

const Curve& curve() {
    static const Curve k = [] {
        Curve c;
        small(c.zero, 0);
        small(c.one, 1);
        // d = −121665 / 121666
        gf a, b;
        small(a, 121665);
        Z(a, c.zero, a);
        small(b, 121666);
        inv(b, b);
        M(c.d, a, b);
        A(c.d2, c.d, c.d);
        // √−1 = 2^((p−1)/4), exponent 2^253 − 5: bits 252 … 0 set except bit 2
        gf two;
        small(two, 2);
        set(c.sqrtm1, c.one);
        for (int bit = 252; bit >= 0; --bit) {
            S(c.sqrtm1, c.sqrtm1);
            if (bit != 2) M(c.sqrtm1, c.sqrtm1, two);
        }
        // Base point: y = 4/5, x even
        gf five;
        small(c.by, 4);
        small(five, 5);
        inv(five, five);
        M(c.by, c.by, five);
        decompress(c.bx, c.by, 0, c);
        return c;
    }();
    return k;
}

}  // namespace

std::array<uint8_t, 32> sha256(const uint8_t* data, size_t size) {
    uint32_t h[8];
    std::memcpy(h, kSha256H, sizeof h);
    size_t i = 0;
    for (; i + 64 <= size; i += 64) sha256_block(h, data + i);
    uint8_t tail[128] = {0};
    const size_t rest = size - i;
    std::memcpy(tail, data + i, rest);
    tail[rest] = 0x80;
    const size_t blocks = rest + 9 > 64 ? 2 : 1;
    const uint64_t bits = uint64_t(size) * 8;
    for (int b = 0; b < 8; ++b) tail[blocks * 64 - 1 - b] = uint8_t(bits >> (8 * b));
    for (size_t b = 0; b < blocks; ++b) sha256_block(h, tail + 64 * b);
    std::array<uint8_t, 32> out{};
    for (int k = 0; k < 8; ++k)
        for (int b = 0; b < 4; ++b) out[size_t(4 * k + b)] = uint8_t(h[k] >> (24 - 8 * b));
    return out;
}

std::array<uint8_t, 64> sha512(const uint8_t* data, size_t size) {
    uint64_t h[8];
    std::memcpy(h, kSha512H, sizeof h);
    size_t i = 0;
    for (; i + 128 <= size; i += 128) sha512_block(h, data + i);
    uint8_t tail[256] = {0};
    const size_t rest = size - i;
    std::memcpy(tail, data + i, rest);
    tail[rest] = 0x80;
    const size_t blocks = rest + 17 > 128 ? 2 : 1;
    const uint64_t bits = uint64_t(size) * 8;  // upper 64 bits of the length stay 0
    for (int b = 0; b < 8; ++b) tail[blocks * 128 - 1 - b] = uint8_t(bits >> (8 * b));
    for (size_t b = 0; b < blocks; ++b) sha512_block(h, tail + 128 * b);
    std::array<uint8_t, 64> out{};
    for (int k = 0; k < 8; ++k)
        for (int b = 0; b < 8; ++b) out[size_t(8 * k + b)] = uint8_t(h[k] >> (56 - 8 * b));
    return out;
}

std::string hex(const uint8_t* data, size_t size) {
    static const char* d = "0123456789abcdef";
    std::string s(size * 2, '0');
    for (size_t i = 0; i < size; ++i) {
        s[2 * i] = d[data[i] >> 4];
        s[2 * i + 1] = d[data[i] & 15];
    }
    return s;
}

bool from_hex(const std::string& text, uint8_t* out, size_t size) {
    if (text.size() != 2 * size) return false;
    auto v = [](char c) { return c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1; };
    for (size_t i = 0; i < size; ++i) {
        const int a = v(text[2 * i]), b = v(text[2 * i + 1]);
        if (a < 0 || b < 0) return false;
        out[i] = uint8_t(a * 16 + b);
    }
    return true;
}

bool ed25519_verify(const uint8_t sig[64], const uint8_t* msg, size_t size, const uint8_t pk[32]) {
    // require S < L (RFC 8032, no malleable signatures)
    for (int i = 31; i >= 0; --i) {
        if (sig[32 + i] < kL[i]) break;
        if (sig[32 + i] > kL[i] || i == 0) return false;
    }
    gf p[4], q[4];
    if (!unpackneg(q, pk)) return false;
    std::vector<uint8_t> m(size + 64);
    std::memcpy(m.data(), sig, 32);
    std::memcpy(m.data() + 32, pk, 32);
    if (size) std::memcpy(m.data() + 64, msg, size);
    auto h = sha512(m.data(), m.size());
    reduce(h.data());
    scalarmult(p, q, h.data());
    scalarbase(q, sig + 32);
    add(p, q);
    uint8_t t[32];
    pack(t, p);
    return std::memcmp(t, sig, 32) == 0;
}

}  // namespace nlg::crypto
