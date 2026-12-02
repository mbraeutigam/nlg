#include "util/json.h"

#include <cmath>
#include <cstdlib>
#include <cstring>

namespace nlg::json {
namespace {

const Value kNull{};

struct Parser {
    std::string_view s;
    size_t i = 0;
    std::string error;

    void skip() {
        while (i < s.size() && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) ++i;
    }
    bool fail(const char* what) {
        if (error.empty()) error = std::string(what) + " at position " + std::to_string(i);
        return false;
    }
    bool literal(const char* word) {
        const size_t n = std::strlen(word);
        if (s.substr(i, n) != word) return fail("unknown word");
        i += n;
        return true;
    }
    static void append_utf8(std::string& out, unsigned cp) {
        if (cp < 0x80) {
            out += static_cast<char>(cp);
        } else if (cp < 0x800) {
            out += static_cast<char>(0xC0 | (cp >> 6));
            out += static_cast<char>(0x80 | (cp & 0x3F));
        } else if (cp < 0x10000) {
            out += static_cast<char>(0xE0 | (cp >> 12));
            out += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
            out += static_cast<char>(0x80 | (cp & 0x3F));
        } else {
            out += static_cast<char>(0xF0 | (cp >> 18));
            out += static_cast<char>(0x80 | ((cp >> 12) & 0x3F));
            out += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
            out += static_cast<char>(0x80 | (cp & 0x3F));
        }
    }
    bool hex4(unsigned& cp) {
        if (i + 4 > s.size()) return fail("short \\u");
        cp = 0;
        for (int k = 0; k < 4; ++k) {
            const char c = s[i++];
            cp <<= 4;
            if (c >= '0' && c <= '9') cp |= c - '0';
            else if (c >= 'a' && c <= 'f') cp |= c - 'a' + 10;
            else if (c >= 'A' && c <= 'F') cp |= c - 'A' + 10;
            else return fail("invalid \\u");
        }
        return true;
    }
    bool string(std::string& out) {
        if (i >= s.size() || s[i] != '"') return fail("\" expected");
        ++i;
        while (i < s.size()) {
            const char c = s[i++];
            if (c == '"') return true;
            if (c != '\\') {
                out += c;
                continue;
            }
            if (i >= s.size()) break;
            const char e = s[i++];
            switch (e) {
                case '"': out += '"'; break;
                case '\\': out += '\\'; break;
                case '/': out += '/'; break;
                case 'b': out += '\b'; break;
                case 'f': out += '\f'; break;
                case 'n': out += '\n'; break;
                case 'r': out += '\r'; break;
                case 't': out += '\t'; break;
                case 'u': {
                    unsigned cp = 0;
                    if (!hex4(cp)) return false;
                    if (cp >= 0xDC00 && cp < 0xE000) return fail("lone surrogate");
                    if (cp >= 0xD800 && cp < 0xDC00) {  // surrogate pair
                        if (s.substr(i, 2) != "\\u") return fail("lone surrogate");
                        i += 2;
                        unsigned lo = 0;
                        if (!hex4(lo)) return false;
                        if (lo < 0xDC00 || lo >= 0xE000) return fail("invalid surrogate pair");
                        cp = 0x10000 + ((cp - 0xD800) << 10) + (lo - 0xDC00);
                    }
                    append_utf8(out, cp);
                    break;
                }
                default: return fail("invalid escape");
            }
        }
        return fail("string not terminated");
    }
    bool value(Value& v, int depth) {
        if (depth > 64) return fail("nested too deeply");
        skip();
        if (i >= s.size()) return fail("value expected");
        const char c = s[i];
        if (c == '{') {
            v.type = Value::Type::Object;
            ++i;
            skip();
            if (i < s.size() && s[i] == '}') return ++i, true;
            while (true) {
                skip();
                std::string key;
                if (!string(key)) return false;
                skip();
                if (i >= s.size() || s[i] != ':') return fail(": expected");
                ++i;
                Value item;
                if (!value(item, depth + 1)) return false;
                v.object.emplace_back(std::move(key), std::move(item));
                skip();
                if (i < s.size() && s[i] == ',') { ++i; continue; }
                if (i < s.size() && s[i] == '}') return ++i, true;
                return fail(", or } expected");
            }
        }
        if (c == '[') {
            v.type = Value::Type::Array;
            ++i;
            skip();
            if (i < s.size() && s[i] == ']') return ++i, true;
            while (true) {
                Value item;
                if (!value(item, depth + 1)) return false;
                v.array.push_back(std::move(item));
                skip();
                if (i < s.size() && s[i] == ',') { ++i; continue; }
                if (i < s.size() && s[i] == ']') return ++i, true;
                return fail(", or ] expected");
            }
        }
        if (c == '"') {
            v.type = Value::Type::String;
            return string(v.string);
        }
        if (c == 't') { v.type = Value::Type::Bool; v.boolean = true; return literal("true"); }
        if (c == 'f') { v.type = Value::Type::Bool; v.boolean = false; return literal("false"); }
        if (c == 'n') { v.type = Value::Type::Null; return literal("null"); }
        if (c == 'N') { v.type = Value::Type::Number; v.number = 0.0; return literal("NaN"); }  // Python-json
        // number
        const std::string tmp(s.substr(i, std::min<size_t>(64, s.size() - i)));
        char* end = nullptr;
        const double d = std::strtod(tmp.c_str(), &end);
        if (end == tmp.c_str()) return fail("number expected");
        // strtod also accepts inf, nan and hex floats: only JSON characters, and finite (1e999 overflows to inf)
        for (const char* p = tmp.c_str(); p != end; ++p)
            if (!std::strchr("+-0123456789.eE", *p)) return fail("number expected");
        if (!std::isfinite(d)) return fail("number out of range");
        v.type = Value::Type::Number;
        v.number = d;
        i += static_cast<size_t>(end - tmp.c_str());
        return true;
    }
};

}  // namespace

const Value* Value::find(std::string_view key) const {
    if (type != Type::Object) return nullptr;
    for (const auto& [k, v] : object)
        if (k == key) return &v;
    return nullptr;
}

const Value& Value::operator[](std::string_view key) const {
    const Value* v = find(key);
    return v ? *v : kNull;
}

const Value& Value::operator[](size_t idx) const {
    return (type == Type::Array && idx < array.size()) ? array[idx] : kNull;
}

std::vector<double> Value::numbers() const {
    std::vector<double> out;
    if (type != Type::Array) return out;
    out.reserve(array.size());
    for (const auto& v : array) out.push_back(v.num());
    return out;
}

bool parse(std::string_view text, Value& out, std::string& error) {
    Parser p{text};
    out = Value{};
    if (!p.value(out, 0)) {
        error = p.error;
        return false;
    }
    p.skip();
    if (p.i != text.size()) {
        error = "Text after the end at position " + std::to_string(p.i);
        return false;
    }
    return true;
}

}  // namespace nlg::json
