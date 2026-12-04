#!/bin/bash
BASE=https://repo1.maven.org/maven2
cd /d/aicscala/tools/jars
fetch() {
  local path="$1"; local name=$(basename "$path")
  [ -f "$name" ] && { echo "skip $name"; return 0; }
  curl -fsSL --max-time 60 -o "$name" "$BASE/$path" && echo "ok $name" || echo "MISS $path"
}
V=1.1.0
fetch org/apache/pekko/pekko-http_2.12/$V/pekko-http_2.12-$V.jar
fetch org/apache/pekko/pekko-http-core_2.12/$V/pekko-http-core_2.12-$V.jar
fetch org/apache/pekko/pekko-actor_2.12/$V/pekko-actor_2.12-$V.jar
fetch org/apache/pekko/pekko-stream_2.12/$V/pekko-stream_2.12-$V.jar
fetch org/apache/pekko/pekko-parsing_2.12/$V/pekko-parsing_2.12-$V.jar
fetch org/apache/pekko/pekko-protobuf-v3_2.12/$V/pekko-protobuf-v3_2.12-$V.jar
echo "完成"
