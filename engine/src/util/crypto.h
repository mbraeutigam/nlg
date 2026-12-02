// Cryptography for signed preset packs (docs/01 §9): SHA-256, SHA-512 (FIPS 180-4) and Ed25519 verification
// (RFC 8032). Verification only, no signing; method after TweetNaCl (public domain), curve constants computed at
// runtime from their definition.
#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <string>

namespace nlg::crypto {

std::array<uint8_t, 32> sha256(const uint8_t* data, size_t size);
std::array<uint8_t, 64> sha512(const uint8_t* data, size_t size);

std::string hex(const uint8_t* data, size_t size);
bool from_hex(const std::string& text, uint8_t* out, size_t size);

// true if signature (64 bytes) is a valid Ed25519 signature of message under public_key (32 bytes).
bool ed25519_verify(const uint8_t signature[64], const uint8_t* message, size_t size, const uint8_t public_key[32]);

}  // namespace nlg::crypto
