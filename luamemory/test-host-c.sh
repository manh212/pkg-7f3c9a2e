#!/bin/sh
set -eu
output=${1:?temporary test output directory}
mkdir -p "$output"
src_dir="$(cd "$(dirname "$0")/src/main/cpp" && pwd)"

if [ -z "${JAVA_HOME:-}" ]; then
  JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"
fi

fake_lib="$output/libfake_lua.so"
gcc -std=c11 -Wall -Werror -O2 -shared -fPIC \
  "$src_dir/tests/fake_lua.c" -o "$fake_lib"

exe="$output/lua_memory_test"
gcc -std=c11 -Wall -Werror -O2 \
  -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
  -DLUA_LIBRARY="\"$fake_lib\"" \
  "$src_dir/lua_memory.c" "$src_dir/tests/lua_memory_test.c" \
  "$fake_lib" -Wl,-rpath,"$output" -ldl -o "$exe"

"$exe"
