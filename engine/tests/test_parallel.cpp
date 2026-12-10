#include <atomic>
#include <stdexcept>
#include <thread>
#include <vector>

#include "nlg_test.h"
#include "util/parallel.h"

using nlg::develop::parallel_rows;

namespace {

// Counts how often each row was processed and checks that each was visited exactly once
bool all_rows_once(int rows) {
    std::vector<std::atomic<int>> seen(static_cast<size_t>(rows));
    parallel_rows(rows, [&](int a, int b) {
        for (int y = a; y < b; ++y) seen[size_t(y)].fetch_add(1);
    });
    for (auto& s : seen)
        if (s.load() != 1) return false;
    return true;
}

}  // namespace

// An exception in the body arrives at the caller, and the pool is usable again afterwards
TEST(parallel_rows_rethrows_and_pool_stays_usable) {
    constexpr int rows = 4096;
    bool caught = false;
    try {
        parallel_rows(rows, [&](int a, int) {
            if (a >= rows / 4) throw std::runtime_error("body");
        });
    } catch (const std::runtime_error&) {
        caught = true;
    }
    CHECK(caught);
    CHECK(nlg::develop::detail::RowPool::get().run([] {}));
    CHECK(all_rows_once(rows));
}

// Nested call (fallback path with own threads): the exception comes through, the pool stays usable
TEST(parallel_rows_nested_fallback_rethrows) {
    constexpr int rows = 1024;
    bool caught = false;
    try {
        parallel_rows(rows, [&](int, int) {
            parallel_rows(rows, [&](int a, int) {
                if (a >= rows / 2) throw std::runtime_error("inner");
            });
        });
    } catch (const std::runtime_error&) {
        caught = true;
    }
    CHECK(caught);
    CHECK(nlg::develop::detail::RowPool::get().run([] {}));
    CHECK(all_rows_once(rows));
}

// Fallback path with the viewfinder running: fewer own threads (reserve as in the pool), every row still exactly once
TEST(parallel_rows_nested_fallback_with_viewfinder_reserve) {
    constexpr int outer = 64, inner = 2048;
    nlg::activity::viewfinder_presented();
    std::vector<std::atomic<int>> seen(size_t(outer) * inner);
    parallel_rows(outer, [&](int a, int b) {
        for (int o = a; o < b; ++o)
            parallel_rows(inner, [&](int i0, int i1) {
                for (int i = i0; i < i1; ++i) seen[size_t(o) * inner + size_t(i)].fetch_add(1);
            });
    }, 1);
    bool once = true;
    for (auto& s : seen) once = once && s.load() == 1;
    CHECK(once);
}

// NoSpawnScope (docs/49 RAW-15): with the pool busy, a helper thread runs its section alone, every row exactly once
TEST(parallel_rows_no_spawn_on_helper) {
    constexpr int outer = 32, inner = 1024;
    std::vector<std::atomic<int>> seen(size_t(outer) * inner);
    std::atomic<int> foreign{0};
    parallel_rows(outer, [&](int a, int b) {  // the pool is busy with this section: nested calls take the fallback
        nlg::develop::NoSpawnScope helper;
        const auto self = std::this_thread::get_id();
        for (int o = a; o < b; ++o)
            parallel_rows(inner, [&](int i0, int i1) {
                if (std::this_thread::get_id() != self) foreign.fetch_add(1);
                for (int i = i0; i < i1; ++i) seen[size_t(o) * inner + size_t(i)].fetch_add(1);
            });
    }, 1);
    bool once = true;
    for (auto& s : seen) once = once && s.load() == 1;
    CHECK(once);
    CHECK(foreign.load() == 0);
    CHECK(!nlg::develop::detail::no_spawn());  // the scope restores the flag
}
