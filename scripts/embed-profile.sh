#!/usr/bin/env bash
# Puts the baseline profile of a finished, signed APK where Android 15 and later looks for it
# while installing, so that a sideloaded app is compiled before its first start:
#   scripts/embed-profile.sh <signed.apk> <out.apk>
#
# The build packages the profile as assets/dexopt/baseline.prof. ProfileInstaller hands that one
# to the system after the first start, and it takes effect some night later. This script adds the
# same methods and classes as assets/art-profile/baseline.prof, in ART's own format. Older
# versions of Android ignore the entry.
#
# The APK is aligned and signed again with the key of keystore.properties (see README), read when
# the script runs and handed to apksigner through its environment. KEYSTORE_PROPERTIES names
# another file, for a trial with a throwaway key. <out.apk> is only written when the signature is
# valid and by the same key as before, the alignment is right, and nothing else in it changed.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SDK="${ANDROID_HOME:-/opt/android-sdk}"
KEYS="${KEYSTORE_PROPERTIES:-$ROOT/keystore.properties}"
PACKAGED="assets/dexopt/baseline.prof"
EMBEDDED="assets/art-profile/baseline.prof"

fail() { echo "embed-profile: $*" >&2; exit 1; }

[ $# = 2 ] || fail "usage: scripts/embed-profile.sh <signed.apk> <out.apk>"
IN="$1"
OUT="$2"
[ -f "$IN" ] || fail "no such file: $IN"
[ ! "$IN" -ef "$OUT" ] || fail "the signed APK is not overwritten, name another file"
[ -f "$KEYS" ] || fail "no such file: $KEYS"
PROFGEN="$SDK/cmdline-tools/latest/bin/profgen"
BUILD_TOOLS="$(find "$SDK/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)"
for tool in "$PROFGEN" "$BUILD_TOOLS/zipalign" "$BUILD_TOOLS/apksigner"; do
  [ -x "$tool" ] || fail "missing in the Android SDK: $tool"
done

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

# Schemes and certificate of an APK, one per line; fails when the signature is not valid.
signature() {
  "$BUILD_TOOLS/apksigner" verify --verbose --print-certs "$1" > "$WORK/signature.txt" || return 1
  sed -n -e 's/^Verified using \(v[0-9.]*\) scheme.*: \(true\|false\)$/\1 \2/p' \
    -e 's/.*certificate SHA-256 digest: \([0-9a-f]*\)$/certificate \1/p' "$WORK/signature.txt" | sort -u
}

signature "$IN" > "$WORK/signed-before.txt" || fail "the signature of $IN is not valid"

# The profile that is already in the APK, once more in the format of Android 12 and later.
python3 -I - "$IN" "$PACKAGED" "$EMBEDDED" "$WORK/packaged.prof" <<'PY' || fail "no profile to embed"
import sys, zipfile
apk, packaged, embedded, out = sys.argv[1:]
with zipfile.ZipFile(apk) as z:
    names = z.namelist()
    if embedded in names:
        sys.exit(f"{embedded} is already there")
    if packaged not in names:
        sys.exit(f"{packaged} is missing: was the APK built with app/src/main/baseline-prof.txt?")
    with open(out, "wb") as f:
        f.write(z.read(packaged))
PY
"$PROFGEN" dumpProfile --profile "$WORK/packaged.prof" --apk "$IN" --output "$WORK/rules.txt"
[ -s "$WORK/rules.txt" ] || fail "the packaged profile is empty"
"$PROFGEN" bin "$WORK/rules.txt" --apk "$IN" --output "$WORK/embedded.prof" --profile-format v0_1_5_s
[ -s "$WORK/embedded.prof" ] || fail "profgen wrote no profile"

# Added with a fixed date, so that the same APK gives the same result. zipalign then copies the
# entries into a new file, without the old signature.
cp "$IN" "$WORK/added.apk"
python3 -I - "$WORK/added.apk" "$EMBEDDED" "$WORK/embedded.prof" <<'PY'
import sys, zipfile
apk, name, profile = sys.argv[1:]
entry = zipfile.ZipInfo(name, (1981, 1, 1, 1, 1, 2))
entry.compress_type = zipfile.ZIP_DEFLATED
with zipfile.ZipFile(apk, "a") as z, open(profile, "rb") as f:
    z.writestr(entry, f.read())
PY
"$BUILD_TOOLS/zipalign" -f -P 16 4 "$WORK/added.apk" "$WORK/out.apk"

