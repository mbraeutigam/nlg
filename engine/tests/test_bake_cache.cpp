// Prebaking for the preset carousel (docs/17 §4.3, §6): cache and C API.
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstring>
#include <fstream>
#include <mutex>
#include <stdexcept>
#include <memory>
#include <string>
#include <thread>

#include "film/bake_cache.h"
#include "film/pack.h"
#include "nlg/nlg.h"
#include "nlg_test.h"

using nlg::preview::bake_key;
using nlg::preview::BakeCache;
using nlg::preview::PreviewTables;

static const char* kPacks = "/data/local/tmp/nlg_data/packs";

static std::shared_ptr<const PreviewTables> tables_named(const std::string& film) {
    auto t = std::make_shared<PreviewTables>();
    t->film = film;
    return t;
}

TEST(bake_cache_keeps_the_most_recent) {
    BakeCache cache(3);
    cache.put("a", tables_named("a"));
    cache.put("b", tables_named("b"));
    cache.put("c", tables_named("c"));
    CHECK(cache.get("a") != nullptr);  // a used most recently
    cache.put("d", tables_named("d"));  // evicts b
    CHECK(cache.size() == 3);
    CHECK(!cache.contains("b"));
    CHECK(cache.contains("a") && cache.contains("c") && cache.contains("d"));
    cache.put("a", tables_named("a2"));  // replaced, no duplicate
    CHECK(cache.size() == 3);
    CHECK(cache.get("a")->film == "a2");
    cache.clear();
    CHECK(cache.size() == 0 && cache.get("a") == nullptr);
}

// Two threads, same key: exactly one bake, both get the same tables (docs/17 §4.3; replaces
// the app waiting for the prebake)
TEST(bake_cache_bakes_same_key_once) {
    BakeCache cache(3);
    std::atomic<int> bakes{0};
    std::mutex m;
    std::condition_variable cv;
    bool release = false;
    auto bake = [&](std::string&) -> std::shared_ptr<const PreviewTables> {
        ++bakes;
        std::unique_lock<std::mutex> lock(m);
        cv.wait_for(lock, std::chrono::seconds(5), [&] { return release; });
        return tables_named("a");
    };
    std::shared_ptr<const PreviewTables> first, second;
    bool hit1 = true, hit2 = false;
    std::string e1, e2;
    std::thread t1([&] { first = cache.get_or_bake("a", bake, hit1, e1); });
    while (bakes.load() == 0) std::this_thread::sleep_for(std::chrono::milliseconds(1));
    std::thread t2([&] { second = cache.get_or_bake("a", bake, hit2, e2); });
    std::this_thread::sleep_for(std::chrono::milliseconds(50));  // t2 is now waiting for t1
    {
        std::lock_guard<std::mutex> lock(m);
        release = true;
    }
    cv.notify_all();
    t1.join();
    t2.join();
    CHECK(bakes.load() == 1);
    CHECK(first != nullptr && first == second);
    CHECK(!hit1 && hit2);
    CHECK(cache.contains("a") && cache.size() == 1);
    bool hit3 = false;
    std::string e3;
    CHECK(cache.get_or_bake("a", bake, hit3, e3) == first && hit3 && bakes.load() == 1);
}

// Different keys bake concurrently: the baking of "a" waits until "b" has started
TEST(bake_cache_bakes_different_keys_in_parallel) {
    BakeCache cache(3);
    std::mutex m;
    std::condition_variable cv;
    bool b_started = false, a_saw_b = false;
    auto bake_a = [&](std::string&) -> std::shared_ptr<const PreviewTables> {
        std::unique_lock<std::mutex> lock(m);
        a_saw_b = cv.wait_for(lock, std::chrono::seconds(5), [&] { return b_started; });
        return tables_named("a");
    };
    auto bake_b = [&](std::string&) -> std::shared_ptr<const PreviewTables> {
        {
            std::lock_guard<std::mutex> lock(m);
            b_started = true;
        }
        cv.notify_all();
        return tables_named("b");
    };
    bool ha = false, hb = false;
    std::string ea, eb;
    std::thread ta([&] { cache.get_or_bake("a", bake_a, ha, ea); });
    std::thread tb([&] { cache.get_or_bake("b", bake_b, hb, eb); });
    ta.join();
    tb.join();
    CHECK(a_saw_b);
    CHECK(cache.contains("a") && cache.contains("b"));
}

// Errors of the baking thread also reach the waiting one; afterwards nothing hangs, the next call bakes again
TEST(bake_cache_error_reaches_waiter) {
    BakeCache cache(3);
    std::atomic<int> bakes{0};
    std::mutex m;
    std::condition_variable cv;
    bool release = false;
    auto failing = [&](std::string& error) -> std::shared_ptr<const PreviewTables> {
        ++bakes;
        std::unique_lock<std::mutex> lock(m);
        cv.wait_for(lock, std::chrono::seconds(5), [&] { return release; });
        error = "broken";
        return nullptr;
    };
    std::shared_ptr<const PreviewTables> r1 = tables_named("x"), r2 = tables_named("x");
    bool h1 = true, h2 = true;
    std::string e1, e2;
    std::thread t1([&] { r1 = cache.get_or_bake("a", failing, h1, e1); });
    while (bakes.load() == 0) std::this_thread::sleep_for(std::chrono::milliseconds(1));
    std::thread t2([&] { r2 = cache.get_or_bake("a", failing, h2, e2); });
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
    {
        std::lock_guard<std::mutex> lock(m);
        release = true;
    }
    cv.notify_all();
    t1.join();
    t2.join();
    CHECK(bakes.load() == 1);
    CHECK(r1 == nullptr && r2 == nullptr);
    CHECK(e1 == "broken" && e2 == "broken");
    CHECK(!h1 && !h2);
    CHECK(!cache.contains("a"));
    // Exception: reaches the baking thread and leaves no running entry behind
    bool threw = false;
    try {
        bool h = false;
        std::string e;
        cache.get_or_bake("a", [](std::string&) -> std::shared_ptr<const PreviewTables> {
            throw std::runtime_error("gone");
        }, h, e);
    } catch (const std::runtime_error&) {
        threw = true;
    }
    CHECK(threw);
    bool h = false;
    std::string e;
    const auto ok = cache.get_or_bake("a", [](std::string&) { return tables_named("a"); }, h, e);
    CHECK(ok != nullptr && !h && cache.contains("a"));
}

