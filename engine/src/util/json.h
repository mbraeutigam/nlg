// Small JSON reader for the manifests of the preview tables (lab: nlglab preview-export).
// Supports objects, lists, numbers, strings (UTF-8, escapes), true/false/null. No dependencies.
#pragma once

#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace nlg::json {

struct Value {
    enum class Type { Null, Bool, Number, String, Array, Object };
    Type type = Type::Null;
    bool boolean = false;
    double number = 0.0;
    std::string string;
    std::vector<Value> array;
    std::vector<std::pair<std::string, Value>> object;

    bool is_null() const { return type == Type::Null; }
    bool is_number() const { return type == Type::Number; }
    bool is_object() const { return type == Type::Object; }
    bool is_array() const { return type == Type::Array; }

    // Field of an object or nullptr.
    const Value* find(std::string_view key) const;
    // Field of an object; a null value if missing.
    const Value& operator[](std::string_view key) const;
    const Value& operator[](size_t i) const;
    size_t size() const { return type == Type::Array ? array.size() : object.size(); }

    double num(double fallback = 0.0) const { return type == Type::Number ? number : fallback; }
    bool flag(bool fallback = false) const { return type == Type::Bool ? boolean : fallback; }
    const std::string& str() const { return string; }
    // Number list (missing or wrong entries as 0).
    std::vector<double> numbers() const;
};

// Reads a JSON text. On errors false and a message with position.
bool parse(std::string_view text, Value& out, std::string& error);

}  // namespace nlg::json
