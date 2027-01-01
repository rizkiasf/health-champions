#!/bin/bash
# Build manual tanpa Gradle. v1.13 data per akun + ekspresi/stiker baru + Profil/Pengaturan rapi + karakter Beranda lebih besar, berbasis v1.12 startup defensif:
# FirebaseInitProvider + appComponentFactory dibuang, Firebase init manual setelah
# Beranda tampil, FGS ditunda, penangkap crash global + layar log. FCM dari v1.9: Firebase Cloud Messaging dari AAR/JAR
# di libs/fcm (lihat LICENSES-firebase.txt). Nilai konfigurasi klien dibaca
# saat build dari google-services.json proyek health-champions dan ditanam
# sebagai resource string yang dibaca FirebaseInitProvider; nilainya tidak
# ditulis ke kode sumber/laporan.
set -euo pipefail
export JAVA_HOME=${JAVA_HOME:?Set JAVA_HOME ke JDK 17}
export PATH=$JAVA_HOME/bin:$PATH
PROJ=$(cd "$(dirname "$0")" && pwd)
SDK=${ANDROID_SDK_ROOT:-$HOME/Android/sdk}
BT=$SDK/build-tools/34.0.0
AJ=$SDK/platforms/android-34/android.jar
KOTLINC=${KOTLINC:-kotlinc}
KSTDLIB=${KOTLIN_STDLIB:?Set KOTLIN_STDLIB ke kotlin-stdlib.jar}
GOOGLE_SERVICES_JSON=${GOOGLE_SERVICES_JSON:-$PROJ/google-services.json} # sediakan sendiri, jangan commit
OUT=/tmp/health-champions-build
rm -rf $OUT && mkdir -p $OUT/classes $OUT/gen $OUT/dex $OUT/aar $OUT/res-gen/values
cd $PROJ

# resource konfigurasi Firebase dari google-services.json (hanya di /tmp)
python3 - "$GOOGLE_SERVICES_JSON" "$OUT/res-gen/values/google_services.xml" <<'PY'
import json, sys, xml.sax.saxutils as x
d = json.load(open(sys.argv[1]))
pi = d['project_info']; client = d['client'][0]
assert client['client_info']['android_client_info']['package_name'] == 'id.healthchampions.app'
vals = {
    'google_app_id': client['client_info']['mobilesdk_app_id'],
    'google_api_key': client['api_key'][0]['current_key'],
    'google_crash_reporting_api_key': client['api_key'][0]['current_key'],
    'gcm_defaultSenderId': pi['project_number'],
    'google_storage_bucket': pi.get('storage_bucket', ''),
    'project_id': pi['project_id'],
}
with open(sys.argv[2], 'w') as f:
    f.write('<?xml version="1.0" encoding="utf-8"?>\n<resources>\n')
    for k, v in vals.items():
        f.write(f'    <string name="{k}" translatable="false">{x.escape(str(v))}</string>\n')
    f.write('</resources>\n')
PY

# ekstrak AAR: classes.jar + res
JARS=""
for aar in libs/fcm/*.aar; do
  n=$(basename "$aar" .aar)
  mkdir -p "$OUT/aar/$n"
  unzip -qo "$aar" -d "$OUT/aar/$n"
  JARS="$JARS $OUT/aar/$n/classes.jar"
done
for jar in libs/fcm/*.jar; do JARS="$JARS $PROJ/$jar"; done

# v1.11 konservatif setelah crash v1.10 di POCO: drawable/mipmap kembali
# PNG seperti v1.9 (karakter ukuran asli, ikon/launcher diperkecil 192px
# tetap PNG), frame aset tetap WebP q80. Dex tanpa --release seperti v1.9.
# Aset sumber tidak diubah.
cp -r res $OUT/res-app
cp -r assets $OUT/assets-app
# v1.13: CharacterView hanya memakai pose diam; frame jalan/*_1..3 lama
# tidak pernah dimuat, buang dari salinan build (aset sumber utuh) untuk
# mengimbangi 120 berkas ekspresi stiker baru
find $OUT/assets-app/frames -type f ! -name 'idle_0.webp' ! -name 'juara_0.webp' ! -name 'khawatir_0.webp' -delete
python3 - "$OUT" <<'PYEOF'
import glob, os, sys
from PIL import Image
out = sys.argv[1]
for f in glob.glob(out + '/res-app/drawable-nodpi/icon_*.png'):
    Image.open(f).convert('RGBA').resize((192, 192), Image.LANCZOS).save(f, 'PNG', optimize=True)
for f in glob.glob(out + '/res-app/mipmap-*/ic_launcher.png'):
    Image.open(f).convert('RGBA').resize((192, 192), Image.LANCZOS).save(f, 'PNG', optimize=True)
for f in glob.glob(out + '/assets-app/frames/*/*.webp'):
    im = Image.open(f)
    tmp = f + '.tmp'
    im.save(tmp, 'WEBP', quality=80, method=4)
    if os.path.getsize(tmp) < os.path.getsize(f):
        os.replace(tmp, f)
    else:
        os.remove(tmp)
PYEOF

# compile semua resource: aplikasi + konfigurasi Firebase + AAR
RES_ZIPS=""
$BT/aapt2 compile --dir $OUT/res-app -o $OUT/res-app.zip; RES_ZIPS="$RES_ZIPS $OUT/res-app.zip"
$BT/aapt2 compile --dir $OUT/res-gen -o $OUT/res-gen.zip; RES_ZIPS="$RES_ZIPS $OUT/res-gen.zip"
for d in $OUT/aar/*/res; do
  [ -d "$d" ] || continue
  n=$(basename "$(dirname "$d")")
  $BT/aapt2 compile --dir "$d" -o "$OUT/res-$n.zip"
  RES_ZIPS="$RES_ZIPS $OUT/res-$n.zip"
done
$BT/aapt2 link -I $AJ --manifest AndroidManifest.xml -o $OUT/app-unsigned.apk \
  --java $OUT/gen --min-sdk-version 26 --target-sdk-version 34 \
  --version-code 16 --version-name 1.13 -A $OUT/assets-app $RES_ZIPS

CP="$AJ:$PROJ/libs/core-3.5.3.jar"
for j in $JARS; do CP="$CP:$j"; done
$KOTLINC -cp "$CP" -jvm-target 17 -d $OUT/classes src/id/healthchampions/app/*.kt
jar --create --file $OUT/classes.jar -C $OUT/classes .
$BT/d8 --min-api 26 --output $OUT/dex $OUT/classes.jar $KSTDLIB $PROJ/libs/core-3.5.3.jar $JARS
cd $OUT && zip -q app-unsigned.apk -j dex/classes*.dex
$BT/zipalign -f 4 $OUT/app-unsigned.apk $OUT/app-aligned.apk
$BT/apksigner sign --ks ${KEYSTORE:?Set KEYSTORE ke keystore penandatangan} \
  --ks-pass env:KEYSTORE_PASS --key-pass env:KEY_PASS --ks-key-alias ${KEY_ALIAS:?Set KEY_ALIAS} \
  --out ${APK_OUT:-$PROJ/../HealthChampions-v1.13.apk} $OUT/app-aligned.apk
echo BUILD_OK
ls -la ${APK_OUT:-$PROJ/../HealthChampions-v1.13.apk}
