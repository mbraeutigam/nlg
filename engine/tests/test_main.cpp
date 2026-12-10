#include <cstdlib>
#include <cstring>
#include <exception>
#include <set>
#include <string>

#include "nlg_test.h"

// Without arguments all tests; otherwise only those whose name contains one of the arguments (e.g. "develop_memory").
// NLG_STRICT=1: a skipped test (missing data or hardware) fails the run; optional skips (private data) do not.
// --list: print "LIST <test> <source file>" for the selected tests and run nothing (run_tests.sh uploads only the
// test data that these files need).
int main(int argc, char** argv) {
    int failed_cases = 0, run = 0;
    const bool list = argc > 1 && std::strcmp(argv[1], "--list") == 0;
    const int first = list ? 2 : 1;
    for (const auto& c : nlg::test::registry()) {
        bool wanted = argc <= first;
        for (int i = first; i < argc && !wanted; ++i) wanted = std::strstr(c.name, argv[i]) != nullptr;
        if (!wanted) continue;
        if (list) {
            const char* slash = std::strrchr(c.file, '/');
            std::printf("LIST %s %s\n", c.name, slash ? slash + 1 : c.file);
            continue;
        }
        ++run;
        const int before = nlg::test::failures();
        nlg::test::current() = c.name;
        std::printf("[ RUN  ] %s\n", c.name);
        try {
            c.fn();
        } catch (const std::exception& e) {
            std::printf("    ERROR exception in %s: %s\n", c.name, e.what());
            ++nlg::test::failures();
        } catch (...) {
            std::printf("    ERROR unknown exception in %s\n", c.name);
            ++nlg::test::failures();
        }
        const bool ok = nlg::test::failures() == before;
        if (!ok) ++failed_cases;
        std::printf("[ %s ] %s\n", ok ? " OK " : "FAIL", c.name);
    }
    if (list) return 0;
    std::set<std::string> skipped, required;
    for (const auto& s : nlg::test::skips()) {
        skipped.insert(s.test);
        if (!s.optional) required.insert(s.test);
        std::printf("SKIPPED %s%s: %s\n", s.test.c_str(), s.optional ? " (optional)" : "", s.msg.c_str());
    }
    const char* strict_env = std::getenv("NLG_STRICT");
    const bool strict = strict_env != nullptr && std::strcmp(strict_env, "1") == 0;
    std::printf("%d Tests, %d failed, %zu skipped\n", run, failed_cases, skipped.size());
    if (strict && !required.empty())
        std::printf("NLG_STRICT=1: %zu tests skipped for missing data or hardware\n", required.size());
    return (failed_cases == 0 && run > 0 && !(strict && !required.empty())) ? 0 : 1;
}
