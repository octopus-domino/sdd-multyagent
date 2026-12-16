"""Local-only Keycloak fixture for Windows + WSL Podman. No production endpoints."""
import base64
import hashlib
import hmac
import io
import json
import re
import secrets
import subprocess
import sys
import tarfile
import time
import uuid
from html.parser import HTMLParser
from http.cookiejar import CookieJar, DefaultCookiePolicy
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import parse_qs, urlencode, urlsplit
from urllib.request import build_opener, HTTPCookieProcessor, HTTPRedirectHandler, ProxyHandler, Request

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "hybrid"))
from realm import realm

HOST = "http://127.0.0.1:5190"
ISSUER = HOST + "/realms/sdd"
UI = "http://127.0.0.1:5180"
REDIRECT = UI + "/bpmn-pilot.html"
OIDC = ISSUER + "/protocol/openid-connect"
LEGACY = "sdd-keycloak-local-v1"
NAME = "sdd-keycloak-local-v2"
IMAGE = "quay.io/keycloak/keycloak:26.4.7"
ROLES = ["operator"] + [r + "-reviewer" for r in
    "analyst product architect lead developer peer qa sdet devops operations security".split()]


def derive(seed, purpose):
    return hmac.new(seed, purpose.encode("ascii"), hashlib.sha256).hexdigest()


def subject(seed, role):
    return str(uuid.UUID(derive(seed, "sub/" + role)[:32], version=4))


def fixture(seed):
    spec = realm("https://127.0.0.1:5180", ROLES)
    spec["sslRequired"] = "none"
    client = spec["clients"][1]
    client["webOrigins"] = [UI]
    client["redirectUris"] = [UI + p for p in ("/", "/index.html", "/bpmn-pilot.html")]
    client["attributes"]["post.logout.redirect.uris"] = "##".join(client["redirectUris"])
    spec["users"] = [
        {"id": subject(seed, role), "username": role, "enabled": True,
         "email": role + "@example.invalid", "emailVerified": True, "firstName": "Pilot",
         "lastName": role, "clientRoles": {"sdd-api": [role]},
         "credentials": [{"type": "password", "temporary": False, "value": derive(seed, "password/" + role)}]}
        for role in ROLES]
    return spec


def pod(*args, data=None, check=True):
    return subprocess.run(["wsl.exe", "-d", "Ubuntu-24.04", "-u", "sddinfra", "--cd", "/home/sddinfra",
                           "--exec", "/usr/bin/podman", "--remote=false", *args], input=data or b"",
                          capture_output=True, timeout=600, check=check)


def owned(seed, name=NAME):
    info = json.loads(pod("inspect", "--type", "container", name).stdout)[0]
    if info["Config"]["Labels"].get("sdd.fixture") != derive(seed, "instance"):
        raise ValueError("foreign container")
    return info["State"]["Running"]


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


class LoopbackPolicy(DefaultCookiePolicy):
    """Match browser loopback treatment only for the local realm login POST."""
    def return_ok_secure(self, cookie, request):
        if (request.get_method() == "POST"
                and request.full_url.startswith(ISSUER + "/login-actions/authenticate?")
                and cookie.name in {"AUTH_SESSION_ID", "KC_AUTH_SESSION_HASH", "KC_RESTART"}):
            return True
        return super().return_ok_secure(cookie, request)


def browser():
    return build_opener(ProxyHandler({}), NoRedirect(), HTTPCookieProcessor(CookieJar(LoopbackPolicy())))


def import_fixture(seed):
    raw = json.dumps(fixture(seed)).encode()
    archive = io.BytesIO()
    with tarfile.open(fileobj=archive, mode="w") as tar:
        for folder in ("data", "data/import"):
            directory = tarfile.TarInfo(folder)
            directory.type = tarfile.DIRTYPE
            directory.mode = 0o750
            directory.uid = 1000
            tar.addfile(directory)
        entry = tarfile.TarInfo("data/import/sdd-realm.json")
        entry.uid = 1000
        entry.mode = 0o600
        entry.size = len(raw)
        tar.addfile(entry, io.BytesIO(raw))
    pod("cp", "-", NAME + ":/opt/keycloak/", data=archive.getvalue())


def start(seed):
    code = pod("container", "exists", NAME, check=False).returncode
    if code == 1:
        pod("create", "--name", NAME, "--label", "sdd.fixture=" + derive(seed, "instance"),
            "--publish", "127.0.0.1:5190:8080", "--pull=missing", IMAGE, "start-dev",
            "--hostname=" + HOST, "--import-realm")
    elif code != 0:
        raise RuntimeError("podman unavailable")
    if owned(seed):
        return verify_realm(seed)
    # Existing realms skip import. Stage v2 before releasing v1's loopback port.
    import_fixture(seed)
    old = pod("container", "exists", LEGACY, check=False).returncode
    if old not in (0, 1):
        raise RuntimeError("legacy container lookup failed")
    restore = old == 0 and owned(seed, LEGACY)
    if restore:
        pod("stop", LEGACY)
    try:
        pod("start", NAME)
        return verify_realm(seed)
    except BaseException:
        if restore:
            if owned(seed):
                pod("stop", NAME)
            if not owned(seed, LEGACY):
                pod("start", LEGACY)
        raise


