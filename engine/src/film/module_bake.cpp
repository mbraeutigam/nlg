#include "film/module_bake.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>

#include "film/module.h"
#include "film/pack.h"

namespace nlg::preview {

const ModuleBakeInfo* ModuleBakeTable::by_plugin(const std::string& plugin) const {
    for (int i = 0; i < count; ++i)
        if (entries[i].plugin && plugin == entries[i].plugin) return &entries[i];
    return nullptr;
}

const ModuleBakeInfo* ModuleBakeTable::by_module(int module) const {
    for (int i = 0; i < count; ++i)
        if (entries[i].module == module) return &entries[i];
    return nullptr;
}

const ModuleBakeInfo* ModuleBakeTable::by_id(const std::string& id) const {
    for (int i = 0; i < count; ++i)
        if (id == entries[i].id) return &entries[i];
    return nullptr;
}

ModuleBakeTable generated_bake_table() {
    ModuleBakeTable t;
    t.entries = module_bake_table(&t.count);
    return t;
}

int baked_size(const ModuleBakeInfo& info) {
    int n = 0;
    for (int i = 0; i < info.out_count; ++i) n = std::max(n, info.out[i].offset + info.out[i].size);
    return n;
}

namespace {

const BakeOutInfo* find_out(const ModuleBakeInfo& info, std::string_view name) {
    for (int i = 0; i < info.out_count; ++i)
        if (name == info.out[i].name) return &info.out[i];
    return nullptr;
}

// Mark the bake result of the module as selected; create baked values with 0 the first time
ModuleBaked& select(const ModuleBakeInfo& info, PreviewTables& tables) {
    ModuleBaked& b = tables.modules[size_t(info.module)];
    b.selected = true;
    if (b.values.empty()) b.values.assign(size_t(baked_size(info)), 0.0f);
    return b;
}

}  // namespace

ModuleBakeOut::ModuleBakeOut(const ModuleBakeInfo& info, PreviewTables& tables) : info_(info), tables_(tables) {
    select(info, tables);
}

void ModuleBakeOut::set(const char* name, float v) { set(name, &v, 1); }

void ModuleBakeOut::set(const char* name, const float* v, int n) {
    const BakeOutInfo* o = find_out(info_, name);
    if (!o || o->size != n) {
        if (error_.empty())
            error_ = std::string(info_.id) + "." + name +
                     (o ? ": " + std::to_string(n) + " values instead of " + std::to_string(o->size) : ": not a baked value (bake.out)");
        return;
    }
    std::vector<float>& values = tables_.modules[size_t(info_.module)].values;
    if (values.empty()) {  // after clear(): no baked values anymore
        if (error_.empty()) error_ = std::string(info_.id) + "." + name + ": module without data (clear)";
        return;
    }
    std::copy(v, v + n, values.begin() + o->offset);
}

bool ModuleBakeOut::writes(const std::string& name) const {
    for (int i = 0; i < info_.writes_count; ++i)
        if (name == info_.writes[i]) return true;
    return false;
}

bool ModuleBakeOut::put_table(const std::string& name, std::vector<int> shape, const std::vector<double>& values,
                              std::string& error) {
    if (!writes(name)) return error = std::string(info_.id) + "." + name + ": table not in bake.writes", false;
    preview::put_table(tables_, name, std::move(shape), values);
    return true;
}

std::vector<PreviewTables::SceneOp>* ModuleBakeOut::scene_ops(std::string& error) {
    if (!writes("scene_ops")) return error = std::string(info_.id) + ".scene_ops: not in bake.writes", nullptr;
    return &tables_.scene_ops;
}

void ModuleBakeOut::clear() { tables_.modules[size_t(info_.module)] = ModuleBaked{}; }

namespace {

const ModuleValueChoices* find_choices(const std::string& key) {
    int n = 0;
    const ModuleValueChoices* t = module_value_choices(&n);
    for (int i = 0; i < n; ++i)
        if (key == t[i].key) return &t[i];
    return nullptr;
}

const ModuleValueRange* find_range(const std::string& key) {
    int n = 0;
    const ModuleValueRange* t = module_value_ranges(&n);
    for (int i = 0; i < n; ++i)
        if (key == t[i].key) return &t[i];
    return nullptr;
}

const ListSchema* find_list_schema(const std::string& key) {
    int n = 0;
    const ListSchema* t = list_schema_table(&n);
    for (int i = 0; i < n; ++i)
        if (key == t[i].key) return &t[i];
    return nullptr;
}

std::string range_text(double lo, double hi) { return bound_text(lo) + " to " + bound_text(hi); }

// "both, soft or hard"
std::string choices_text(const ListField& f) {
    std::string out;
    for (int i = 0; i < f.choice_count; ++i) {
        if (i > 0) out += i + 1 == f.choice_count ? " or " : ", ";
        out += f.choices[i];
    }
    return out;
}

bool finite_in(const json::Value& v, double lo, double hi) {
    return v.is_number() && std::isfinite(v.number) && v.number >= lo && v.number <= hi;
}

// Field f of a list element; if a required field is missing, the check of its kind reports it
bool check_list_field(const json::Value& item, const ListField& f, const std::string& where, std::string& error) {
    using T = json::Value::Type;
    const json::Value* v = item.find(f.name);
    if (!v && f.optional) return true;  // default of the module
    const std::string at = where + "." + f.name;
    switch (f.kind) {
        case ListFieldKind::Number:
            if (!v || !finite_in(*v, f.lo, f.hi))
                return error = at + ": number in " + range_text(f.lo, f.hi) + " expected", false;
            return true;
        case ListFieldKind::Enum: {
            bool ok = v && v->type == T::String;
            bool found = false;
            for (int i = 0; ok && !found && i < f.choice_count; ++i) found = v->string == f.choices[i];
            if (!found) return error = at + ": " + choices_text(f) + " expected", false;
            return true;
        }
        case ListFieldKind::Points: {
            if (!v || !v->is_array() || v->array.size() < size_t(f.min_count) || v->array.size() > size_t(f.max_count))
                return error = at + ": " + std::to_string(f.min_count) + " to " + std::to_string(f.max_count) +
                               " points expected",
                       false;
            const std::string unit = f.unit[0] ? std::string(" ") + f.unit : std::string();
            for (size_t j = 0; j < v->array.size(); ++j) {
                const json::Value& p = v->array[j];
                const bool ok = p.is_array() && p.array.size() == 2 && finite_in(p.array[0], f.lo, f.hi) &&
                                finite_in(p.array[1], f.lo, f.hi);
                if (!ok)
                    return error = at + "[" + std::to_string(j) + "]: point [x, y] in " + range_text(f.lo, f.hi) +
                                   unit + " expected",
                           false;
            }
            return true;
        }
    }
    return true;
}

}  // namespace

std::string bound_text(double x) {
    char buf[64];
    std::snprintf(buf, sizeof(buf), "%.3f", x);
    std::string s(buf);
    while (!s.empty() && s.back() == '0') s.pop_back();
    if (!s.empty() && s.back() == '.') s.pop_back();
    return s;
}

bool check_list(const std::string& key, const json::Value& value, const ListSchema& schema, std::string& error) {
    if (value.array.size() > size_t(schema.max_items))
        return error = key + ": at most " + std::to_string(schema.max_items) + " " + schema.noun_plural, false;
    for (size_t i = 0; i < value.array.size(); ++i) {
        const json::Value& item = value.array[i];
        const std::string where = key + "[" + std::to_string(i) + "]";
        if (!item.is_object()) return error = where + ": " + schema.noun + " must be an object", false;
        for (int k = 0; k < schema.field_count; ++k)
            if (!check_list_field(item, schema.fields[k], where, error)) return false;
    }
    return true;
}

// Foreign text in messages: at most kMaxEcho code points (UTF-8), otherwise shortened with "…" (like lab and app)
static std::string echo(const std::string& text) {
    constexpr int kMaxEcho = 40;
    size_t i = 0;
    for (int n = 0; i < text.size(); ++n) {
        if (n == kMaxEcho) return text.substr(0, i) + "\u2026";
        ++i;
        while (i < text.size() && (static_cast<unsigned char>(text[i]) & 0xC0) == 0x80) ++i;  // continuation bytes
    }
    return text;
}

bool check_module_content(const std::string& key, const json::Value& value, std::string& error) {
    using T = json::Value::Type;
    if (value.type == T::String) {
        const ModuleValueChoices* c = find_choices(key);
        for (int i = 0; c && i < c->count; ++i)
            if (value.string == c->choices[i]) return true;
        return error = key + ": choice " + echo(value.string) + " not allowed", false;
    }
    if (value.is_array()) {
        const ListSchema* schema = find_list_schema(key);
        if (!schema) return error = key + ": list not allowed", false;
        return check_list(key, value, *schema, error);
    }
    return true;
}

bool check_module_value(const std::string& key, const json::Value& value, std::string& error) {
    using T = json::Value::Type;
    if (key.find('.') == std::string::npos) return error = "Block value " + key + ": name without plugin", false;
    if (value.type == T::Null || value.type == T::Object) return error = "Value " + key + ": type not allowed", false;
    if (value.is_number() && !std::isfinite(value.number)) return error = "Value " + key + ": number expected", false;
    // Content in advance only where the kind matches the parameter (text with choices, list with schema); wrong kinds are
    // reported by resolve_selection against the variant, it checks everything else after insertion
    if ((value.type == T::String && find_choices(key)) || (value.is_array() && find_list_schema(key)))
        return check_module_content(key, value, error);
    return true;
}

namespace {

// Insert a block value into the values of the variant (rules at resolve_selection in module_bake.h)
bool set_module_value(json::Value& values, const std::string& key, const std::string& path, const json::Value& val,
                      std::string& error) {
    using T = json::Value::Type;
    json::Value* node = &values;
    for (size_t start = 0;;) {
        const size_t dot = path.find('.', start);
        const std::string part = path.substr(start, dot == std::string::npos ? std::string::npos : dot - start);
        json::Value* next = nullptr;
        if (node->is_object())
            for (auto& [name, v] : node->object)
                if (name == part) next = &v;
        if (!next) return error = key + ": unknown value", false;
        node = next;
        if (dot == std::string::npos) break;
        start = dot + 1;
    }
    const char* want = nullptr;
    switch (node->type) {
        case T::Object: return error = key + ": unknown value", false;  // path does not point to a leaf
        case T::Number: if (!val.is_number()) want = "number"; break;
        case T::Null: if (!val.is_number() && !val.is_null()) want = "number"; break;
        case T::Bool: if (val.type != T::Bool && !val.is_number()) want = "switch"; break;
        case T::String: if (val.type != T::String) want = "text"; break;
        case T::Array: if (!val.is_array()) want = "list"; break;
    }
    if (want) return error = key + ": type mismatch (expected " + want + ")", false;
    if (!check_module_content(key, val, error)) return false;
    if (node->type == T::Bool) {  // switches stay switches, number ≠ 0 = on
        node->boolean = val.type == T::Bool ? val.boolean : val.number != 0.0;
    } else {
        *node = val;
        // Numbers from foreign recipes: clamp to the module.yaml range (strengthEv = 2000 gave inf · 0 = NaN texels)
        if (node->is_number())
            if (const ModuleValueRange* r = find_range(key)) node->number = std::clamp(node->number, r->lo, r->hi);
    }
    return true;
}

// Entry as in creative.json for the ID of a selectable module without variant: plugin, module and the default values
// (ModuleBakeInfo::defaults). Errors: module not selectable, unknown ID (messages at resolve_selection).
bool find_module(const std::string& mid, json::Value& entry, std::string& error, const ModuleBakeTable& table) {
    int n = 0;
    const ModuleInfo* mods = module_table(&n);
    const ModuleInfo* m = nullptr;
    for (int i = 0; i < n; ++i)
        if (mid == mods[i].id) m = &mods[i];
    if (!m) return error = "Creative block " + mid + " not in pack", false;
    if (!m->selectable) return error = "Module " + mid + " is not selectable", false;
    const ModuleBakeInfo* info = table.by_id(mid);
    if (!info || !info->plugin || !info->defaults) return error = "Module " + mid + " has no bake", false;
    json::Value values;
    if (!json::parse(info->defaults, values, error)) return error = "Module " + mid + ": default values " + error, false;
    using T = json::Value::Type;
    entry = json::Value();
    entry.type = T::Object;
    auto text = [](const char* s) {
        json::Value v;
        v.type = T::String;
        v.string = s;
        return v;
    };
    entry.object.emplace_back("plugin", text(info->plugin));
    entry.object.emplace_back("module", text(info->id));
    entry.object.emplace_back("values", std::move(values));
    return true;
}

}  // namespace

bool resolve_selection(const json::Value& creative, const BakeOptions& options, std::vector<ModuleSelection>& out,
                       std::string& error, const ModuleBakeTable& table) {
    out.clear();
    for (const auto& [key, val] : options.module_values)
        if (!check_module_value(key, val, error)) return false;
    struct Candidate {
        const ModuleBakeInfo* info;
        json::Value values;
    };
    std::vector<Candidate> found;
    for (const std::string& mid : options.modules) {
        const json::Value* e = nullptr;
        for (const auto& x : creative["modules"].array)
            if (x["id"].str() == mid) e = &x;
        json::Value own;  // entry for a module ID without variant
        if (!e) {
            if (!find_module(mid, own, error, table)) return false;
            e = &own;
        }
        const std::string plugin = (*e)["plugin"].str();
        json::Value values = (*e)["values"];
        for (const auto& [key, val] : options.module_values) {
            const auto dot = key.find('.');
            if (key.compare(0, dot, plugin) != 0 || dot != plugin.size()) continue;
            if (!set_module_value(values, key, key.substr(dot + 1), val, error)) return false;
        }
        // Each block names its module (creative.json "module", spec §5.4: no reading backwards); it must be the
        // module with bake for the plugin
        const json::Value* module = e->find("module");
        if (!module || module->type != json::Value::Type::String)
            return error = "Block " + mid + ": field module is missing", false;
        const ModuleBakeInfo* info = table.by_plugin(plugin);
        if (!info || module->str() != info->id)
            return error = "Block " + mid + ": module " + module->str() + " does not match plugin " + plugin, false;
        // At film and output only the first variant of a module takes effect, at exposure every entry
        if (info->site != BakeSite::Exposure &&
            std::any_of(found.begin(), found.end(), [&](const Candidate& c) { return c.info == info; }))
            continue;
        found.push_back({info, std::move(values)});
    }
    // Exclusion groups: the module with the later bake site stays, at the same site the later one in the recipe
    std::vector<bool> keep(found.size(), true);
    for (size_t i = 0; i < found.size(); ++i) {
        const char* group = found[i].info->exclusive;
        if (!group) continue;
        size_t winner = i;
        for (size_t j = 0; j < found.size(); ++j) {
            const char* g = found[j].info->exclusive;
            if (g && std::strcmp(g, group) == 0 && found[j].info->site >= found[winner].info->site &&
                (found[j].info->site > found[winner].info->site || j > winner))
                winner = j;
        }
        if (found[winner].info != found[i].info) keep[i] = false;
    }
    for (size_t i = 0; i < found.size(); ++i)
        if (keep[i]) out.push_back({found[i].info->module, std::move(found[i].values)});
    return true;
}

namespace {

// module.yaml selectable of the module (module_table); unknown modules (own tables in tests) count as selectable
bool is_selectable(const ModuleBakeInfo& info) {
    int n = 0;
    const ModuleInfo* mods = module_table(&n);
    for (int i = 0; i < n; ++i)
        if (std::strcmp(mods[i].id, info.id) == 0) return mods[i].selectable;
    return true;
}

}  // namespace

bool bake_modules(BakeSite site, const BakeContext& ctx, const std::vector<ModuleSelection>& selection,
                  PreviewTables& tables, std::string& error, const ModuleBakeTable& table) {
    // Non-selectable modules (film data such as halation, adjacency effects, grain): on every bake, without values
    const json::Value none;
    for (int i = 0; i < table.count; ++i) {
        const ModuleBakeInfo& info = table.entries[i];
        if (info.site != site || !info.fn || is_selectable(info)) continue;
        ModuleBakeOut out(info, tables);
        if (!info.fn(ctx, none, out, error)) return false;
        if (!out.error().empty()) return error = out.error(), false;
    }
    for (const ModuleSelection& s : selection) {
        const ModuleBakeInfo* info = table.by_module(s.module);
        if (!info) return error = "Module " + std::to_string(s.module) + " has no bake", false;
        if (info->site != site) continue;
        if (!info->fn) {
            select(*info, tables);
            continue;
        }
        ModuleBakeOut out(*info, tables);
        if (!info->fn(ctx, s.values, out, error)) return false;
        if (!out.error().empty()) return error = out.error(), false;
    }
    return true;
}

bool read_modules_block(const json::Value& block, PreviewTables& tables, std::string& error,
                        const ModuleBakeTable& table) {
    if (!block.is_object()) return error = "Manifest: modules is not an object", false;
    for (const auto& [id, entry] : block.object) {
        const ModuleBakeInfo* info = table.by_id(id);
        if (!info) return error = "Manifest: modules." + id + ": unknown module", false;
        if (!entry.is_object()) return error = "Manifest: modules." + id + ": not an object", false;
        if (!entry["values"].is_null() && !entry["values"].is_object())
            return error = "Manifest: modules." + id + ".values: not an object", false;
        ModuleBaked& b = tables.modules[size_t(info->module)];
        b.selected = entry["selected"].flag(false);
        b.values.assign(size_t(baked_size(*info)), 0.0f);
        for (const auto& [name, v] : entry["values"].object) {
            const BakeOutInfo* o = find_out(*info, name);
            if (!o) return error = "Manifest: modules." + id + "." + name + ": unknown baked value", false;
            // number or switch (1/0); values with size > 1 as a list of numbers
            std::vector<const json::Value*> items;
            if (v.is_array())
                for (const auto& x : v.array) items.push_back(&x);
            else
                items.push_back(&v);
            if (static_cast<int>(items.size()) != o->size)
                return error = "Manifest: modules." + id + "." + name + ": " + std::to_string(items.size()) +
                               " values instead of " + std::to_string(o->size),
                       false;
            for (size_t k = 0; k < items.size(); ++k) {
                const json::Value& x = *items[k];
                if (!x.is_number() && x.type != json::Value::Type::Bool)
                    return error = "Manifest: modules." + id + "." + name + ": not a number", false;
                b.values[size_t(o->offset) + k] = x.is_number() ? static_cast<float>(x.number) : (x.boolean ? 1.0f : 0.0f);
            }
        }
    }
    return true;
}

}  // namespace nlg::preview
