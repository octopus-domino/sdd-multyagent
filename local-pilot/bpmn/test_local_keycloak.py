"""No network or real credentials. Exercise discovery, fixture isolation, and OIDC redirects."""
import base64
import hashlib
import io
import json
import unittest
from unittest.mock import patch
from urllib.error import HTTPError
from urllib.parse import parse_qs, urlsplit
import local_keycloak as kc


class LocalRealmTest(unittest.TestCase):
    def test_seed_transport(self):
        value = bytes(range(32))
        raw = value.hex().encode("ascii")
        for line in (raw, raw+b"\n", raw+b"\r\n", b"\xef\xbb\xbf"+raw+b"\r\n"):
            with patch.object(kc.sys, "stdin", io.TextIOWrapper(io.BytesIO(line), encoding="cp1251")):
                self.assertEqual(kc.read_seed(), value)

    def test_invalid_seed_transport(self):
        raw = b"ab"*32
        for line in (b"", raw[:-1], raw+b"f", b"xx"+raw[2:], raw+b" ", raw.decode().encode("utf-16")):
            with patch.object(kc.sys, "stdin", io.TextIOWrapper(io.BytesIO(line))):
                with self.assertRaisesRegex(ValueError, "^invalid local seed input$"):
                    kc.read_seed()

    def test_secure_login_cookie_is_limited_to_local_form(self):
        jar = kc.CookieJar(kc.LoopbackPolicy())
        from email.message import Message
        from urllib.response import addinfourl
        headers = Message()
        headers.add_header("Set-Cookie", "AUTH_SESSION_ID=test; Path=/realms/sdd/; Secure; HttpOnly; SameSite=None")
        headers.add_header("Set-Cookie", "unrelated=x; Path=/; Secure")
        jar.extract_cookies(addinfourl(io.BytesIO(), headers, kc.ISSUER), kc.Request(kc.OIDC+"/auth"))
        action = kc.ISSUER+"/login-actions/authenticate?session_code=test"
        for url, data, expected in [(action,b"","AUTH_SESSION_ID=test"), (action,None,None),
                                    (action.replace("5190","5180"),b"",None),
                                    (kc.OIDC+"/token",b"",None)]:
            req = kc.Request(url,data=data)
            jar.add_cookie_header(req)
            self.assertEqual(req.get_header("Cookie"),expected)

    def test_v1_is_retained_and_restored_on_failed_v2_login(self):
        from unittest.mock import call
        with patch.object(kc,"pod") as pod, patch.object(kc,"owned") as owned, patch.object(kc,"verify_realm") as verify:
            pod.return_value.returncode = 0
            owned.side_effect = [False, True, True, False]
            verify.side_effect = kc.LoginFailure("rejected")
            with self.assertRaises(kc.LoginFailure):
                kc.start(bytes(32))
            self.assertEqual(pod.call_args_list[-4:], [call("stop",kc.LEGACY),call("start",kc.NAME),
                                                     call("stop",kc.NAME),call("start",kc.LEGACY)])

    def test_foreign_v1_is_never_stopped(self):
        with patch.object(kc,"pod") as pod, patch.object(kc,"owned") as owned:
            pod.return_value.returncode = 0
            owned.side_effect = [False, ValueError("foreign container")]
            with self.assertRaisesRegex(ValueError,"foreign container"):
                kc.start(bytes(32))
            self.assertFalse(any(c.args[0] in ("stop","start","rm") for c in pod.call_args_list))

    def test_isolated_profiles(self):
        spec = kc.fixture(bytes(32))
        self.assertEqual(len(spec["users"]), 12)
        self.assertEqual(len({u["id"] for u in spec["users"]}), 12)
        self.assertEqual(len({u["credentials"][0]["value"] for u in spec["users"]}), 12)
        for u in spec["users"]:
            self.assertEqual(u["clientRoles"], {"sdd-api": [u["username"]]})
        client = spec["clients"][1]
        self.assertIn("basic",client["defaultClientScopes"])
        self.assertFalse(client["directAccessGrantsEnabled"])
        self.assertEqual(client["webOrigins"], [kc.UI])
        self.assertIn(kc.REDIRECT, client["redirectUris"])
        self.assertEqual(client["attributes"]["pkce.code.challenge.method"], "S256")
        self.assertNotEqual(kc.subject(bytes(32),"operator"), kc.subject(bytes([1])*32,"operator"))

    def test_cannot_send_form_to_another_origin(self):
        with patch.object(kc,"browser") as browser:
            client = browser.return_value
            client.open.return_value = io.BytesIO(b'<form id="kc-form-login" action="http://example.invalid/">')
            with self.assertRaises(ValueError):
                kc.login(bytes(32),"operator")
            self.assertEqual(client.open.call_count,1)

    def test_code_exchange(self):
        params = {}
        def request(url, timeout):
            if isinstance(url,str):
                params.update(parse_qs(urlsplit(url).query))
                html = '<form id="kc-form-login" action="' + kc.ISSUER + '/login-actions/authenticate?x=y">'
                return io.BytesIO(html.encode())
            if url.full_url == kc.OIDC + "/token":
                fields = parse_qs(url.data.decode())
                digest = hashlib.sha256(fields["code_verifier"][0].encode()).digest()
                self.assertEqual(params["code_challenge"], [base64.urlsafe_b64encode(digest).decode().rstrip("=")])
                self.assertEqual(fields["code"], ["fixture"])
                return io.BytesIO(json.dumps({"access_token":"sample"}).encode())
            target = kc.REDIRECT + "?code=fixture&state=" + params["state"][0]
            raise HTTPError(url.full_url,302,"Found",{"Location":target},io.BytesIO())
        with patch.object(kc,"browser") as browser:
            browser.return_value.open.side_effect = request
            self.assertEqual(kc.login(bytes(32),"operator"),"sample")

    def test_reuse_checks_all_users_without_replacing_or_restarting(self):
        seed = bytes(32)
        def token(_, role):
            claims = {"sub":kc.subject(seed, role), "iss":kc.ISSUER, "azp":"sdd-workspace",
                      "typ":"Bearer", "aud":["sdd-api"], "resource_access":{"sdd-api":{"roles":[role]}}}
            return "test." + base64.urlsafe_b64encode(json.dumps(claims).encode()).decode() + ".test"
        with patch.object(kc,"pod") as pod, patch.object(kc,"browser") as browser, patch.object(kc,"login") as login:
            login.side_effect = token
            pod.return_value.returncode = 0
            pod.return_value.stdout = json.dumps([{"Config":{"Labels":{"sdd.fixture":kc.derive(seed, "instance")}},
                                                    "State":{"Running":True}}]).encode()
            browser.return_value.open.side_effect = [
                io.BytesIO(json.dumps({"issuer":kc.ISSUER, "jwks_uri":kc.OIDC+"/certs"}).encode()),
                io.BytesIO(b'{"public_key":"fixture"}')]
            bindings = json.loads(kc.start(seed))["bindings"]
            self.assertEqual(len(bindings.split(",")),12)
            self.assertEqual(login.call_count,12)
            self.assertFalse(any(c.args[0] in ("create","cp","start","stop") for c in pod.call_args_list))

    def test_import_contains_only_generated_local_realm(self):
        with patch.object(kc,"pod") as pod:
            kc.import_fixture(bytes(32))
            with kc.tarfile.open(fileobj=io.BytesIO(pod.call_args.kwargs["data"])) as tar:
                doc = tar.getmember("data/import/sdd-realm.json")
                self.assertEqual(doc.mode,0o600)
                self.assertEqual(json.load(tar.extractfile(doc))["realm"],"sdd")

    def test_foreign_container_is_not_started(self):
        with patch.object(kc,"pod") as pod:
            pod.return_value.returncode = 0
            pod.return_value.stdout = b'[{"Config":{"Labels":{"sdd.fixture":"other"}}}]'
            with self.assertRaises(ValueError):
                kc.start(bytes(32))
            self.assertEqual(pod.call_count,2)


if __name__ == "__main__":
    unittest.main()
