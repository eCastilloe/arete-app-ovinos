#!/usr/bin/env bash
# HU-58 · Respaldo de la BD descargado la víspera de la demo (CA-N06.3, RNF-06).
#
# Reutiliza el workflow de HU-06 (.github/workflows/respaldo-bd.yml): lo dispara a mano,
# espera a que termine (pg_dump + verificación + cifrado AES-256) y descarga el artefacto.
# Los secretos (URL de Neon y contraseña del cifrado) nunca salen de GitHub.
#
# Uso (desde la raíz del repo, con `gh auth login` hecho):
#   bash api/scripts/respaldo_vispera.sh            # deja el archivo en respaldos/AAAA-MM-DD/
#   bash api/scripts/respaldo_vispera.sh --verificar # además lo descifra y lo lista con pg_restore
#
# respaldos/ está en .gitignore: el .gpg NUNCA se sube al repo.
set -euo pipefail

WORKFLOW="respaldo-bd.yml"
FECHA="$(TZ=America/Mexico_City date +%Y-%m-%d)"
DESTINO="respaldos/${FECHA}"
VERIFICAR="${1:-}"

command -v gh >/dev/null || { echo "Falta GitHub CLI (gh)"; exit 1; }
gh auth status >/dev/null 2>&1 || { echo "Primero: gh auth login"; exit 1; }

echo "Disparando '${WORKFLOW}' en main…"
ANTES="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
gh workflow run "$WORKFLOW" --ref main

# gh workflow run no devuelve el id: se busca la corrida manual creada después de ANTES.
RUN_ID=""
for _ in $(seq 1 30); do
  RUN_ID="$(gh run list --workflow "$WORKFLOW" --event workflow_dispatch --limit 5 \
            --json databaseId,createdAt \
            --jq "[.[] | select(.createdAt >= \"${ANTES}\")][0].databaseId // empty")"
  [ -n "$RUN_ID" ] && break
  sleep 4
done
[ -n "$RUN_ID" ] || { echo "No apareció la corrida; revisa Actions → Respaldo semanal de la BD"; exit 1; }

echo "Corrida ${RUN_ID}; esperando a que termine…"
gh run watch "$RUN_ID" --exit-status

mkdir -p "$DESTINO"
gh run download "$RUN_ID" --dir "$DESTINO"
ARCHIVO="$(find "$DESTINO" -name '*.dump.gpg' -print -quit)"
[ -n "$ARCHIVO" ] || { echo "El artefacto no trae el .dump.gpg"; exit 1; }

( cd "$(dirname "$ARCHIVO")" && sha256sum "$(basename "$ARCHIVO")" > SHA256SUMS )
echo
echo "Respaldo descargado: ${ARCHIVO}"
echo "Tamaño: $(du -h "$ARCHIVO" | cut -f1)   SHA-256: $(cut -d' ' -f1 "$(dirname "$ARCHIVO")/SHA256SUMS")"
echo "Corrida: $(gh run view "$RUN_ID" --json url --jq .url)"

if [ "$VERIFICAR" = "--verificar" ]; then
  command -v gpg >/dev/null && command -v pg_restore >/dev/null \
    || { echo "--verificar necesita gpg y pg_restore (PostgreSQL 17)"; exit 1; }
  TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
  gpg --decrypt --output "$TMP/arete.dump" "$ARCHIVO"     # pide la contraseña de respaldos
  TABLAS="$(pg_restore --list "$TMP/arete.dump" | grep -c 'TABLE DATA')"
  echo "Tablas con datos en el respaldo: ${TABLAS}"
  [ "$TABLAS" -ge 30 ] || { echo "El respaldo parece incompleto"; exit 1; }
fi
