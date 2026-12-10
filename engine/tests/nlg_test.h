// Minimal test framework for the native tests (no dependencies; GoogleTest follows if needed).
#pragma once

#include <cstdio>
#include <functional>
#include <string>
#include <vector>

namespace nlg::test {

struct Case {
    const char* name;
    const char* file;  // source file (run_tests.sh maps it to the test data to upload)
    std::function<void()> fn;
};

inline std::vector<Case>& registry() {
    static std::vector<Case> cases;
    return cases;
}

inline int& failures() {
    static int count = 0;
    return count;
}

// Name of the running test and the skips of the run. A test that calls skip() counts as skipped (once), even if
// it goes on with other cases. NLG_STRICT=1 makes skips fail the run, except optional ones (private data).
inline const char*& current() {
    static const char* name = "";
    return name;
}

struct Skip {
    std::string test, msg;
    bool optional;
};

inline std::vector<Skip>& skips() {
    static std::vector<Skip> list;
    return list;
}

inline void skip(const std::string& msg, bool optional = false) {
    std::printf("    SKIP%s: %s\n", optional ? " (optional)" : "", msg.c_str());
    skips().push_back({current(), msg, optional});
}

struct Register {
    Register(const char* name, const char* file, std::function<void()> fn) {
        registry().push_back({name, file, std::move(fn)});
    }
};

}  // namespace nlg::test

#define NLG_CAT_(a, b) a##b
#define NLG_CAT(a, b) NLG_CAT_(a, b)
#define TEST(name)                                                                          \
    static void name();                                                                     \
    static ::nlg::test::Register NLG_CAT(reg_, name)(#name, __FILE__, name);                      \
    static void name()

#define CHECK(cond)                                                                         \
    do {                                                                                    \
        if (!(cond)) {                                                                      \
            std::printf("    ERROR %s:%d: %s\n", __FILE__, __LINE__, #cond);               \
            ++::nlg::test::failures();                                                    \
        }                                                                                   \
    } while (0)

#define CHECK_MSG(cond, msg)                                                                \
    do {                                                                                    \
        if (!(cond)) {                                                                      \
            std::printf("    ERROR %s:%d: %s (%s)\n", __FILE__, __LINE__, #cond,           \
                        std::string(msg).c_str());                                          \
            ++::nlg::test::failures();                                                    \
        }                                                                                   \
    } while (0)

// Skip the rest of the test because data or hardware is missing. Counted; fails the run with NLG_STRICT=1.
#define SKIP(msg)                                                                           \
    do {                                                                                    \
        ::nlg::test::skip(msg);                                                           \
        return;                                                                             \
    } while (0)

// As SKIP, for tests that need private data (not in the repository); NLG_STRICT ignores it.
#define SKIP_OPTIONAL(msg)                                                                  \
    do {                                                                                    \
        ::nlg::test::skip(msg, true);                                                     \
        return;                                                                             \
    } while (0)
