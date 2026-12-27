import io
import unittest
from unittest.mock import patch
from urllib.error import HTTPError

from discover_dizipal import discover, domain_number, probe, site_looks_valid


class DiscoverDiziPalTests(unittest.TestCase):
    def test_domain_is_limited_to_numbered_https_hosts(self):
        self.assertEqual(domain_number("https://dizipal1611.com"), 1611)
        for url in (
            "http://dizipal1611.com",
            "https://dizipal1611.com.evil.test",
            "https://dizipal1611.com/other",
            "https://user@dizipal1611.com",
        ):
            self.assertIsNone(domain_number(url))

    def test_challenge_is_not_accepted_as_site(self):
        page = (
            "dizipal /yabanci-dizi-izle /film-izle /series/test "
            "<script src='https://challenges.cloudflare.com/a.js'></script>"
        )
        self.assertFalse(site_looks_valid(page))

    def test_keeps_current_when_it_still_works(self):
        visited = []

        def check(url):
            visited.append(url)
            return url

        self.assertEqual(discover("https://dizipal1611.com", check=check), "https://dizipal1611.com")
        self.assertEqual(visited, ["https://dizipal1611.com"])

    def test_finds_first_verified_successor(self):
        visited = []

        def check(url):
            visited.append(url)
            return url if url.endswith("1613.com") else None

        self.assertEqual(discover("https://dizipal1611.com", check=check), "https://dizipal1613.com")
        self.assertEqual(len(visited), 3)

    def test_does_not_accept_backwards_redirect(self):
        def check(url):
            return "https://dizipal1600.com" if url.endswith("1612.com") else None

        self.assertIsNone(discover("https://dizipal1611.com", lookahead=1, check=check))

    def test_http_403_is_never_promoted(self):
        class Opener:
            def open(self, request, timeout):
                raise HTTPError(request.full_url, 403, "Forbidden", {}, None)

        with patch("discover_dizipal.urllib.request.build_opener", return_value=Opener()):
            self.assertIsNone(probe("https://dizipal1612.com"))

    def test_redirect_must_stay_inside_numbered_domain_family(self):
        class Redirect:
            status = 302
            headers = {"Location": "https://example.com/"}

            def close(self):
                pass

        class Opener:
            def open(self, request, timeout):
                return Redirect()

        with patch("discover_dizipal.urllib.request.build_opener", return_value=Opener()):
            self.assertIsNone(probe("https://dizipal1612.com"))

    def test_forward_redirect_to_cloudflare_challenge_is_accepted(self):
        class Redirect:
            status = 301
            headers = {"Location": "https://dizipal1613.com/"}

            def close(self):
                pass

        class Opener:
            def open(self, request, timeout):
                if "1612.com" in request.full_url:
                    return Redirect()
                raise HTTPError(
                    request.full_url,
                    403,
                    "Forbidden",
                    {"Cf-Mitigated": "challenge"},
                    io.BytesIO(b"Cloudflare challenge"),
                )

        with patch("discover_dizipal.urllib.request.build_opener", return_value=Opener()):
            self.assertEqual(probe("https://dizipal1612.com"), "https://dizipal1613.com")

    def test_redirect_to_plain_403_is_rejected(self):
        class Redirect:
            status = 301
            headers = {"Location": "https://dizipal1613.com/"}

            def close(self):
                pass

        class Opener:
            def open(self, request, timeout):
                if "1612.com" in request.full_url:
                    return Redirect()
                raise HTTPError(request.full_url, 403, "Forbidden", {}, io.BytesIO(b""))

        with patch("discover_dizipal.urllib.request.build_opener", return_value=Opener()):
            self.assertIsNone(probe("https://dizipal1612.com"))


if __name__ == "__main__":
    unittest.main()
