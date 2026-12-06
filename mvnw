#!/bin/sh
set -e
MAVEN_HOME="$HOME/.m2/wrapper/dists/apache-maven-3.9.9"
if [ ! -x "$MAVEN_HOME/bin/mvn" ]; then
  echo "Downloading Maven 3.9.9..."
  mkdir -p "$MAVEN_HOME"
  curl -sL https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.9.9/apache-maven-3.9.9-bin.zip -o /tmp/maven.zip
  (cd "$MAVEN_HOME" && unzip -q -o /tmp/maven.zip && mv apache-maven-3.9.9/* . 2>/dev/null || true)
fi
exec "$MAVEN_HOME/bin/mvn" "$@"
