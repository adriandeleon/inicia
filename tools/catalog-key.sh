#!/usr/bin/env bash
# Makes the key pair that signs the catalog on inicia's site (once, or to replace a lost key):
#   tools/catalog-key.sh
# The private key goes straight into the CATALOG_SIGNING_KEY secret of the repository's
# catalog-signing environment (through gh), which only main can deploy to, and is never written
# anywhere else; a repository-wide secret of that name, which a workflow run on any branch could
# read, is removed. The public key goes into src/main/resources/dev/inicia/catalog-key.pub, to
# commit, so the next inicia.exe trusts it. A replaced key only reaches inicia.exe builds made after
# it: older ones keep to their built-in catalogs until they're downloaded again.
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
pub="$root/src/main/resources/dev/inicia/catalog-key.pub"
repo=adriandeleon/inicia
env=catalog-signing

# the environment, limited to main
gh api -X PUT "repos/$repo/environments/$env" --input - > /dev/null <<'JSON'
{ "deployment_branch_policy": { "protected_branches": false, "custom_branch_policies": true } }
JSON
if ! gh api "repos/$repo/environments/$env/deployment-branch-policies" --jq '.branch_policies[].name' | grep -qx main; then
  gh api -X POST "repos/$repo/environments/$env/deployment-branch-policies" -f name=main -f type=branch > /dev/null
fi

key=$(openssl genpkey -algorithm ed25519)
# through pipes, not <<<: older bash writes a here-string to a temporary file, which would put
# the private key on disk; printf is a builtin, so the key isn't on a command line either
printf '%s\n' "$key" | gh secret set CATALOG_SIGNING_KEY --repo "$repo" --env "$env"
printf '%s\n' "$key" | openssl pkey -pubout -outform DER | base64 -w0 > "$pub"
echo >> "$pub"
unset key
if gh secret list --repo "$repo" --json name --jq '.[].name' | grep -qx CATALOG_SIGNING_KEY; then
  gh secret delete CATALOG_SIGNING_KEY --repo "$repo"
fi
echo "CATALOG_SIGNING_KEY is set in the $env environment; the public key is in ${pub#"$root"/}: commit it."
