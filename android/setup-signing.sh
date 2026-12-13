#!/usr/bin/env bash
# Run on your trusted computer, outside the repository. Never upload the private key.
set -euo pipefail
umask 077
repo=Diwakarr7/Veyra-Studio
command -v gh >/dev/null
command -v keytool >/dev/null
command -v openssl >/dev/null
gh auth status
dir="$HOME/.veyra-signing"
mkdir -p "$dir"
chmod 700 "$dir"
key="$dir/veyra.p12"
if [ -e "$key" ]; then echo "Existing key found; refusing to replace it."; exit 1; fi
read -rsp 'Choose a strong keystore password (at least 12 characters): ' password
echo
test "${#password}" -ge 12
export VEYRA_LOCAL_PASSWORD="$password"
trap 'unset VEYRA_LOCAL_PASSWORD password' EXIT
keytool -genkeypair -storetype PKCS12 -keystore "$key" -alias veyra -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=Veyra Studio" -storepass:env VEYRA_LOCAL_PASSWORD
cert=$(keytool -exportcert -keystore "$key" -alias veyra -storepass:env VEYRA_LOCAL_PASSWORD | openssl dgst -sha256 | awk '{print $NF}')
echo "Certificate SHA-256: $cert"
echo "Make a secure offline backup of $key and its password before continuing."
read -rp 'Type BACKEDUP after making the backup: ' confirmation
test "$confirmation" = BACKEDUP
base64 < "$key" | tr -d '\n' | gh secret set VEYRA_KEYSTORE_BASE64 --repo "$repo"
printf '%s' "$password" | gh secret set VEYRA_KEYSTORE_PASSWORD --repo "$repo"
printf '%s' "$password" | gh secret set VEYRA_KEY_PASSWORD --repo "$repo"
printf '%s' veyra | gh secret set VEYRA_KEY_ALIAS --repo "$repo"
gh variable set VEYRA_SIGNER_SHA256 --repo "$repo" --body "$cert"
echo "Signing configuration uploaded. Run Android workflow on main with publish=true."
