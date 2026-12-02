// M0 self-test: small compute shader (shaders/smoke.comp) on the GPU, result verified on the CPU.
#pragma once

#include "vk/context.h"

#include <string>

namespace nlg::vk {

struct SmokeResult {
    bool ok = false;           // shader ran and all values are correct
    uint32_t checked = 0;      // checked values
    float max_error = 0.0f;    // largest deviation
    std::string message;
};

SmokeResult run_compute_smoke(const Context& ctx, uint32_t n = 4096);

}  // namespace nlg::vk
