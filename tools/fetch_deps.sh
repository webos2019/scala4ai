#!/bin/bash
# 从 Maven Central 拉取全部依赖（已按 POM 核对版本）
BASE=https://repo1.maven.org/maven2
mkdir -p tools/jars && cd tools/jars
fetch() {
  local path="$1"; local name=$(basename "$path")
  [ -f "$name" ] && { echo "skip $name"; return 0; }
  curl -fsSL --max-time 60 -o "$name" "$BASE/$path" && echo "ok $name" || echo "MISS $path"
}

# Scala 2.12.20（与 Pekko/Circe 构建版本一致）
fetch org/scala-lang/scala-compiler/2.12.20/scala-compiler-2.12.20.jar
fetch org/scala-lang/scala-library/2.12.20/scala-library-2.12.20.jar
fetch org/scala-lang/scala-reflect/2.12.20/scala-reflect-2.12.20.jar
fetch org/scala-lang/modules/scala-xml_2.12/1.2.0/scala-xml_2.12-1.2.0.jar
fetch org/scala-lang/modules/scala-parser-combinators_2.12/1.1.0/scala-parser-combinators_2.12-1.1.0.jar

# Apache Pekko 1.1.2
fetch org/apache/pekko/pekko-http_2.12/1.1.2/pekko-http_2.12-1.1.2.jar
fetch org/apache/pekko/pekko-http-core_2.12/1.1.2/pekko-http-core_2.12-1.1.2.jar
fetch org/apache/pekko/pekko-actor_2.12/1.1.2/pekko-actor_2.12-1.1.2.jar
fetch org/apache/pekko/pekko-stream_2.12/1.1.2/pekko-stream_2.12-1.1.2.jar
fetch org/apache/pekko/pekko-parsing_2.12/1.1.2/pekko-parsing_2.12-1.1.2.jar
fetch org/apache/pekko/pekko-protobuf-v3_2.12/1.1.2/pekko-protobuf-v3_2.12-1.1.2.jar
fetch org/reactivestreams/reactive-streams/1.0.4/reactive-streams-1.0.4.jar

# 传递依赖
fetch com/typesafe/config/1.4.2/config-1.4.2.jar
fetch com/typesafe/ssl-config-core_2.12/0.6.1/ssl-config-core_2.12-0.6.1.jar
fetch org/bouncycastle/bcpkix-jdk15on/1.70/bcpkix-jdk15on-1.70.jar
fetch org/bouncycastle/bcprov-jdk15on/1.70/bcprov-jdk15on-1.70.jar
fetch javax/annotation/javax.annotation-api/1.3.2/javax.annotation-api-1.3.2.jar

# Circe 0.14.10
fetch io/circe/circe-core_2.12/0.14.10/circe-core_2.12-0.14.10.jar
fetch io/circe/circe-parser_2.12/0.14.10/circe-parser_2.12-0.14.10.jar
fetch io/circe/circe-numbers_2.12/0.14.10/circe-numbers_2.12-0.14.10.jar
fetch org/typelevel/scalac-compat-annotation_2.12/0.1.4/scalac-compat-annotation_2.12-0.1.4.jar
fetch org/typelevel/cats-core_2.12/2.12.0/cats-core_2.12-2.12.0.jar
fetch org/typelevel/cats-kernel_2.12/2.12.0/cats-kernel_2.12-2.12.0.jar

# 日志
fetch org/slf4j/slf4j-simple/1.7.36/slf4j-simple-1.7.36.jar
fetch org/slf4j/slf4j-api/1.7.36/slf4j-api-1.7.36.jar

echo "完成: $(ls | wc -l) 个 jar"
