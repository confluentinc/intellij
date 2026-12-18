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
    # vault's output is dropped on failure, and no message here ever includes a value
    if ! e2e_value=$(vault kv get -field="$e2e_field" "$e2e_path" 2>/dev/null) || [ -z "$e2e_value" ]; then
        echo "Error: could not read a non-empty $e2e_field from $e2e_path in Vault" >&2
        unset e2e_entry e2e_path e2e_field e2e_value
        return 1 2>/dev/null || exit 1
    fi
    export "$(echo "$e2e_field" | tr '[:lower:]' '[:upper:]')"="$e2e_value"
done
unset e2e_entry e2e_path e2e_field e2e_value E2E_VAULT_PREFIX

echo "[INFO] E2E secrets retrieved from Vault"
