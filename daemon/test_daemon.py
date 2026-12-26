#!/usr/bin/env python3
"""Unit & integration tests for the Small Android Studio Linux VM HTTPS Daemon."""

import json
import ssl
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path

from studio_daemon import StudioDaemonCore, compute_project_cache_dir, create_https_server


class StudioDaemonTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.workspace = self.root / "workspace"
        self.state_dir = self.root / "state"
        self.project_dir = self.workspace / "SampleComposeApp"
        (self.project_dir / "app" / "src" / "main" / "java" / "com" / "sample" / "ui").mkdir(
            parents=True
        )
        (self.project_dir / "settings.gradle.kts").write_text(
            'rootProject.name = "SampleComposeApp"\ninclude(":app")\n',
            encoding="utf-8",
        )
        (self.project_dir / "gradle").mkdir(parents=True, exist_ok=True)
        (self.project_dir / "gradle" / "libs.versions.toml").write_text(
            '[versions]\nwindow = "1.5.0"\n\n[libraries]\nandroidx-window = { module = "androidx.window:window", version.ref = "window" }\n',
            encoding="utf-8",
        )
        (self.project_dir / "build.gradle.kts").write_text(
            'plugins { id("org.jetbrains.compose") apply false }\ndependencies { implementation(libs.androidx.window) }\n',
            encoding="utf-8",
        )
        (
            self.project_dir
            / "app"
            / "src"
            / "main"
            / "java"
            / "com"
            / "sample"
            / "ui"
            / "GreetingCard.kt"
        ).write_text(
            "package com.sample.ui\n\n"
            "@Composable\n"
            "fun GreetingCard(name: String) {}\n\n"
            "data class GreetingUiState(val title: String)\n",
            encoding="utf-8",
        )
        gradlew = self.project_dir / "gradlew"
        gradlew.write_text(
            "#!/usr/bin/env bash\n"
            "echo \"w: file://$PWD/app/src/main/java/com/sample/ui/GreetingCard.kt:4:5 Unused parameter 'name'\"\n"
            "mkdir -p app/build/outputs/apk/debug\n"
            "printf 'FAKE_APK_BINARY_FOR_DAEMON_UNIT_TEST' > app/build/outputs/apk/debug/SampleComposeApp-debug.apk\n"
            "exit 0\n",
            encoding="utf-8",
        )
        gradlew.chmod(0o755)

    def tearDown(self):
        self.tmp.cleanup()

    def test_https_endpoints_auth_indexing_and_build(self):
        httpd, core, pairing = create_https_server(
            self.workspace, self.state_dir, host="127.0.0.1", port=0
        )
        core.cache_root = self.root / "gradle_caches"
        thread = threading.Thread(target=httpd.serve_forever, daemon=True)
        thread.start()

        try:
            ssl_ctx = ssl.create_default_context()
            ssl_ctx.check_hostname = False
            ssl_ctx.verify_mode = ssl.CERT_NONE

            # 1. Unauthorized request must return 401
            unauth_req = urllib.request.Request(f"{pairing['url']}/api/health")
            with self.assertRaises(urllib.error.HTTPError) as cm:
                urllib.request.urlopen(unauth_req, context=ssl_ctx, timeout=5)
            self.assertEqual(cm.exception.code, 401)

            headers = {
                "Authorization": f"Bearer {pairing['authToken']}",
                "Content-Type": "application/json",
            }

            # 2. Health endpoint
            req = urllib.request.Request(f"{pairing['url']}/api/health", headers=headers)
            with urllib.request.urlopen(req, context=ssl_ctx, timeout=5) as resp:
                health = json.loads(resp.read().decode("utf-8"))
            self.assertEqual(health["status"], "ok")

            # 3. Index endpoint extracts @Composable and data class + CMP flag
            idx_req = urllib.request.Request(
                f"{pairing['url']}/api/index",
                data=json.dumps({"project": "SampleComposeApp"}).encode("utf-8"),
                headers=headers,
                method="POST",
            )
            with urllib.request.urlopen(idx_req, context=ssl_ctx, timeout=25) as resp:
                index_data = json.loads(resp.read().decode("utf-8"))
            self.assertTrue(index_data["isComposeMultiplatform"])
            self.assertEqual(len(index_data["declaredLibraries"]), 1)
            self.assertEqual(index_data["declaredLibraries"][0]["group"], "androidx.window")
            fqcns = {s["fqcn"]: s["kind"] for s in index_data["symbols"]}
            self.assertEqual(fqcns["com.sample.ui.GreetingCard"], "COMPOSABLE")
            self.assertEqual(fqcns["com.sample.ui.GreetingUiState"], "CLASS")
            # Extracted directly from ~/.gradle/caches/modules-2/files-2.1/androidx.window/window/1.5.0/*.aar bytecode!
            self.assertEqual(fqcns["androidx.window.layout.WindowInfoTracker"], "INTERFACE")

            # 4. Build endpoint executes gradlew with --project-cache-dir, parses diagnostics, locates APK
            build_req = urllib.request.Request(
                f"{pairing['url']}/api/build",
                data=json.dumps(
                    {"project": "SampleComposeApp", "task": "assembleDebug"}
                ).encode("utf-8"),
                headers=headers,
                method="POST",
            )
            with urllib.request.urlopen(build_req, context=ssl_ctx, timeout=10) as resp:
                build_data = json.loads(resp.read().decode("utf-8"))
            self.assertTrue(build_data["success"])
            self.assertEqual(len(build_data["diagnostics"]), 1)
            self.assertEqual(build_data["diagnostics"][0]["line"], 4)
            self.assertEqual(
                build_data["apk"]["fileName"], "SampleComposeApp-debug.apk"
            )
        finally:
            httpd.shutdown()
            httpd.server_close()

    def test_shared_folder_bridge_queue_and_path_confinement(self):
        core = StudioDaemonCore(self.workspace, cache_root=self.root / "caches")
        with self.assertRaises(PermissionError):
            core.read_project_file("..", "secret.txt")

        req_dir = self.workspace / ".smallstudio-bridge" / "requests"
        req_dir.mkdir(parents=True, exist_ok=True)
        (req_dir / "req-001.json").write_text(
            json.dumps({"id": "req-001", "action": "index", "project": "SampleComposeApp"}),
            encoding="utf-8",
        )
        count = core.process_bridge_queue_once()
        self.assertEqual(count, 1)
        resp_file = self.workspace / ".smallstudio-bridge" / "responses" / "req-001.json"
        self.assertTrue(resp_file.exists())
        resp_payload = json.loads(resp_file.read_text(encoding="utf-8"))
        self.assertTrue(resp_payload["ok"])
        self.assertGreaterEqual(resp_payload["data"]["symbolCount"], 10)

    def test_physical_device_usb_wifi_and_hot_reload(self):
        adb_log = self.root / "adb_calls.log"
        fake_adb = self.root / "fake_adb"
        fake_adb.write_text(
            "#!/usr/bin/env bash\n"
            f"echo \"$*\" >> {adb_log}\n"
            "if [ \"$1\" = \"devices\" ]; then\n"
            "  echo \"List of devices attached\"\n"
            "  echo \"R5CW90ABCDE            device usb:1-1 product:husky model:Pixel_8_Pro device:husky\"\n"
            "  echo \"192.168.1.45:38541     device product:gts9 model:Galaxy_Tab_S9 device:gts9\"\n"
            "  exit 0\n"
            "fi\n"
            "if [ \"$1\" = \"pair\" ]; then\n"
            "  echo \"Successfully paired to $2 [guid=adb-test]\"\n"
            "  exit 0\n"
            "fi\n"
            "if [ \"$1\" = \"connect\" ]; then\n"
            "  echo \"connected to $2\"\n"
            "  exit 0\n"
            "fi\n"
            "exit 0\n",
            encoding="utf-8",
        )
        fake_adb.chmod(0o755)
        (self.project_dir / "app" / "build.gradle.kts").write_text(
            'android { defaultConfig { applicationId = "com.sample.ui" } }\n',
            encoding="utf-8",
        )

        httpd, core, pairing = create_https_server(
            self.workspace, self.state_dir, host="127.0.0.1", port=0
        )
        core.cache_root = self.root / "gradle_caches"
        core.adb_binary = str(fake_adb)
        thread = threading.Thread(target=httpd.serve_forever, daemon=True)
        thread.start()
        try:
            ssl_ctx = ssl.create_default_context()
            ssl_ctx.check_hostname = False
            ssl_ctx.verify_mode = ssl.CERT_NONE
            headers = {
                "Authorization": f"Bearer {pairing['authToken']}",
                "Content-Type": "application/json",
            }

            dev_req = urllib.request.Request(f"{pairing['url']}/api/devices", headers=headers)
            with urllib.request.urlopen(dev_req, context=ssl_ctx, timeout=5) as resp:
                devs = json.loads(resp.read().decode("utf-8"))["devices"]
            self.assertEqual(len(devs), 2)
            self.assertEqual(devs[0]["transport"], "USB")
            self.assertEqual(devs[0]["model"], "Pixel 8 Pro")
            self.assertEqual(devs[1]["transport"], "WIFI")

            pair_req = urllib.request.Request(
                f"{pairing['url']}/api/devices/pair",
                data=json.dumps({"hostPort": "192.168.1.45:37123", "pairingCode": "482910"}).encode("utf-8"),
                headers=headers,
                method="POST",
            )
            with urllib.request.urlopen(pair_req, context=ssl_ctx, timeout=5) as resp:
                pair_res = json.loads(resp.read().decode("utf-8"))
            self.assertTrue(pair_res["paired"])

            conn_req = urllib.request.Request(
                f"{pairing['url']}/api/devices/connect",
                data=json.dumps({"hostPort": "192.168.1.45:38541"}).encode("utf-8"),
                headers=headers,
                method="POST",
            )
            with urllib.request.urlopen(conn_req, context=ssl_ctx, timeout=5) as resp:
                conn_res = json.loads(resp.read().decode("utf-8"))
            self.assertTrue(conn_res["connected"])

            hr_req = urllib.request.Request(
                f"{pairing['url']}/api/hot-reload",
                data=json.dumps(
                    {
                        "project": "SampleComposeApp",
                        "deviceSerial": "192.168.1.45:38541",
                        "dirtyFiles": {
                            "app/src/main/java/com/sample/ui/GreetingCard.kt": "package com.sample.ui\n// HotReloadUpdated\n"
                        },
                    }
                ).encode("utf-8"),
                headers=headers,
                method="POST",
            )
            with urllib.request.urlopen(hr_req, context=ssl_ctx, timeout=10) as resp:
                hr_res = json.loads(resp.read().decode("utf-8"))
            self.assertTrue(hr_res["success"])
            self.assertEqual(hr_res["transport"], "WIFI")
            self.assertEqual(hr_res["reloadSequence"], 1)
            self.assertIsNotNone(hr_res["apk"])

            restart_req = urllib.request.Request(
                f"{pairing['url']}/api/restart-activity",
                data=json.dumps({"project": "SampleComposeApp", "deviceSerial": "192.168.1.45:38541"}).encode("utf-8"),
                headers=headers,
                method="POST",
            )
            with urllib.request.urlopen(restart_req, context=ssl_ctx, timeout=5) as resp:
                restart_res = json.loads(resp.read().decode("utf-8"))
            self.assertTrue(restart_res["success"])
            self.assertEqual(restart_res["appId"], "com.sample.ui")
            self.assertEqual(restart_res["restartedSerials"], ["192.168.1.45:38541"])

            logged = adb_log.read_text(encoding="utf-8")
            self.assertIn("--fastdeploy", logged)
            self.assertIn("am start -S -n com.sample.ui/.MainActivity", logged)
        finally:
            httpd.shutdown()
            httpd.server_close()

    def test_discover_adb_binary_skips_incompatible_x86_binary_and_picks_arm_adb(self):
        bad_adb = self.root / "bad_x86_adb"
        bad_adb.write_bytes(b"\x7fELF\x02\x01\x01\x00" + b"\x00" * 32)
        bad_adb.chmod(0o755)
        self.assertFalse(StudioDaemonCore._is_executable_adb(str(bad_adb)))

        discovered = StudioDaemonCore._discover_adb_binary()
        self.assertTrue(StudioDaemonCore._is_executable_adb(discovered))
        self.assertNotIn("Android/Sdk/platform-tools/adb", discovered)

    def test_http_loopback_mode_works_without_tls_and_accepts_local_auto_token(self):
        httpd, core, pairing = create_https_server(
            self.workspace, self.state_dir, host="127.0.0.1", port=0, use_http=True
        )
        core.cache_root = self.root / "gradle_caches"
        thread = threading.Thread(target=httpd.serve_forever, daemon=True)
        thread.start()
        try:
            self.assertTrue(pairing["url"].startswith("http://127.0.0.1:"))
            # Zero-auth request (no Authorization header, no TLS)
            with urllib.request.urlopen(f"{pairing['url']}/api/health", timeout=5) as resp:
                health = json.loads(resp.read().decode("utf-8"))
            self.assertEqual(health["status"], "ok")

            # Test /api/ai-fix with a mock local Antigravity CLI (agy) binary
            fake_agy = self.root / "fake_agy"
            fake_agy.write_text(
                "#!/bin/sh\n"
                "cat <<'EOF'\n"
                '{"result": "```kotlin\\npackage com.sample.ui\\nfun FixedScreen() {}\\n```"}\n'
                "EOF\n",
                encoding="utf-8",
            )
            fake_agy.chmod(0o755)
            core.antigravity_binary = str(fake_agy)

            ai_req = urllib.request.Request(
                f"{pairing['url']}/api/ai-fix",
                data=json.dumps(
                    {
                        "project": "SampleComposeApp",
                        "filePath": "app/src/main/java/com/sample/ui/App.kt",
                        "code": "package com.sample.ui\nimport io.broken.Foo\nfun FixedScreen() {}\n",
                        "diagnostics": [{"severity": "ERROR", "file": "App.kt", "line": 2, "column": 8, "message": "Unresolved reference 'io'."}],
                    }
                ).encode("utf-8"),
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with urllib.request.urlopen(ai_req, timeout=10) as resp:
                ai_res = json.loads(resp.read().decode("utf-8"))
            self.assertTrue(ai_res["success"])
            self.assertEqual(ai_res["provider"], "antigravity-cli")
            self.assertIn("fun FixedScreen()", ai_res["fixedCode"])

            # Test zero-reinstall CODE_INJECTION when app is already installed on device
            dex_dir = self.project_dir / "app" / "build" / "intermediates" / "dex" / "debug" / "mergeProjectDexDebug" / "0"
            dex_dir.mkdir(parents=True, exist_ok=True)
            (dex_dir / "classes.dex").write_bytes(b"dex\n039\x00" + b"\x11" * 128)
            (self.project_dir / "app" / "build.gradle.kts").write_text(
                'android { defaultConfig { applicationId = "com.sample.ui" } }\n',
                encoding="utf-8",
            )
            inject_log = self.root / "inject_adb.log"
            inject_adb = self.root / "fake_inject_adb"
            inject_adb.write_text(
                "#!/bin/sh\n"
                f"echo \"$@\" >> {inject_log}\n"
                "if [ \"$1\" = \"devices\" ]; then\n"
                "  echo \"List of devices attached\"\n"
                "  echo \"192.168.1.45:38541 device product:p11 model:Pixel_11_Pro\"\n"
                "  exit 0\n"
                "fi\n"
                "if echo \"$@\" | grep -q \"pm path com.sample.ui\"; then\n"
                "  echo \"package:/data/app/com.sample.ui/base.apk\"\n"
                "  exit 0\n"
                "fi\n"
                "exit 0\n",
                encoding="utf-8",
            )
            inject_adb.chmod(0o755)
            core.adb_binary = str(inject_adb)

            inj_req = urllib.request.Request(
                f"{pairing['url']}/api/hot-reload",
                data=json.dumps(
                    {
                        "project": "SampleComposeApp",
                        "deviceSerial": "192.168.1.45:38541",
                        "dirtyFiles": {
                            "app/src/main/java/com/sample/ui/GreetingCard.kt": "package com.sample.ui\n// InjectedOnly\n"
                        },
                    }
                ).encode("utf-8"),
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with urllib.request.urlopen(inj_req, timeout=10) as resp:
                inj_res = json.loads(resp.read().decode("utf-8"))
            self.assertTrue(inj_res["success"])
            self.assertEqual(inj_res["injectionMode"], "CODE_INJECTION")
            self.assertIsNone(inj_res["apk"])
            self.assertGreater(inj_res["injectedBytes"], 0)
            adb_cmds = inject_log.read_text(encoding="utf-8")
            self.assertIn("run-as com.sample.ui", adb_cmds)
            self.assertIn("cmd activity attach-agent com.sample.ui", adb_cmds)
            self.assertIn("libsmallstudio_swap_v7.so", adb_cmds)
            self.assertNotIn("install -r", adb_cmds)
        finally:
            httpd.shutdown()
            httpd.server_close()

    def test_github_url_parsing(self):
        owner, repo, canonical = StudioDaemonCore._parse_github_owner_repo(
            "https://github.com/jfauchon94-lgtm/test/"
        )
        self.assertEqual(owner, "jfauchon94-lgtm")
        self.assertEqual(repo, "test")
        self.assertEqual(canonical, "https://github.com/jfauchon94-lgtm/test.git")


if __name__ == "__main__":
    unittest.main()
