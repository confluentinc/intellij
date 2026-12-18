#!/bin/bash
# Export the E2E UI tests' CCloud credentials from Vault. CI only: local runs read them from a
# repo-root .env instead (see CONTRIBUTING.md).
# Usage: . scripts/get-e2e-secrets.sh

if [[ "${BASH_SOURCE[0]}" == "${0}" ]]; then
    set -euo pipefail
fi

export VAULT_ADDR="${VAULT_ADDR:-https://non-prod.vault.internal.confluent.cloud}"
E2E_VAULT_PREFIX="stag/kv/semaphore/intellij/e2e"

# path:field pairs; each field uppercases to its env var name
for entry in \
    ccloud-user:e2e_username ccloud-user:e2e_password \
    kafka:e2e_kafka_api_key kafka:e2e_kafka_api_secret \
    schema-registry:e2e_sr_api_key schema-registry:e2e_sr_api_secret; do
    path="$E2E_VAULT_PREFIX/${entry%%:*}"
    field="${entry#*:}"
    # vault's output is dropped on failure, and no message here ever includes a value
    if ! value=$(vault kv get -field="$field" "$path" 2>/dev/null) || [ -z "$value" ]; then
        echo "Error: could not read a non-empty $field from $path in Vault" >&2
        unset entry path field value
        return 1 2>/dev/null || exit 1
    fi
    export "$(echo "$field" | tr '[:lower:]' '[:upper:]')"="$value"
done
unset entry path field value E2E_VAULT_PREFIX

echo "[INFO] E2E secrets retrieved from Vault"
