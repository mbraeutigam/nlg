#include <cstring>

#include "nlg_test.h"

// Without arguments all tests; otherwise only those whose name contains one of the arguments (e.g. "develop_memory").
int main(int argc, char** argv) {
    int failed_cases = 0, run = 0;
    for (const auto& c : nlg::test::registry()) {
        bool wanted = argc <= 1;
        for (int i = 1; i < argc && !wanted; ++i) wanted = std::strstr(c.name, argv[i]) != nullptr;
        if (!wanted) continue;
        ++run;
        const int before = nlg::test::failures();
        std::printf("[ RUN  ] %s\n", c.name);
        c.fn();
        const bool ok = nlg::test::failures() == before;
        if (!ok) ++failed_cases;
        std::printf("[ %s ] %s\n", ok ? " OK " : "FAIL", c.name);
    }
    std::printf("%d Tests, %d failed\n", run, failed_cases);
    return (failed_cases == 0 && run > 0) ? 0 : 1;
}
