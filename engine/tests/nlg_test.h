// Minimal test framework for the native tests (no dependencies; GoogleTest follows if needed).
#pragma once

#include <cstdio>
#include <functional>
#include <string>
#include <vector>

namespace nlg::test {

struct Case {
    const char* name;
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

struct Register {
    Register(const char* name, std::function<void()> fn) { registry().push_back({name, std::move(fn)}); }
};

}  // namespace nlg::test

#define NLG_CAT_(a, b) a##b
#define NLG_CAT(a, b) NLG_CAT_(a, b)
#define TEST(name)                                                                          \
    static void name();                                                                     \
    static ::nlg::test::Register NLG_CAT(reg_, name)(#name, name);                      \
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
