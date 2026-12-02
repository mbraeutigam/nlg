// Shared helpers of the C interface (engine.cpp, viewfinder_api.cpp, developer_api.cpp).
#pragma once

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <exception>
#include <string>
#include <vector>

namespace nlg::api {

// Copies text to out, null-terminated (at most size bytes, truncated if needed); does nothing without a buffer.
// A cut never splits a UTF-8 sequence (NewStringUTF aborts on it under CheckJNI).
inline void copy_text(const std::string& text, char* out, int size) {
    if (!out || size <= 0) return;
    size_t n = std::min(std::strlen(text.c_str()), static_cast<size_t>(size) - 1);
    if (n < text.size())
        while (n > 0 && (static_cast<unsigned char>(text[n]) & 0xC0) == 0x80) --n;
    std::memcpy(out, text.data(), n);
    out[n] = 0;
}

// For entry points without a message: reports an exception (out of memory, ...) as false instead of letting it run
// through JNI, where std::terminate would end the app.
template <class F>
bool guarded_quiet(F&& f) noexcept {
    try {
        f();
        return true;
    } catch (const std::exception&) {
        return false;
    }
}

// Splits a list "a,b,c"; empty entries are dropped, nullptr yields an empty list.
inline std::vector<std::string> split_list(const char* text) {
    std::vector<std::string> out;
    if (!text) return out;
    const std::string list(text);
    for (size_t start = 0; start <= list.size();) {
        const size_t end = std::min(list.find(',', start), list.size());
        if (end > start) out.push_back(list.substr(start, end - start));
        start = end + 1;
    }
    return out;
}

}  // namespace nlg::api
