#!/bin/bash
# Compares the native engine with the Java one on this computer. Needs a JDK and clang or gcc.
# Usage: tools/native-test.sh [width of the test photo]
set -e
cd "$(dirname "$0")/.."
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
JDK=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")
CXX=$(command -v clang++ || command -v g++)
FLAGS="-O3 -ffast-math -fno-finite-math-only -ffp-contract=fast -fno-exceptions -fno-rtti"
[ "$(uname -m)" = x86_64 ] && FLAGS="$FLAGS -msse4.2"
"$CXX" $FLAGS -std=c++17 -fPIC -shared -I"$JDK/include" -I"$JDK/include/linux" \
  -o "$OUT/libengine.so" app/src/main/cpp/*.cpp
P=io/github/bags156/rawdarkroom
javac -nowarn -d "$OUT" app/src/main/java/$P/core/*.java app/src/main/java/$P/photo/*.java \
  tools/native/NativeCheck.java
cp -r app/src/main/resources/* "$OUT/"
java -Xmx4g -Ddarkroom.engine="$OUT/libengine.so" -cp "$OUT" \
  io.github.bags156.rawdarkroom.photo.NativeCheck "$@"
