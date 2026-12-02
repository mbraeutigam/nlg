// Bokeh on the GPU (Vulkan compute), same model as render() in bokeh.cpp (docs/35 K6).
#pragma once

#include <string>
#include <vector>

#include "develop/bokeh.h"
#include "vk/context.h"

namespace nlg::develop {

// Composite layers like the CPU version: xyz (H × W × 3) is replaced. coc: blur circle of green per pixel,
// delta: offset per channel (longitudinal CA). false on a GPU error (xyz then stays unchanged); out_of_memory (optional)
// is then true if the buffers could not be allocated.
bool render_bokeh_gpu(const vk::Context& ctx, std::vector<float>& xyz, int w, int h, const std::vector<float>& coc,
                      const float (&delta)[3], const BokehOptions& o, std::string& error, bool* out_of_memory = nullptr);

}  // namespace nlg::develop
