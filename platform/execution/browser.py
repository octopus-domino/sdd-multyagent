"""Run the packaged application and real Chromium in the job's private network namespace."""
from pathlib import Path
import socket
import subprocess
import sys
import time
import zipfile
from playwright.sync_api import sync_playwright, expect, Error
from protocol import browser_cases, WEB_ROOT, WEB_SUITE

ORIGIN = "http://127.0.0.1:18080"


def exercise(browser, cases, files):
    for width in (360, 1280):
        for case in cases:
            context = browser.new_context(viewport={"width": width, "height": 800}, service_workers="block",
                                          accept_downloads=False, has_touch=width == 360)
            try:
                errors = []

                def guard(route):
                    if route.request.url.startswith(ORIGIN + "/"):
                        route.continue_()
                    else:
                        errors.append("external")
                        route.abort()

                context.route("**/*", guard)
                page = context.new_page()
                page.set_default_timeout(2500)
                page.on("pageerror", lambda _: errors.append("javascript"))
                page.on("requestfailed", lambda _: errors.append("network"))
                page.on("response", lambda r: errors.append("resource") if r.status >= 400 and
                        r.request.resource_type not in ("fetch", "xhr") else None)
                response = page.goto(ORIGIN + "/")
                if not response or response.status != 200 or response.body() != files[WEB_ROOT+"index.html"].encode():
                    raise AssertionError("wrong-entry")
                for step in case["steps"]:
                    op, selector, *args = step
                    element = page.locator("css=" + selector)
                    if op == "click":
                        element.tap() if width == 360 else element.click()
                    elif op == "fill":
                        element.fill(args[0])
                    elif op == "select":
                        element.select_option(value=args[0])
                    elif op == "press":
                        element.press(args[0])
                    else:
                        expect(element).to_be_visible(timeout=2500)
                        if op == "text":
                            expect(element).to_have_text(args[0], timeout=2500)
                        if op == "value":
                            expect(element).to_have_value(args[0], timeout=2500)
                if (errors or len(context.pages) != 1 or not page.url.startswith(ORIGIN + "/")
                        or page.evaluate("document.documentElement.scrollWidth > innerWidth || innerWidth !== " + str(width))):
                    raise AssertionError("page-health")
                print("UI_PASS", case["id"], width, flush=True)
            finally:
                context.close()


def verify(files, jar):
    cases = browser_cases(files[WEB_SUITE])
    with subprocess.Popen(["/usr/bin/java", "-Xmx192m", "-XX:ActiveProcessorCount=1", "-jar", str(jar),
                           "--server.address=127.0.0.1", "--server.port=18080"], stdin=subprocess.DEVNULL,
                          stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) as server:
        try:
            deadline = time.monotonic() + 18
            while server.poll() is None and time.monotonic() < deadline:
                try:
                    with socket.create_connection(("127.0.0.1", 18080), timeout=.25):
                        break
                except OSError:
                    time.sleep(.15)
            else:
                return 1
            with sync_playwright() as pw:
                with pw.chromium.launch(args=["--disable-dev-shm-usage", "--disable-background-networking"]) as browser:
                    exercise(browser, cases, files)
            return 0 if server.poll() is None else 1
        except (AssertionError, Error):
            print("UI_FAILED", flush=True)
            return 1
        finally:
            if server.poll() is None:
                server.terminate()
                try:
                    server.wait(timeout=3)
                except subprocess.TimeoutExpired:
                    server.kill()


if __name__ == "__main__":
    from protocol import decode
    jars = list(Path("target").glob("*.jar"))
    if len(jars) != 1 or not jars[0].is_file() or jars[0].is_symlink():
        sys.exit(1)
    files = decode(sys.stdin.buffer.read())
    with zipfile.ZipFile(jars[0]) as package:
        for path, content in files.items():
            if path.startswith(WEB_ROOT):
                name = "BOOT-INF/classes/static/" + path[len(WEB_ROOT):]
                if package.namelist().count(name) != 1 or package.getinfo(name).file_size != len(content.encode()) or package.read(name) != content.encode():
                    sys.exit(1)
    sys.exit(verify(files, jars[0]))
