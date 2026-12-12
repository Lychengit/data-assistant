#!/usr/bin/env bash
# 官方镜像会 source 初始化入口，子进程保留调用方的 shell 设置。
(
    set -euo pipefail
    directory=/opt/assistant/migrations
    args=(-X -U "${POSTGRES_USER}" -d "${POSTGRES_DB}" -v ON_ERROR_STOP=1)
    psql "${args[@]}" -c 'CREATE TABLE IF NOT EXISTS schema_migration_local (
        file_name text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now(), sha256 text)'
    while IFS= read -r file; do
        name=${file##*/}
        [[ "$name" =~ ^V[0-9]+__[A-Za-z0-9_-]+[.]sql$ ]] || exit 1
        checksum=$(sed -e '1s/^\xEF\xBB\xBF//' -e 's/\r$//' "$file" | sha256sum)
        psql "${args[@]}" --single-transaction -f "$file" \
            -c "INSERT INTO schema_migration_local (file_name, sha256) VALUES ('$name', '${checksum%% *}')"
    done < <(printf '%s\n' "$directory"/V*.sql | LC_ALL=C sort -V)
)
