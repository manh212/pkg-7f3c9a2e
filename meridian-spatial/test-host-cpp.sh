#!/bin/sh
set -eu
output=${1:?temporary test output directory}
cd "$(dirname "$0")/src/main/cpp"
for test in tests/*_test.cpp; do
  exe=$output/$(basename "$test" .cpp)
  g++ -std=c++17 -Wall -Werror -O2 -pthread -I. "$test" -o "$exe"
  "$exe"
  echo "PASS $test"
done
