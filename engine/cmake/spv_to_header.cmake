# Embed a SPIR-V file as a C++ header: -DSPV=<file> -DOUT=<header> -DNAME=<symbol>
file(READ "${SPV}" hex HEX)
string(LENGTH "${hex}" len)
math(EXPR size "${len} / 2")
string(REGEX REPLACE "([0-9a-f][0-9a-f])" "0x\\1," bytes "${hex}")
file(WRITE "${OUT}"
  "// Generated from ${SPV} – do not edit by hand.\n"
  "#pragma once\n"
  "#include <cstddef>\n"
  "alignas(4) inline constexpr unsigned char ${NAME}[] = {${bytes}};\n"
  "inline constexpr std::size_t ${NAME}_size = ${size};\n")
