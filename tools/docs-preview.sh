#!/usr/bin/env bash
# Local preview of the documentation site (nothing is published): http://127.0.0.1:8000
# Installs MkDocs into build/docs-venv on the first run.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VENV="$ROOT/build/docs-venv"
if [[ ! -x "$VENV/bin/mkdocs" ]]; then
  python3 -m venv "$VENV"
  "$VENV/bin/pip" install -q -r "$ROOT/docs/requirements.txt"
fi
cd "$ROOT"
exec "$VENV/bin/mkdocs" serve
