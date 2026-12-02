// Public key for signed preset packs (docs/01 §9, Ed25519). The private key exists only locally
// (lab/keys/pack_ed25519.key, created with "nlglab pack-keygen"); signing is done with "nlglab pack-sign".
#pragma once

namespace nlg {
constexpr const char* kPackPublicKey = "b80db437384e53cf4d3c577ce638687e6c4cc333acea7026a465f3c629f60481";
}  // namespace nlg
