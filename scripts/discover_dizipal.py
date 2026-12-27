#!/usr/bin/env python3
"""Find a verified successor to the DiziPal address in sources.json.

An expected site page can replace the current address. A forward redirect from
the configured address to another numbered DiziPal host is also accepted when
the target answers with a Cloudflare challenge. A challenge on a standalone
candidate is not proof that the candidate works.
"""

import argparse
import json
import os
import re
import sys
import tempfile
import urllib.error
import urllib.parse
import urllib.request


DOMAIN = re.compile(r"^https://dizipal([1-9][0-9]*)\.com/?$", re.IGNORECASE)
MAX_BYTES = 2 * 1024 * 1024
USER_AGENT = (
    "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, fp, code, msg, headers, newurl):
        return None


def domain_number(url):
    match = DOMAIN.fullmatch(url.strip())
    return int(match.group(1)) if match else None


def site_looks_valid(html):
    text = html.lower()
    return (
        "dizipal" in text
        and "/yabanci-dizi-izle" in text
        and "/film-izle" in text
        and ("/series/" in text or "/movies/" in text or "/platform-bolumler/" in text)
        and "cf-chl-" not in text
        and "challenges.cloudflare.com" not in text
    )


def probe(url, timeout=8):
    """Return a verified base URL, or None. Redirects stay in the number series."""
    opener = urllib.request.build_opener(NoRedirect())
    current = url.rstrip("/")
    if domain_number(current) is None:
        return None
    redirected = False

    for _ in range(4):
        request = urllib.request.Request(
            current + "/", headers={"User-Agent": USER_AGENT, "Accept": "text/html"}
        )
        try:
            response = opener.open(request, timeout=timeout)
        except urllib.error.HTTPError as exc:
            response = exc
        except (OSError, ValueError) as exc:
            print(f"  {current}: {type(exc).__name__}: {exc}")
            return None

        try:
            status = response.status
            if status in (301, 302, 303, 307, 308):
                location = response.headers.get("Location")
                if not location:
                    return None
                target = urllib.parse.urljoin(current + "/", location)
                parsed = urllib.parse.urlsplit(target)
                next_base = f"{parsed.scheme}://{parsed.netloc}"
                next_number = domain_number(next_base)
                if (
                    next_number is None
                    or next_number <= domain_number(current)
                    or parsed.username
                    or parsed.password
                ):
                    return None
                current = next_base
                redirected = True
                continue
            if status != 200:
                if (
                    redirected
                    and status in (403, 503)
                    and response.headers.get("Cf-Mitigated", "").lower() == "challenge"
                ):
                    print(f"  {current}: eski adresten yönlendirme + Cloudflare doğrulaması")
                    return current
                print(f"  {current}: HTTP {status}; doğrulanmadı")
                return None
            content_type = response.headers.get("Content-Type", "").lower()
            if "text/html" not in content_type:
                return None
            body = response.read(MAX_BYTES + 1)
            if len(body) > MAX_BYTES:
                return None
            html = body.decode("utf-8", errors="replace")
            if site_looks_valid(html):
                print(f"  {current}: site yapısı doğrulandı")
                return current
            print(f"  {current}: beklenen site yapısı bulunamadı")
            return None
        finally:
            response.close()
    return None


def discover(current, lookahead=7, check=probe):
    number = domain_number(current)
    if number is None:
        raise ValueError("dizipal adresi https://dizipalSAYI.com biçiminde olmalı")

    verified = check(current)
    if verified is not None and (domain_number(verified) or 0) >= number:
        return verified

    for candidate_number in range(number + 1, number + lookahead + 1):
        candidate = f"https://dizipal{candidate_number}.com"
        verified = check(candidate)
        if verified is not None and domain_number(verified) >= number:
            return verified
    return None


def save_sources(path, data):
    directory = os.path.dirname(os.path.abspath(path))
    descriptor, temporary = tempfile.mkstemp(prefix=".sources-", suffix=".json", dir=directory)
    try:
        with os.fdopen(descriptor, "w", encoding="utf-8") as handle:
            json.dump(data, handle, ensure_ascii=False, indent=2)
            handle.write("\n")
        os.replace(temporary, path)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--file", default="sources.json")
    parser.add_argument("--lookahead", type=int, default=7)
    parser.add_argument("--timeout", type=int, default=8)
    args = parser.parse_args(argv)
    if args.lookahead not in range(1, 31) or args.timeout not in range(1, 31):
        parser.error("lookahead ve timeout 1..30 aralığında olmalı")

    with open(args.file, encoding="utf-8") as handle:
        data = json.load(handle)
    current = data.get("dizipal")
    if not isinstance(current, str) or domain_number(current) is None:
        print("HATA: sources.json içinde geçerli dizipal adresi yok", file=sys.stderr)
        return 1

    print(f"DiziPal adresi: {current}")
    found = discover(current, args.lookahead, lambda url: probe(url, args.timeout))
    if found is None:
        print("Yeni adres doğrulanamadı; sources.json korundu")
    elif found != current:
        data["dizipal"] = found
        save_sources(args.file, data)
        print(f"DiziPal adresi güncellendi: {current} -> {found}")
    else:
        print("Mevcut adres doğrulandı; değişiklik yok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
