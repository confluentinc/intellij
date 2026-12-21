#!/bin/bash
# Export the E2E UI tests' CCloud credentials from Vault. CI only: local runs read them from a
# repo-root .env instead (see CONTRIBUTING.md).
# Usage: . scripts/get-e2e-secrets.sh

if [[ "${BASH_SOURCE[0]}" == "${0}" ]]; then
    set -euo pipefail
fi

export VAULT_ADDR="${VAULT_ADDR:-https://non-prod.vault.internal.confluent.cloud}"
E2E_VAULT_PREFIX="stag/kv/semaphore/intellij/e2e"

# vault path:field pairs (e2e_ names, since zsh ties $path to $PATH); each field uppercases to its env var name
for e2e_entry in \
    ccloud-user:e2e_username ccloud-user:e2e_password \
    kafka:e2e_kafka_api_key kafka:e2e_kafka_api_secret \
    schema-registry:e2e_sr_api_key schema-registry:e2e_sr_api_secret; do
    e2e_path="$E2E_VAULT_PREFIX/${e2e_entry%%:*}"
    e2e_field="${e2e_entry#*:}"
    # stdout carries the value, so only vault's stderr (an auth or network error) reaches the log
    e2e_err=$(mktemp)
    if ! e2e_value=$(vault kv get -field="$e2e_field" "$e2e_path" 2>"$e2e_err") || [ -z "$e2e_value" ]; then
        echo "Error: could not read a non-empty $e2e_field from $e2e_path in Vault: $(head -c 500 "$e2e_err")" >&2
        rm -f "$e2e_err"
        unset e2e_entry e2e_path e2e_field e2e_value e2e_err
        return 1 2>/dev/null || exit 1
    fi
    rm -f "$e2e_err"
    export "$(echo "$e2e_field" | tr '[:lower:]' '[:upper:]')"="$e2e_value"
done
unset e2e_entry e2e_path e2e_field e2e_value e2e_err E2E_VAULT_PREFIX

echo "[INFO] E2E secrets retrieved from Vault"