def verify_realm(seed):
    for _ in range(90):
        try:
            with browser().open(ISSUER + "/.well-known/openid-configuration", timeout=2) as res:
                config = json.load(res)
            if config["issuer"] != ISSUER or config["jwks_uri"] != OIDC + "/certs":
                raise ValueError("issuer mismatch")
            break
        except OSError:
            time.sleep(2)
    else:
        raise TimeoutError("Keycloak discovery")
    if not owned(seed):
        raise RuntimeError("container stopped")
    pod("exec", NAME, "/bin/sh", "-c", "rm -f /opt/keycloak/data/import/sdd-realm.json")
    # Prove login before the existing runtime is stopped.
    for role in ROLES:
        # Diagnostic readback only. Orchestrator verifies signatures and permissions independently.
        payload = login(seed, role).split(".")[1]
        claims = json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
        aud = claims.get("aud")
        if (claims.get("sub") != subject(seed, role) or claims.get("iss") != ISSUER
                or claims.get("azp") != "sdd-workspace" or claims.get("typ") != "Bearer"
                or "sdd-api" not in (aud if isinstance(aud, list) else [aud])
                or role not in claims.get("resource_access", {}).get("sdd-api", {}).get("roles", [])):
            raise ValueError("fixture identity mismatch")
    with browser().open(Request(ISSUER, headers={"Accept":"application/json"}), timeout=10) as res:
        key = json.load(res)["public_key"]
    return json.dumps({"bindings": ",".join(subject(seed, role) + "=" + role for role in ROLES),
                       "publicKey": key})


class LoginPage(HTMLParser):
    action = None

    def handle_starttag(self, tag, attrs):
        values = dict(attrs)
        if tag == "form" and values.get("id") == "kc-form-login":
            self.action = values.get("action")


class LoginFailure(ValueError):
    """Fixed diagnostic codes only, never expose Location, cookies or credentials."""


def login(seed, role):
    """Exercise one locally generated test identity via the same public client and S256."""
    if role not in ROLES:
        raise ValueError("unknown fixture")
    client = browser()
    verifier, state = secrets.token_urlsafe(48), secrets.token_urlsafe(24)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip("=")
    fields = dict(client_id="sdd-workspace", redirect_uri=REDIRECT)
    params = urlencode(dict(fields, response_type="code", scope="openid", state=state,
                            code_challenge=challenge, code_challenge_method="S256"))
    page = LoginPage()
    with client.open(OIDC + "/auth?" + params, timeout=15) as res:
        page.feed(res.read(512000).decode())
    if not page.action or not page.action.startswith(ISSUER + "/login-actions/authenticate?"):
        raise ValueError("unexpected sign-in page")
    form = urlencode(dict(username=role, password=derive(seed, "password/" + role))).encode()
    try:
        with client.open(Request(page.action, data=form), timeout=30):
            raise ValueError("fixture login rejected")
    except HTTPError as redirect:
        with redirect:
            target = redirect.headers.get("Location", "")
            if redirect.code not in (302, 303) or not target.startswith(REDIRECT + "?"):
                raise LoginFailure(f"unexpected login response (HTTP {redirect.code})") from None
    response = parse_qs(urlsplit(target).query)
    if response.get("state") != [state] or len(response.get("code", [])) != 1:
        raise ValueError("invalid authorization response")
    exchange = urlencode(dict(fields, code=response["code"][0], grant_type="authorization_code",
                              code_verifier=verifier)).encode()
    with client.open(Request(OIDC + "/token", data=exchange), timeout=15) as res:
        return json.load(res)["access_token"]


def read_seed():
    # Read the ASCII wire format independently of the Windows console code page.
    line = sys.stdin.buffer.readline(70).removeprefix(b"\xef\xbb\xbf")
    if not re.fullmatch(rb"[0-9a-f]{64}(?:\r?\n)?", line):
        raise ValueError("invalid local seed input")
    return bytes.fromhex(line[:64].decode("ascii"))


if __name__ == "__main__":
    try:
        secret = read_seed()
        if sys.argv[1:] == ["check-input"]:
            if secret != bytes.fromhex("0123456789abcdef" * 4):
                raise ValueError("input mismatch")
            print("PASS: Keycloak input transport")
        elif sys.argv[1:] == ["start"]:
            print(start(secret))
        elif sys.argv[1:] == ["stop"] and owned(secret):
            pod("stop", NAME)
        else:
            raise ValueError("unknown action or already stopped")
    except LoginFailure as error:
        sys.exit(f"Keycloak PKCE check failed: {error}")
    except Exception as error:
        import traceback
        frame = next((f for f in reversed(traceback.extract_tb(error.__traceback__)) if f.filename == __file__), None)
        step = f"{frame.name} line {frame.lineno}" if frame else "startup"
        if frame and frame.name == "read_seed":
            sys.exit("Keycloak input rejected before contacting Podman. Check PowerShell stdin encoding. Keep the DPAPI file.")
        sys.exit(f"Local Keycloak failed in {step} ({type(error).__name__}). Check WSL Podman, port 5190, image and container logs.")
