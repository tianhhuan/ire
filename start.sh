#!/bin/sh
set -eu
cd "$(dirname "$0")"
if [ -f .env ]; then
  set -a
  . ./.env
  set +a
fi
if [ -x "$HOME/bin/jdk-25.0.2+10/Contents/Home/bin/java" ]; then
  export JAVA_HOME="$HOME/bin/jdk-25.0.2+10/Contents/Home"
  export PATH="$JAVA_HOME/bin:$PATH"
fi
mvn -q compile dependency:build-classpath -DincludeScope=runtime -Dmdep.outputFile=target/cp.txt
exec java -cp "target/classes:$(cat target/cp.txt)" com.refiner.Main