TEST(bake_key_counts_light_in_10_mired_steps) {
    auto key = [](double cct) { return bake_key("/p", "warm400", "neutral", cct, 0.0, "", "", false, ""); };
    CHECK(key(5000.0) == key(5010.0));   // 200.0 and 199.6 mired → step 20
    CHECK(key(5000.0) != key(5300.0));   // 188.7 mired → step 19
    CHECK(key(3200.0) != key(5000.0));
    // Everything else counts exactly
    CHECK(bake_key("/p", "warm400", "neutral", 5000, 0, "", "", false, "") !=
          bake_key("/p", "warm400", "neutral", 5000, 0, "rot", "", false, ""));
    CHECK(bake_key("/p", "warm400", "neutral", 5000, 0, "", "", false, "") !=
          bake_key("/p", "warm400", "neutral", 5000, 0, "", "", true, ""));
    CHECK(bake_key("/p", "warm400", "neutral", 5000, 0, "", "", false, "") !=
          bake_key("/p", "warm400", "neutral", 5000, 0, "", "", false, "{\"groups\":{}}"));
}

TEST(viewfinder_prebake_then_set_uses_cache) {
    if (!std::ifstream(std::string(kPacks) + "/index.json")) {
        ::nlg::test::skip("pack is missing");
        return;
    }
    // Look as from the app: no filters, no aging, no adjustments
    auto look = [](const char* film, const char* output, double cct_k) {
        return nlg_look{kPacks, film, output, "", "", 0, cct_k, 0.0, nullptr};
    };
    const nlg_look teal = look("teal100", "lighttable", 5503.0);
    const nlg_look teal_step = look("teal100", "lighttable", 5520.0);
    const nlg_look warm = look("warm400", "neutral", 5503.0);
    const nlg_look missing = look("gibtsnicht", "neutral", 5503.0);
    nlg_viewfinder* v = nullptr;
    char msg[512] = {};
    if (nlg_viewfinder_create(&v, msg, sizeof(msg)) != NLG_OK) {
        ::nlg::test::skip(std::string("no viewfinder (") + msg + ")");
        return;
    }
    CHECK(!nlg_viewfinder_film_pack_ready(v, &teal));
    // Prebake on another thread, as in the app
    nlg_result r = NLG_ERROR_INVALID;
    std::thread worker([&] {
        char m[512] = {};
        r = nlg_viewfinder_prebake_film_pack(v, &teal, m, sizeof(m));
    });
    // a real bake at the same time
    CHECK_MSG(nlg_viewfinder_set_film_pack(v, &warm, msg,
                                             sizeof(msg)) == NLG_OK, msg);
    worker.join();
    CHECK(r == NLG_OK);
    CHECK(nlg_viewfinder_film_pack_ready(v, &teal));
    CHECK(nlg_viewfinder_film_pack_ready(v, &teal_step));  // same step

    CHECK_MSG(nlg_viewfinder_set_film_pack(v, &teal, msg,
                                             sizeof(msg)) == NLG_OK, msg);
    nlg_viewfinder_stats s{};
    nlg_viewfinder_get_stats(v, &s);
    CHECK(s.film_changes == 2);
    CHECK(s.prebake_misses == 1);  // warm400 fresh
    CHECK(s.prebake_hits == 1);    // teal100 from memory

    // Back to the previous film: is also ready
    CHECK(nlg_viewfinder_film_pack_ready(v, &warm));
    nlg_viewfinder_clear_prebaked(v);
    CHECK(!nlg_viewfinder_film_pack_ready(v, &warm));
    CHECK(nlg_viewfinder_prebake_film_pack(v, &missing, msg,
                                             sizeof(msg)) != NLG_OK);
    nlg_viewfinder_destroy(v);
}

TEST(prebaked_tables_equal_direct_bake) {
    if (!std::ifstream(std::string(kPacks) + "/index.json")) SKIP(std::string(kPacks) + "/index.json is missing");
    nlg::preview::Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPacks, err), err);
    PreviewTables a, b;
    CHECK_MSG(pack.bake("cinemanight400", "cinema", 3200.0, a, err), err);
    // second run in parallel with another bake on the same pack instance (Pack::bake is const)
    PreviewTables other;
    std::thread t([&] { std::string e; pack.bake("bwneutral400", "neutral", 5503.0, other, e); });
    CHECK_MSG(pack.bake("cinemanight400", "cinema", 3200.0, b, err), err);
    t.join();
    CHECK(a.film == b.film && a.output == b.output);
    CHECK(a.scene_to_model_rgb == b.scene_to_model_rgb);
    CHECK(a.s_min == b.s_min && a.h_white == b.h_white);
}