python3 -I - "$KEYS" "$ROOT" "$BUILD_TOOLS/apksigner" "$WORK/signed-before.txt" "$WORK/out.apk" <<'PY' || fail "signing failed"
import os, re, subprocess, sys
keys, root, apksigner, before, apk = sys.argv[1:]

def unescape(text):
    named = {"t": "\t", "n": "\n", "r": "\r", "f": "\f"}
    return re.sub(r"\\(?:u([0-9a-fA-F]{4})|(.))",
                  lambda m: chr(int(m[1], 16)) if m[1] else named.get(m[2], m[2]), text)

# The format of java.util.Properties, as Gradle reads the file.
values = {}
with open(keys, encoding="latin-1") as f:
    for line in re.sub(r"(?<!\\)((?:\\\\)*)\\\r?\n[ \t\f]*", r"\1", f.read()).splitlines():
        line = line.lstrip(" \t\f")
        if line and line[0] not in "#!":
            key, value = re.fullmatch(r"((?:\\.|[^\\=: \t\f])*)[ \t\f]*[=:]?[ \t\f]*(.*)", line).groups()
            values[unescape(key)] = unescape(value)
missing = [k for k in ("storeFile", "storePassword", "keyAlias", "keyPassword") if k not in values]
if missing:
    sys.exit(f"{', '.join(missing)} missing in {keys}")

with open(before) as f:
    schemes = dict(line.split() for line in f if line.startswith("v"))
flags = []
for scheme in ("v1", "v2", "v3"):
    flags += [f"--{scheme}-signing-enabled", schemes.get(scheme, "false")]
sys.exit(subprocess.run(
    [apksigner, "sign", "--ks", os.path.join(root, values["storeFile"]), "--ks-key-alias", values["keyAlias"],
     "--ks-pass", "env:BN_STORE_PASSWORD", "--key-pass", "env:BN_KEY_PASSWORD",
     *flags, "--v4-signing-enabled", "false", "--alignment-preserved", "true", apk],
    env={**os.environ, "BN_STORE_PASSWORD": values["storePassword"], "BN_KEY_PASSWORD": values["keyPassword"]},
    stdin=subprocess.DEVNULL,
).returncode)
PY

# What counts is what the finished file says.
signature "$WORK/out.apk" > "$WORK/signed-after.txt" || fail "the new signature is not valid"
diff "$WORK/signed-before.txt" "$WORK/signed-after.txt" >&2 ||
  fail "signed differently than $IN, which could not be updated with it"
"$BUILD_TOOLS/zipalign" -c -P 16 4 "$WORK/out.apk" > /dev/null || fail "the new APK is not aligned"
python3 -I - "$IN" "$WORK/out.apk" "$EMBEDDED" "$WORK/check.prof" <<'PY' || fail "something else in the APK changed"
import re, sys, zipfile
before, after, embedded, out = sys.argv[1:]
signature = re.compile(r"META-INF/(MANIFEST\.MF|[^/]+\.(SF|RSA|DSA|EC))")

def entries(z):
    return [i for i in z.infolist() if not signature.fullmatch(i.filename)]

with zipfile.ZipFile(before) as a, zipfile.ZipFile(after) as b:
    old, new = entries(a), entries(b)
    if [i.filename for i in old] + [embedded] != [i.filename for i in new]:
        sys.exit("the list of entries is not the old one and the profile")
    for i, j in zip(old, new):
        if (i.compress_type, i.compress_size) != (j.compress_type, j.compress_size) or a.read(i) != b.read(j):
            sys.exit(f"{i.filename} is not what it was")
    with open(out, "wb") as f:
        f.write(b.read(embedded))
    print(f"{len(old)} entries unchanged, {embedded} added ({new[-1].file_size} bytes)")
PY
[ "$(head -c 8 "$WORK/check.prof" | od -An -c | tr -d ' \n')" = 'pro\0015\0' ] || fail "the embedded profile has the wrong format"
"$PROFGEN" dumpProfile --profile "$WORK/check.prof" --apk "$WORK/out.apk" --output "$WORK/check.txt"
diff <(sort "$WORK/rules.txt") <(sort "$WORK/check.txt") > /dev/null || fail "the embedded profile says something else than the packaged one"

cp "$WORK/out.apk" "$OUT.part"
mv "$OUT.part" "$OUT"
echo "$OUT: $(grep -c -- '->' "$WORK/rules.txt") methods, signed and aligned"
