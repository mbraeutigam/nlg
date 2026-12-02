// Sections for Systrace/Perfetto (docs/38): ATrace_beginSection/endSection from <android/trace.h>. Without
// recording they only cost a query; on the Mac (tests without Android) they are omitted.
#pragma once

#if defined(__ANDROID__)
#include <android/trace.h>
#endif

namespace nlg::trace {

// Section for the duration of the scope; the name must stay valid until the end (string literal).
class Scope {
public:
    explicit Scope(const char* name) {
#if defined(__ANDROID__)
        ATrace_beginSection(name);
#else
        (void)name;
#endif
    }
    ~Scope() {
#if defined(__ANDROID__)
        ATrace_endSection();
#endif
    }
    Scope(const Scope&) = delete;
    Scope& operator=(const Scope&) = delete;
};

}  // namespace nlg::trace
