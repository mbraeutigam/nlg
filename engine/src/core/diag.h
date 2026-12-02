#pragma once

// Diagnostics for GPU hangs (2026-11-15: Pixel froze). Messages always go to logcat; when crash reports are enabled
// (docs/12 M6, local) also as gpu_<time>.txt in their folder, so they survive a restart.
// Messages within one minute end up in the same file.

namespace nlg::diag {

void gpu_note(const char* fmt, ...) __attribute__((format(printf, 1, 2)));

}  // namespace nlg::diag
