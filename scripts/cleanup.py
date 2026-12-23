"""Apaga anexos antigos das conversas (bucket jp-media). Fotos e capas de perfil não são tocadas."""
import json
import os
import sys
import urllib.request
from datetime import datetime, timedelta, timezone

BUCKET = "jp-media"


def request(method, path, body):
    key = os.environ["SUPABASE_SERVICE_KEY"].strip()
    call = urllib.request.Request(
        os.environ["SUPABASE_URL"].rstrip("/") + "/storage/v1/" + path,
        data=json.dumps(body).encode(), method=method,
        headers={"apikey": key, "Authorization": "Bearer " + key, "Content-Type": "application/json"})
    with urllib.request.urlopen(call, timeout=60) as response:
        return json.load(response)


def list_files(prefix=""):
    offset = 0
    while True:
        page = request("POST", "object/list/" + BUCKET, {
            "prefix": prefix, "limit": 100, "offset": offset,
            "sortBy": {"column": "name", "order": "asc"}})
        for item in page:
            path = prefix + "/" + item["name"] if prefix else item["name"]
            if item.get("id") is None:  # pasta
                yield from list_files(path)
            else:
                created = datetime.fromisoformat(item["created_at"].replace("Z", "+00:00"))
                yield path, created, int((item.get("metadata") or {}).get("size", 0))
        if len(page) < 100:
            return
        offset += len(page)


def choose(files, now, keep_days, max_bytes):
    """Vencidos, e depois os mais antigos até caber no limite. Nada das últimas 24 h."""
    total = sum(size for _, _, size in files)
    expired_before = now - timedelta(days=keep_days)
    protected_after = now - timedelta(hours=24)
    doomed = []
    for path, created, size in sorted(files, key=lambda f: f[1]):
        if created < protected_after and (created < expired_before or total > max_bytes):
            doomed.append(path)
            total -= size
    return doomed, total


def main():
    if not os.environ.get("SUPABASE_SERVICE_KEY", "").strip():
        print("::warning::Sem o segredo SUPABASE_SERVICE_KEY: nada foi apagado.")
        return
    keep_days = int(os.environ.get("KEEP_DAYS") or 30)
    max_mb = int(os.environ.get("MAX_MB") or 800)
    if keep_days < 1 or max_mb < 50:
        sys.exit("KEEP_DAYS precisa ser >= 1 e MAX_MB >= 50.")
    files = list(list_files())
    doomed, remaining = choose(files, datetime.now(timezone.utc), keep_days, max_mb * 1024 * 1024)
    # O log do repositório é público: só números, nunca caminhos.
    print(f"{len(files)} arquivos, {len(doomed)} para apagar, {remaining / 1048576:.1f} MB depois.")
    if os.environ.get("DRY_RUN") == "true":
        print("Simulação: nada foi apagado.")
        return
    for start in range(0, len(doomed), 100):
        request("DELETE", "object/" + BUCKET, {"prefixes": doomed[start:start + 100]})
    print("Limpeza concluída.")


if __name__ == "__main__":
    main()
