#!/usr/bin/env bash
# Crea los avatares provisionales que falten; nunca pisa un dibujo existente.
set -euo pipefail
RES="$(cd "$(dirname "$0")/.." && pwd)/app/src/main/res"
mkdir -p "$RES/drawable"
for pair in storm:5E35B1 snow:81D4FA rain_cold:1565C0 rain_warm:26A69A \
  windy_cold:607D8B windy_warm:9CCC65 hot:E53935 mild:43A047 cool:00897B cold:3949AB \
  pajama_warm:FFB74D pajama_cold:7E57C2; do
  state=${pair%:*}; color=${pair#*:}
  for g in m:90CAF9 f:F48FB1; do
    name="avatar_${g%:*}_$state"
    if compgen -G "$RES/drawable*/$name.*" > /dev/null; then continue; fi
    cat > "$RES/drawable/$name.xml" <<XML
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="96dp" android:height="96dp"
    android:viewportWidth="96" android:viewportHeight="96">
    <path android:fillColor="#$color" android:pathData="M18,92 L30,52 L66,52 L78,92 Z" />
    <path android:fillColor="#${g#*:}" android:pathData="M48,8 a22,22 0 1,0 0.1,0 Z" />
</vector>
XML
  done
done
