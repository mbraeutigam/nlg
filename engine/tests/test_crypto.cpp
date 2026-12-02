// Cryptography for signed packs (docs/01 §9): SHA-256/512 against FIPS examples, Ed25519 against RFC 8032.
#include <string>
#include <vector>

#include "util/crypto.h"
#include "nlg_test.h"

using namespace nlg::crypto;

namespace {
std::vector<uint8_t> bytes(const std::string& hexstr) {
    std::vector<uint8_t> v(hexstr.size() / 2);
    from_hex(hexstr, v.data(), v.size());
    return v;
}
}  // namespace

TEST(sha256_and_sha512_known_answers) {
    const std::string abc = "abc";
    const auto* p = reinterpret_cast<const uint8_t*>(abc.data());
    const auto h256 = sha256(p, 3);
    CHECK(hex(h256.data(), 32) == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    const auto h512 = sha512(p, 3);
    CHECK(hex(h512.data(), 64) ==
          "ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a2192992a274fc1a836ba3c23a3feebbd454d4423643ce80e2a9ac94fa54ca49f");
    const std::string a1000(1000, 'a');  // several blocks, padding across the block boundary
    const auto* q = reinterpret_cast<const uint8_t*>(a1000.data());
    CHECK(hex(sha256(q, 1000).data(), 32) == "41edece42d63e8d9bf515a9ba6932e1c20cbc9f5a5d134645adb5db1b9737ea3");
    CHECK(hex(sha512(q, 1000).data(), 64) ==
          "67ba5535a46e3f86dbfbed8cbbaf0125c76ed549ff8b0b9e03e0c88cf90fa634fa7b12b47d77b694de488ace8d9a65967dc96df599727d3292a8d9d447709c97");
    for (size_t n : {55u, 56u, 63u, 64u, 111u, 112u, 127u, 128u}) {  // boundary cases of the padding: only without a crash
        const std::string s(n, 'x');
        (void)sha256(reinterpret_cast<const uint8_t*>(s.data()), n);
        (void)sha512(reinterpret_cast<const uint8_t*>(s.data()), n);
    }
    // Padding across the block boundary (56 bytes for SHA-256, 112 bytes for SHA-512); reference values from shasum -a 256/512
    const std::string x56(56, 'x'), x112(112, 'x');
    const auto* r56 = reinterpret_cast<const uint8_t*>(x56.data());
    const auto* r112 = reinterpret_cast<const uint8_t*>(x112.data());
    CHECK(hex(sha256(r56, 56).data(), 32) == "04c26261370ee7541549d16dee320c723e3fd14671e66a099afe0a377c16888e");
    CHECK(hex(sha512(r56, 56).data(), 64) ==
          "a9436ec7761f9f0d5fa48e652d72b54622f763b36106e6551900b32f6cd7f4d88dbeaadeb866d7f5311663eda3bbcda04ffb5a8e6779e14b84e95da5327c083e");
    CHECK(hex(sha256(r112, 112).data(), 32) == "87bf6e70ecc829aa717756ac6797b82de8b30fca1281ea1659df31949839fc6b");
    CHECK(hex(sha512(r112, 112).data(), 64) ==
          "a3722b515ef40c910f2419f6e0da8ca51d410114ce6272faae64045f9e9f630e7fa8dd5a3243c9860b899d148c3da4bc0f9e07454542604d030bb55531fe0d5b");
}

TEST(ed25519_rfc8032_vectors) {
    const auto pk = bytes("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a");
    auto sig = bytes("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b");
    CHECK(ed25519_verify(sig.data(), nullptr, 0, pk.data()));
    // longer message (signature from the Python library cryptography)
    std::vector<uint8_t> msg(200);
    for (int i = 0; i < 200; ++i) msg[size_t(i)] = uint8_t(i);
    auto sig2 = bytes("e0d7d9fc1ab945879ab566fe6242865e9da4337f1f4992e6f2ffd53c8a523cd900568bb96c7ed81ee762a9911835811f8f4e820f8881a7a95e88274b16f76d0e");
    CHECK(ed25519_verify(sig2.data(), msg.data(), msg.size(), pk.data()));
    // Forgeries
    msg[7] ^= 1;
    CHECK(!ed25519_verify(sig2.data(), msg.data(), msg.size(), pk.data()));
    msg[7] ^= 1;
    sig2[40] ^= 0x10;
    CHECK(!ed25519_verify(sig2.data(), msg.data(), msg.size(), pk.data()));
    sig2[40] ^= 0x10;
    auto other = pk;
    other[0] ^= 1;
    CHECK(!ed25519_verify(sig2.data(), msg.data(), msg.size(), other.data()));
    sig[63] |= 0xF0;  // S ≥ L: reject malleable signature
    CHECK(!ed25519_verify(sig.data(), nullptr, 0, pk.data()));
}
