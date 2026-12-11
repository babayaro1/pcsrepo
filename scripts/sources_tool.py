#!/usr/bin/env python3
"""sources.json için doğrulama ve erişilebilirlik kontrolü. Yalnızca Python standart kütüphanesi.

  python scripts/sources_tool.py validate [--file sources.json]
  python scripts/sources_tool.py check    [--file sources.json] [--out status.json] [--keep-if-unchanged]

validate : biçim hatalarında 1 ile çıkar (CI'da hatalı yapılandırmayı yakalar).
check    : her kaynak için bağlantı durumu, HTTP kodu, son kontrol tarihi ve hata mesajını status.json'a yazar.
"""
import argparse
import datetime
import ipaddress
import json
import re
import socket
import ssl
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

KEY_RE = re.compile(r"^[A-Za-z0-9_.-]{1,64}$")
TIMEOUT_S = 15
USER_AGENT = "PersonalCloudStreamRepo-StatusCheck/1.0"
SIGNIFICANT = ("url", "state", "httpStatus", "error")
MAX_AGE = datetime.timedelta(hours=24)


def now_iso():
    return datetime.datetime.now(datetime.timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def load_sources(path):
    """(geçerli, hatalı) sözlüklerini döndürür; yapısal hatada ValueError fırlatır."""
    try:
        with open(path, encoding="utf-8") as fh:
            data = json.load(fh)
    except (OSError, json.JSONDecodeError) as exc:
        raise ValueError(f"{path} okunamadı/geçersiz JSON: {exc}")
    if not isinstance(data, dict):
        raise ValueError(f"{path} bir JSON nesnesi olmalı")

    good, bad = {}, {}
    for key, value in data.items():
        if key.startswith("_"):
            continue
        if not KEY_RE.match(key):
            bad[key] = "anahtar adı geçersiz"
        elif not isinstance(value, str):
            bad[key] = "değer metin olmalı"
        else:
            problem = check_url(value)
            if problem:
                bad[key] = problem
            else:
                good[key] = value.strip().rstrip("/")
    return good, bad


def check_url(value):
    """Eklentideki SourceUrl kurallarının aynısı: sorun varsa açıklama, yoksa None."""
    parsed = urllib.parse.urlsplit(value.strip())
    host = (parsed.hostname or "").lower()
    if parsed.scheme != "https":
        return "yalnızca https adresleri kabul edilir"
    if not host:
        return "alan adı bulunamadı"
    if parsed.username or parsed.password:
        return "kullanıcı bilgisi içeren adres kabul edilmez"
    if parsed.query or parsed.fragment:
        return "adres sorgu (?) ya da parça (#) içeremez"
    try:
        ipaddress.ip_address(host)
        return "IP adresi kabul edilmez"
    except ValueError:
        pass
    if host.isdigit() or "." not in host or host == "localhost" or host.endswith(
        (".local", ".localhost", ".internal", ".lan", ".invalid", ".test", ".onion")
    ):
        return "yerel/geçersiz alan adı kabul edilmez"
    return None


def cmd_validate(args):
    try:
        good, bad = load_sources(args.file)
    except ValueError as exc:
        print(f"HATA: {exc}")
        return 1
    for key, url in good.items():
        print(f"ok    {key} -> {url}")
    for key, why in bad.items():
        print(f"HATA  {key}: {why}")
    if not good:
        print("HATA: geçerli hiçbir kaynak adresi yok (dosya boş ya da tamamen bozuk)")
        return 1
    return 1 if bad else 0


def probe(url):
    started = time.monotonic()
    result = {"url": url, "checkedAt": now_iso()}
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept": "*/*"})
    try:
        with urllib.request.urlopen(request, timeout=TIMEOUT_S) as resp:
            resp.read(1024)
            status = resp.status
            if resp.geturl().rstrip("/") != url.rstrip("/"):
                result["finalUrl"] = resp.geturl()
        result.update(httpStatus=status, state="ok" if status < 400 else "http_error", error=None)
    except urllib.error.HTTPError as exc:
        result.update(httpStatus=exc.code, state="http_error", error=f"HTTP {exc.code} {exc.reason}")
    except urllib.error.URLError as exc:
        reason = exc.reason
        result["httpStatus"] = None
        if isinstance(reason, socket.gaierror):
            result.update(state="dns_error", error=f"alan adı çözümlenemedi (NXDOMAIN/DNS): {reason}")
        elif isinstance(reason, (socket.timeout, TimeoutError)):
            result.update(state="timeout", error=f"zaman aşımı ({TIMEOUT_S} sn)")
        elif isinstance(reason, ssl.SSLError):
            result.update(state="tls_error", error=f"TLS/sertifika hatası: {reason}")
        else:
            result.update(state="error", error=f"bağlantı hatası: {reason}")
    except (socket.timeout, TimeoutError):
        result.update(httpStatus=None, state="timeout", error=f"zaman aşımı ({TIMEOUT_S} sn)")
    except Exception as exc:  # beklenmeyen hata tek kaynağı bozar, tüm kontrolü değil
        result.update(httpStatus=None, state="error", error=f"{type(exc).__name__}: {exc}")
    result["ok"] = result["state"] == "ok"
    result["responseMs"] = int((time.monotonic() - started) * 1000)
    return result


def cmd_check(args):
    try:
        good, bad = load_sources(args.file)
    except ValueError as exc:
        print(f"HATA: {exc}")
        return 1

    report = {"generatedAt": now_iso(), "sources": {}}
    for key, url in good.items():
        report["sources"][key] = probe(url)
        r = report["sources"][key]
        print(f"{key}: {r['state']} http={r['httpStatus']} {r['responseMs']}ms {r['error'] or ''}")
    for key, why in bad.items():
        report["sources"][key] = {
            "url": None, "ok": False, "state": "invalid_config", "httpStatus": None,
            "checkedAt": now_iso(), "responseMs": None, "error": f"yapılandırma hatası: {why}",
        }
        print(f"{key}: invalid_config {why}")

    if args.keep_if_unchanged and unchanged(args.out, report):
        print("Anlamlı bir değişiklik yok; status.json yeniden yazılmadı.")
        return 0
    with open(args.out, "w", encoding="utf-8") as fh:
        json.dump(report, fh, ensure_ascii=False, indent=2)
        fh.write("\n")
    return 0


def unchanged(path, new_report):
    """Durum aynıysa ve dosya 24 saatten tazeyse gereksiz commit üretmemek için True."""
    try:
        with open(path, encoding="utf-8") as fh:
            old = json.load(fh)
        generated = datetime.datetime.fromisoformat(old["generatedAt"].replace("Z", "+00:00"))
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        return False
    if datetime.datetime.now(datetime.timezone.utc) - generated > MAX_AGE:
        return False
    old_sources, new_sources = old.get("sources", {}), new_report["sources"]
    if old_sources.keys() != new_sources.keys():
        return False
    return all(
        all(old_sources[k].get(f) == new_sources[k].get(f) for f in SIGNIFICANT) for k in new_sources
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="command", required=True)
    for name in ("validate", "check"):
        p = sub.add_parser(name)
        p.add_argument("--file", default="sources.json")
        if name == "check":
            p.add_argument("--out", default="status.json")
            p.add_argument("--keep-if-unchanged", action="store_true")
    args = parser.parse_args()
    sys.exit(cmd_validate(args) if args.command == "validate" else cmd_check(args))


if __name__ == "__main__":
    main()
