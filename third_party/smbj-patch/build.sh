#!/bin/sh
# Rebuilds app/libs/smbj-0.15.0-toolkit.jar: smbj 0.15.0 with SMBSessionBuilder.java from this
# folder (look for "Toolkit TV patch"). Needs a JDK, curl and zip; run from the repository root.
set -e
M=https://repo1.maven.org/maven2
W=$(mktemp -d)
for a in com/hierynomus/smbj/0.15.0/smbj-0.15.0.jar com/hierynomus/asn-one/0.6.0/asn-one-0.6.0.jar \
         org/slf4j/slf4j-api/2.0.18/slf4j-api-2.0.18.jar net/engio/mbassador/1.3.2/mbassador-1.3.2.jar \
         org/bouncycastle/bcprov-jdk18on/1.85.2/bcprov-jdk18on-1.85.2.jar; do
  curl -sSf -o "$W/$(basename $a)" "$M/$a"
done
mkdir "$W/out"
javac -nowarn --release 8 -cp "$(ls $W/*.jar | tr '\n' ':')" -d "$W/out" third_party/smbj-patch/SMBSessionBuilder.java
cp "$W/smbj-0.15.0.jar" app/libs/smbj-0.15.0-toolkit.jar
(cd "$W/out" && zip -q "$OLDPWD/app/libs/smbj-0.15.0-toolkit.jar" com/hierynomus/smbj/connection/SMBSessionBuilder*.class)
rm -rf "$W"
