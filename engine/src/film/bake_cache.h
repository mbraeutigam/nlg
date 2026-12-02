// Cache of baked preview tables (docs/17 §4.3): the preset carousel prebakes the neighbors of the selection
// so the viewfinder switches without waiting when swiping. Holds the most recently used entries, thread-safe.
#pragma once

#include <cmath>
#include <cstddef>
#include <exception>
#include <functional>
#include <future>
#include <list>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <utility>

#include "film/tables.h"

namespace nlg::preview {

// Key of a bake recipe. The light counts in steps of 10 mired (same threshold as the light tracking
// of the viewfinder, docs/12 §9), so the running estimate does not invalidate every entry.
inline std::string bake_key(const std::string& pack_dir, const std::string& film, const std::string& output, double cct_k,
                            double exposure_index, const std::string& filters, const std::string& aging, bool cross,
                            const std::string& adjust) {
    const long mired_step = cct_k > 0.0 ? std::lround(1e6 / cct_k / 10.0) : 0;
    std::string key;
    key.reserve(pack_dir.size() + film.size() + output.size() + filters.size() + aging.size() + adjust.size() + 48);
    key += pack_dir; key += '\x1f';
    key += film; key += '\x1f';
    key += output; key += '\x1f';
    key += std::to_string(mired_step); key += '\x1f';
    key += std::to_string(std::lround(exposure_index * 100.0)); key += '\x1f';
    key += filters; key += '\x1f';
    key += aging; key += '\x1f';
    key += cross ? '1' : '0'; key += '\x1f';
    key += adjust;
    return key;
}

class BakeCache {
public:
    explicit BakeCache(size_t capacity = 6) : capacity_(capacity) {}

    // Get entry (null if not present); counts as a use.
    std::shared_ptr<const PreviewTables> get(const std::string& key) {
        std::lock_guard<std::mutex> lock(mutex_);
        return find_locked(key);
    }

    using Bake = std::function<std::shared_ptr<const PreviewTables>(std::string& error)>;

    // Get entry, otherwise bake with bake and store. If another thread is already baking the same key, this
    // call waits for its result instead of baking itself; different keys bake in parallel. hit: without
    // baking of its own (was ready or came from the other thread). Errors (null with text, or exception) of the baking
    // one also reach the waiting ones; the running entry disappears in any case, the next call bakes anew.
    std::shared_ptr<const PreviewTables> get_or_bake(const std::string& key, const Bake& bake, bool& hit,
                                                     std::string& error) {
        std::promise<Baked> promise;
        std::shared_future<Baked> waiting;
        {
            std::lock_guard<std::mutex> lock(mutex_);
            if (auto found = find_locked(key)) {
                hit = true;
                return found;
            }
            const auto it = baking_.find(key);
            if (it != baking_.end()) waiting = it->second;
            else baking_.emplace(key, promise.get_future().share());
        }
        if (waiting.valid()) {  // already baking: take over its result (throws its exception)
            const Baked& b = waiting.get();
            hit = b.tables != nullptr;
            if (!b.tables) error = b.error;
            return b.tables;
        }
        hit = false;
        Baked b;
        try {
            b.tables = bake(b.error);
        } catch (...) {
            finish(key, nullptr);
            promise.set_exception(std::current_exception());
            throw;
        }
        finish(key, b.tables);
        if (!b.tables) error = b.error;
        promise.set_value(b);
        return b.tables;
    }

    // Only look, without changing the order.
    bool contains(const std::string& key) const {
        std::lock_guard<std::mutex> lock(mutex_);
        for (const auto& e : entries_)
            if (e.first == key) return true;
        return false;
    }

    void put(const std::string& key, std::shared_ptr<const PreviewTables> tables) {
        std::lock_guard<std::mutex> lock(mutex_);
        put_locked(key, std::move(tables));
    }

    void clear() {
        std::lock_guard<std::mutex> lock(mutex_);
        entries_.clear();
    }

    size_t size() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return entries_.size();
    }

private:
    struct Baked {
        std::shared_ptr<const PreviewTables> tables;  // null = error
        std::string error;
    };

    std::shared_ptr<const PreviewTables> find_locked(const std::string& key) {
        for (auto it = entries_.begin(); it != entries_.end(); ++it) {
            if (it->first != key) continue;
            entries_.splice(entries_.begin(), entries_, it);
            return entries_.front().second;
        }
        return nullptr;
    }

    void put_locked(const std::string& key, std::shared_ptr<const PreviewTables> tables) {
        entries_.remove_if([&](const auto& e) { return e.first == key; });
        entries_.emplace_front(key, std::move(tables));
        while (entries_.size() > capacity_) entries_.pop_back();
    }

    // Baking finished: store the result (if present) and remove the running entry, in one step, so that
    // no caller in between finds neither an entry nor a running bake and bakes twice.
    void finish(const std::string& key, std::shared_ptr<const PreviewTables> tables) {
        std::lock_guard<std::mutex> lock(mutex_);
        if (tables) put_locked(key, std::move(tables));
        baking_.erase(key);
    }

    mutable std::mutex mutex_;
    size_t capacity_;
    std::list<std::pair<std::string, std::shared_ptr<const PreviewTables>>> entries_;
    std::map<std::string, std::shared_future<Baked>> baking_;  // running bake per key
};

}  // namespace nlg::preview
