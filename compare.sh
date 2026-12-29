#!/usr/bin/env bash
# Holds the JavaScript version and the tools against what the Java version makes of random documents.
#
#   ./compare.sh [SEEDS] [FIRST]
#
# Each seed gives a handful of documents, most of them with mistakes. Build java first: mvn package.
set -euo pipefail
cd "$(dirname "$0")"

seeds=${1:-500}
first=${2:-0}
classes="java/target/classes:java/target/test-classes:java/target/lib/*"
work=$(mktemp -d)
trap 'rm -r "$work"' EXIT

# Both have a class of the same name, in the package of Java's own tests.
for part in js tools; do
  javac -cp "$classes" -d "$work/$part" $part/test/java/Vectors.java
  java -cp "$classes:$work/$part" com.xiantrimble.xon.Vectors random "$first" $((first + seeds)) \
    > "$work/$part.jsonl"
done
for awkward in xml xon; do
  java -cp "$classes:$work/js" com.xiantrimble.xon.Vectors given js/test/$awkward-awkward.txt \
    >> "$work/js.jsonl"
done

failed=0
node js/test/match.js "$work/js.jsonl" || failed=1
node tools/test/agree.js "$work/tools.jsonl" || failed=1
exit $failed
