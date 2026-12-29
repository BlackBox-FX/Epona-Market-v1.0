#!/bin/bash
# The page is assets/index.html, the item pictures are in assets/picture, the item texts in assets/item.
# Builds "Epona Market.apk" (Git Bash, needs the Android SDK, Java and Python). Raise --version-code for each update.
set -e; cd "$(dirname "$0")"
SDK="$LOCALAPPDATA/Android/Sdk"; BT="$SDK/build-tools/35.0.0"; JAR="$SDK/platforms/android-35/android.jar"
O="$(mktemp -d)"; trap 'rm -rf "$O"' EXIT
"$BT/aapt2" compile --dir res -o "$O/res.zip"
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml --java "$O/r" --min-sdk-version 24 --target-sdk-version 30 --version-code 12 --version-name 1.2 -o "$O/a.apk" "$O/res.zip"
javac -nowarn --release 8 -cp "$JAR" -d "$O/c" $(find src "$O/r" -name '*.java')
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 24 --lib "$JAR" --output "$O" $(find "$O/c" -name '*.class')
(cd "$O" && "$BT/aapt" add a.apk classes.dex >/dev/null)
# (aapt2 on Windows writes assets\\picture\\x, which Android cannot find: put the assets in here)
python - "$(cygpath -m "$O/a.apk")" <<'E'
import sys, zipfile
from pathlib import Path
with zipfile.ZipFile(sys.argv[1], "a") as z:
    for f in sorted(Path("assets").rglob("*.*")):
        z.write(f, f.as_posix(), zipfile.ZIP_DEFLATED if f.suffix != ".webp" else zipfile.ZIP_STORED)
E
"$BT/zipalign" -f 4 "$O/a.apk" "$O/b.apk"
java -jar "$BT/lib/apksigner.jar" sign --ks "$HOME/.android/debug.keystore" --ks-pass pass:android --out "Epona Market.apk" "$O/b.apk"
rm -f "Epona Market.apk.idsig"; ls -l "Epona Market.apk"
