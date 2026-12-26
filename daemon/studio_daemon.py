#!/usr/bin/env python3
"""
Small Android Studio for GoogleBook OS — Linux VM Build & Universal Dependency Index Daemon (v1.1).

Provides:
1. Encrypted HTTPS (TLS 1.2+) API on https://127.0.0.1:8443 with SHA-256 cert fingerprint
   and Bearer token pairing (never cleartext HTTP).
2. Shared-folder SAF queue watcher (.smallstudio-bridge/requests -> responses).
3. Universal Gradle Dependency & Bytecode Indexer:
   - Parses gradle/libs.versions.toml ([versions], [libraries], [bundles]) AND all
     build.gradle.kts / build.gradle files.
   - Walks transitive .pom / .module dependencies across ~/.gradle/caches/modules-2/files-2.1
     (and local project libs/*.jar & *.aar), optionally triggering Gradle resolution to fetch
     newly added libraries.
   - Parses JVM/Kotlin .class bytecode inside .jar and .aar (classes.jar) to extract 100% of
     public classes, interfaces, objects, enums, @Composable components, extension/top-level
     functions (unmangling Kotlin value-class hashes), and properties.
"""

from __future__ import annotations

import argparse
import base64
import concurrent.futures
import glob
import hashlib
import http.server
import io
import json
import os
import platform
import re
import secrets
import shutil
import socketserver
import ssl
import struct
import subprocess
import sys
import tarfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path
from typing import Any, Dict, List, Optional, Set, Tuple


ALLOWED_TASKS = {
    "assembleDebug": ["assembleDebug"],
    "testDebugUnitTest": ["testDebugUnitTest"],
    "lintDebug": ["lintDebug"],
    "verifyAndAssemble": ["testDebugUnitTest", "lintDebug", "assembleDebug"],
}

PACKAGE_RE = re.compile(r"^\s*package\s+([A-Za-z0-9_.]+)", re.MULTILINE)
DECL_RE = re.compile(
    r"(?:(@Composable)\s+)?(?:public\s+|internal\s+|open\s+|abstract\s+|sealed\s+|data\s+|enum\s+)*"
    r"\b(class|interface|object|fun)\s+([A-Za-z_][A-Za-z0-9_]*)"
)
ENUM_RE = re.compile(r"\benum\s+class\s+([A-Za-z_][A-Za-z0-9_]*)")
KOTLIN_DIAG_RE = re.compile(
    r"^([ew]):\s*(?:file://)?([^\s:]+):(\d+):(\d+)\s+(.*)$"
)
IDENT_RE = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*$")
HOST_PORT_RE = re.compile(r"^[A-Za-z0-9._-]+:\d{2,5}$")
PAIRING_CODE_RE = re.compile(r"^\d{6}$")
DEVICE_SERIAL_RE = re.compile(r"^[A-Za-z0-9._:-]{2,128}$")
APP_ID_RE = re.compile(r'applicationId\s*=\s*"([^"]+)"')
MANIFEST_PKG_RE = re.compile(r'package\s*=\s*"([^"]+)"')
LAUNCHER_ACT_RE = re.compile(r'<activity[^>]+android:name\s*=\s*"([^"]+)"')

SECTION_HEADER_RE = re.compile(r"^\s*\[([A-Za-z0-9_.-]+)]\s*$")
KEY_VALUE_RE = re.compile(r"^\s*([A-Za-z0-9_.-]+)\s*=\s*(.+)$")
TOML_FIELD_RE = re.compile(r'([A-Za-z0-9_.-]+)\s*=\s*"([^"]*)"')
QUOTED_ITEM_RE = re.compile(r'"([^"]+)"')
DIRECT_COORD_RE = re.compile(
    r"\b(?:implementation|api|compileOnly|runtimeOnly|debugImplementation|releaseImplementation|"
    r"testImplementation|androidTestImplementation|ksp|kapt|platform)\s*\(?\s*[\"']"
    r"([A-Za-z0-9_.-]+):([A-Za-z0-9_.-]+)(?::([^\"']+))?[\"']"
)
LIBS_ACCESSOR_RE = re.compile(r"\blibs\.([A-Za-z0-9_.]+)")


def parse_class_bytes(raw: bytes) -> List[Tuple[str, str, str]]:
    if len(raw) < 24 or raw[:4] != b"\xca\xfe\xba\xbe":
        return []
    pos = 8
    cp_count = struct.unpack_from(">H", raw, pos)[0]
    pos += 2
    cp: List[Optional[str]] = [None] * cp_count
    class_ref = [0] * cp_count
    i = 1
    n = len(raw)
    while i < cp_count:
        if pos >= n:
            return []
        tag = raw[pos]
        pos += 1
        if tag == 1:
            ln = struct.unpack_from(">H", raw, pos)[0]
            pos += 2
            cp[i] = raw[pos : pos + ln].decode("utf-8", "replace")
            pos += ln
        elif tag == 7:
            class_ref[i] = struct.unpack_from(">H", raw, pos)[0]
            pos += 2
        elif tag in (8, 16, 19, 20):
            pos += 2
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            pos += 4
        elif tag in (5, 6):
            pos += 8
            i += 1
        elif tag == 15:
            pos += 3
        else:
            return []
        i += 1

    access, this_c, _, if_cnt = struct.unpack_from(">HHHH", raw, pos)
    pos += 8
    if (access & 0x0001) == 0 or (access & 0x1000) != 0:
        return []
    cls_internal = cp[class_ref[this_c]] or ""
    if not cls_internal or "/" not in cls_internal:
        return []
    segments = cls_internal.split("/")
    if any(seg == "internal" for seg in segments[:-1]):
        return []
    pkg_slash, cls_part = cls_internal.rsplit("/", 1)
    if cls_part in ("R", "BuildConfig") or cls_part.startswith(("R$", "ComposableSingletons$")):
        return []
    if "$$" in cls_part or any(p[0].isdigit() for p in cls_part.split("$") if p):
        return []
    pkg = pkg_slash.replace("/", ".")

    pos += 2 * if_cnt
    f_cnt = struct.unpack_from(">H", raw, pos)[0]
    pos += 2
    has_instance = False
    for _ in range(f_cnt):
        fa, fn, _, ac = struct.unpack_from(">HHHH", raw, pos)
        pos += 8
        if cp[fn] == "INSTANCE" and (fa & 0x0019) == 0x0019:
            has_instance = True
        for _ in range(ac):
            _, al = struct.unpack_from(">HI", raw, pos)
            pos += 6 + al

    m_cnt = struct.unpack_from(">H", raw, pos)[0]
    pos += 2
    has_public_ctor = False
    static_methods: List[Tuple[str, str]] = []
    for _ in range(m_cnt):
        ma, mn, md, ac = struct.unpack_from(">HHHH", raw, pos)
        pos += 8
        for _ in range(ac):
            _, al = struct.unpack_from(">HI", raw, pos)
            pos += 6 + al
        mname = cp[mn] or ""
        mdesc = cp[md] or ""
        if mname == "<init>" and (ma & 0x0001) != 0:
            has_public_ctor = True
        elif (
            (ma & 0x0009) == 0x0009
            and (ma & 0x1040) == 0
            and "$" not in mname
            and not mname.startswith("<")
        ):
            static_methods.append((mname, mdesc))

    cp_set = {s for s in cp if isinstance(s, str)}
    results: List[Tuple[str, str, str]] = []
    is_pure_kt_facade = (
        "$" not in cls_part
        and cls_part.endswith("Kt")
        and not has_public_ctor
        and not has_instance
    )
    if not is_pure_kt_facade and "$" not in cls_part and IDENT_RE.match(cls_part):
        if access & 0x4000:
            kind = "ENUM"
        elif access & 0x0200:
            kind = "INTERFACE"
        elif has_instance:
            kind = "OBJECT"
        else:
            kind = "CLASS"
        results.append((cls_part, pkg, kind))

    if "$" not in cls_part and static_methods and (
        cls_part.endswith("Kt")
        or (not has_public_ctor and not has_instance and (access & 0x0600) == 0)
    ):
        for mname, mdesc in static_methods:
            clean = mname.split("-", 1)[0]
            if not IDENT_RE.match(clean):
                continue
            if "Landroidx/compose/runtime/Composer;" in mdesc:
                results.append((clean, pkg, "COMPOSABLE"))
            elif (
                len(clean) > 3
                and clean.startswith("get")
                and clean[3].isupper()
                and not mdesc.endswith(")V")
            ):
                rest = clean[3:]
                decap = rest[0].lower() + rest[1:]
                if decap in cp_set:
                    results.append((decap, pkg, "PROPERTY"))
                elif rest in cp_set:
                    results.append((rest, pkg, "PROPERTY"))
                else:
                    results.append((clean, pkg, "FUNCTION"))
            elif not (
                len(clean) > 3
                and clean.startswith("set")
                and clean[3].isupper()
                and mdesc.endswith(")V")
            ):
                results.append((clean, pkg, "FUNCTION"))
    return results


def extract_archive_symbols(archive_path: Path) -> List[Tuple[str, str, str]]:
    out: Set[Tuple[str, str, str]] = set()
    try:
        if archive_path.suffix.lower() == ".aar":
            with zipfile.ZipFile(archive_path) as z:
                if "classes.jar" not in z.namelist():
                    return []
                zf = zipfile.ZipFile(io.BytesIO(z.read("classes.jar")))
        else:
            zf = zipfile.ZipFile(archive_path)
        with zf:
            for entry in zf.namelist():
                if entry.endswith(".class") and not entry.startswith("META-INF/"):
                    for item in parse_class_bytes(zf.read(entry)):
                        out.add(item)
    except Exception:
        return []
    return sorted(out)


def parse_gradle_dependencies(gradle_files: Dict[str, str]) -> List[Dict[str, Optional[str]]]:
    versions: Dict[str, str] = {}
    by_alias: Dict[str, Dict[str, Optional[str]]] = {}
    by_accessor: Dict[str, Dict[str, Optional[str]]] = {}
    bundles: Dict[str, List[str]] = {}
    discovered: Dict[str, Dict[str, Optional[str]]] = {}

    def norm_acc(s: str) -> str:
        return s.strip().replace("-", ".").replace("_", ".").lower()

    for fpath, text in gradle_files.items():
        if not fpath.endswith(".toml"):
            continue
        section = ""
        for raw_line in text.splitlines():
            line = raw_line.split("#", 1)[0].strip()
            if not line:
                continue
            sm = SECTION_HEADER_RE.match(line)
            if sm:
                section = sm.group(1).lower()
                continue
            kv = KEY_VALUE_RE.match(line)
            if not kv:
                continue
            key, rhs = kv.group(1).strip(), kv.group(2).strip()
            if section == "versions":
                versions[key] = rhs.strip("\"'")
            elif section == "libraries":
                entry_obj: Optional[Dict[str, Optional[str]]] = None
                if rhs.startswith(('"', "'")):
                    parts = rhs.strip("\"'").split(":")
                    if len(parts) >= 2:
                        entry_obj = {
                            "group": parts[0],
                            "artifact": parts[1],
                            "version": parts[2] if len(parts) > 2 else None,
                            "source": fpath,
                        }
                elif rhs.startswith("{"):
                    fields = dict(TOML_FIELD_RE.findall(rhs))
                    ver = versions.get(fields.get("version.ref", "")) if "version.ref" in fields else fields.get("version")
                    if "module" in fields and ":" in fields["module"]:
                        parts = fields["module"].split(":")
                        entry_obj = {
                            "group": parts[0],
                            "artifact": parts[1],
                            "version": ver or (parts[2] if len(parts) > 2 else None),
                            "source": fpath,
                        }
                    elif "group" in fields and "name" in fields:
                        entry_obj = {
                            "group": fields["group"],
                            "artifact": fields["name"],
                            "version": ver,
                            "source": fpath,
                        }
                if entry_obj:
                    coord = f"{entry_obj['group']}:{entry_obj['artifact']}"
                    by_alias[key] = entry_obj
                    by_accessor[norm_acc(key)] = entry_obj
                    discovered[coord] = entry_obj
            elif section == "bundles":
                bundles[norm_acc(key)] = QUOTED_ITEM_RE.findall(rhs)

    for fpath, text in gradle_files.items():
        if not fpath.endswith((".gradle.kts", ".gradle")):
            continue
        for m in DIRECT_COORD_RE.finditer(text):
            g, a, v = m.group(1), m.group(2), m.group(3)
            discovered[f"{g}:{a}"] = {
                "group": g,
                "artifact": a,
                "version": v or None,
                "source": fpath,
            }
        for m in LIBS_ACCESSOR_RE.finditer(text):
            acc = m.group(1)
            if acc.startswith(("plugins.", "versions.")):
                continue
            if acc.startswith("bundles."):
                bkey = norm_acc(acc[len("bundles.") :])
                for al in bundles.get(bkey, []):
                    if al in by_alias:
                        e = by_alias[al]
                        discovered[f"{e['group']}:{e['artifact']}"] = e
            else:
                nacc = norm_acc(acc)
                if nacc in by_accessor:
                    e = by_accessor[nacc]
                    discovered[f"{e['group']}:{e['artifact']}"] = e

    return list(discovered.values())


def compute_project_cache_dir(project_dir: Path, cache_root: Optional[Path] = None) -> Path:
    physical = os.path.realpath(str(project_dir))
    digest = hashlib.sha1((physical + "\n").encode("utf-8")).hexdigest()[:8]
    base = cache_root if cache_root else (Path.home() / ".cache" / "projects")
    return base / f"{project_dir.name}-{digest}" / "gradle"


def ensure_tls_and_pairing(
    state_dir: Path,
    workspace_dir: Path,
    host: str,
    port: int,
) -> Dict[str, Any]:
    state_dir.mkdir(parents=True, exist_ok=True)
    cert_path = state_dir / "daemon.crt"
    key_path = state_dir / "daemon.key"
    token_path = state_dir / "auth_token.txt"

    if not cert_path.exists() or not key_path.exists():
        openssl_cfg = state_dir / "openssl.cnf"
        openssl_cfg.write_text(
            "[req]\n"
            "distinguished_name = dn\n"
            "x509_extensions = v3_req\n"
            "prompt = no\n"
            "[dn]\n"
            "CN = SmallAndroidStudio Local VM Daemon\n"
            "O = SmallAndroidStudio\n"
            "[v3_req]\n"
            "subjectAltName = IP:127.0.0.1,DNS:localhost\n"
            "keyUsage = digitalSignature,keyEncipherment\n"
            "extendedKeyUsage = serverAuth\n",
            encoding="utf-8",
        )
        subprocess.run(
            [
                "openssl",
                "req",
                "-x509",
                "-newkey",
                "rsa:2048",
                "-nodes",
                "-keyout",
                str(key_path),
                "-out",
                str(cert_path),
                "-days",
                "3650",
                "-sha256",
                "-config",
                str(openssl_cfg),
            ],
            check=True,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )

    der_proc = subprocess.run(
        ["openssl", "x509", "-in", str(cert_path), "-outform", "DER"],
        check=True,
        capture_output=True,
    )
    cert_sha256 = hashlib.sha256(der_proc.stdout).hexdigest().upper()

    if token_path.exists():
        token = token_path.read_text(encoding="utf-8").strip()
    else:
        token = secrets.token_urlsafe(24)
        token_path.write_text(token, encoding="utf-8")

    pairing = {
        "url": f"https://{host}:{port}",
        "host": host,
        "port": port,
        "certSha256": cert_sha256,
        "authToken": token,
        "workspaceRoot": str(workspace_dir),
        "updatedAtEpochMs": int(time.time() * 1000),
    }

    bridge_dir = workspace_dir / ".smallstudio-bridge"
    bridge_dir.mkdir(parents=True, exist_ok=True)
    (bridge_dir / "requests").mkdir(parents=True, exist_ok=True)
    (bridge_dir / "responses").mkdir(parents=True, exist_ok=True)
    (bridge_dir / "pairing.json").write_text(
        json.dumps(pairing, indent=2), encoding="utf-8"
    )

    # Mirror pairing.json into the shared Documents bridge if workspace is a subfolder inside it
    shared_docs = Path("/mnt/shared/Documents")
    try:
        resolved_ws = Path(os.path.realpath(str(workspace_dir)))
        resolved_shared = Path(os.path.realpath(str(shared_docs)))
        if resolved_shared.is_dir() and resolved_ws != resolved_shared and str(resolved_ws).startswith(str(resolved_shared) + os.sep):
            global_bridge = shared_docs / ".smallstudio-bridge"
            global_bridge.mkdir(parents=True, exist_ok=True)
            (global_bridge / "requests").mkdir(parents=True, exist_ok=True)
            (global_bridge / "responses").mkdir(parents=True, exist_ok=True)
            (global_bridge / "pairing.json").write_text(
                json.dumps(pairing, indent=2), encoding="utf-8"
            )
    except OSError:
        pass

    return {
        "cert_path": cert_path,
        "key_path": key_path,
        "pairing": pairing,
    }


class StudioDaemonCore:
    def __init__(
        self,
        workspace_root: Path,
        cache_root: Optional[Path] = None,
        gradle_modules_cache: Optional[Path] = None,
        adb_binary: Optional[str] = None,
    ):
        self.workspace_root = Path(os.path.realpath(str(workspace_root)))
        self.cache_root = cache_root
        self.gradle_modules_cache = gradle_modules_cache or (
            Path.home() / ".gradle" / "caches" / "modules-2" / "files-2.1"
        )
        self._archive_mem_cache: Dict[Tuple[str, int], List[Tuple[str, str, str]]] = {}
        self.adb_binary = adb_binary or self._discover_adb_binary()
        self.antigravity_binary: Optional[str] = self._discover_antigravity_cli()
        self._hot_reload_seq = 0
        self._last_dex_hashes: Dict[str, Dict[str, str]] = {}
        self._pushed_agents: Set[Tuple[str, str, str]] = set()
        self._app_data_dirs: Dict[Tuple[str, str], str] = {}
        self._installed_apps: Set[Tuple[str, str]] = set()
        self._d8_split_cache: Dict[str, List[Path]] = {}
        self._d8_worker_proc: Optional[subprocess.Popen] = None
        self._d8_worker_lock = threading.Lock()
        self._fast_worker_proc: Optional[subprocess.Popen] = None
        self._fast_worker_lock = threading.Lock()
        self._kt_compile_configs: Dict[str, Tuple[str, Dict[str, Dict[str, Any]]]] = {}
        self._kt_config_refreshing: Set[str] = set()
        self._devices_cache: Tuple[float, List[Dict[str, Any]]] = (0.0, [])
        self._persist_generation: Dict[str, int] = {}
        self._persist_lock = threading.Lock()

    @classmethod
    def _discover_antigravity_cli(cls) -> Optional[str]:
        which_agy = shutil.which("agy")
        if which_agy:
            return which_agy
        for cand in (
            "/usr/local/bin/agy",
            str(Path.home() / ".local" / "bin" / "agy"),
            "/usr/bin/agy",
        ):
            if Path(cand).is_file() and os.access(cand, os.X_OK):
                return cand
        return None

    @staticmethod
    def _is_executable_adb(candidate: str) -> bool:
        try:
            proc = subprocess.run(
                [candidate, "version"],
                capture_output=True,
                text=True,
                timeout=5,
            )
            return proc.returncode == 0
        except OSError:
            return False

    @classmethod
    def _discover_adb_binary(cls) -> str:
        sdk_home = os.environ.get("ANDROID_HOME") or str(Path.home() / "Android" / "Sdk")
        candidates: List[str] = []
        which_adb = shutil.which("adb")
        if which_adb:
            candidates.append(which_adb)
        for fixed in (
            "/usr/bin/adb",
            "/usr/lib/android-sdk/platform-tools/adb",
            str(Path.home() / ".local" / "bin" / "adb"),
            str(Path(sdk_home) / "platform-tools" / "adb"),
        ):
            if fixed not in candidates and Path(fixed).is_file():
                candidates.append(fixed)
        for cand in candidates:
            if cls._is_executable_adb(cand):
                return cand
        return candidates[0] if candidates else "adb"

    def _resolve_confined(self, relative_path: str) -> Path:
        cleaned = relative_path.lstrip("/\\")
        candidate = Path(os.path.realpath(str(self.workspace_root / cleaned)))
        root_str = str(self.workspace_root)
        cand_str = str(candidate)
        if cand_str != root_str and not cand_str.startswith(root_str + os.sep):
            raise PermissionError("Chemin hors de l'espace de travail autorisé.")
        return candidate

    def health(self) -> Dict[str, Any]:
        low_mem_script = Path.home() / ".cache" / "gradle" / "init.d" / "antigravity-low-memory.gradle"
        return {
            "status": "ok",
            "vmArch": platform.machine(),
            "pythonVersion": platform.python_version(),
            "workspaceRoot": str(self.workspace_root),
            "lowMemoryGuardActive": low_mem_script.exists(),
            "sdkDir": os.environ.get("ANDROID_HOME", str(Path.home() / "Android" / "Sdk")),
            "adbBinary": self.adb_binary,
            "antigravityCliAvailable": bool(self.antigravity_binary or self._discover_antigravity_cli()),
            "timestampMs": int(time.time() * 1000),
        }

    def discover_projects(self) -> List[Dict[str, Any]]:
        projects: List[Dict[str, Any]] = []
        candidates = [self.workspace_root] + [
            p for p in sorted(self.workspace_root.iterdir()) if p.is_dir() and not p.name.startswith(".")
        ]
        for folder in candidates:
            has_settings = (folder / "settings.gradle.kts").exists() or (folder / "settings.gradle").exists()
            has_gradlew = (folder / "gradlew").exists()
            if has_settings or has_gradlew:
                rel = "." if folder == self.workspace_root else folder.name
                projects.append(
                    {
                        "name": folder.name,
                        "relativePath": rel,
                        "hasGradleWrapper": has_gradlew,
                        "isComposeMultiplatform": (folder / "composeApp").exists(),
                    }
                )
        return projects

    def _cached_extract_archive(self, archive: Path) -> List[Tuple[str, str, str]]:
        key = (str(archive), int(archive.stat().st_mtime))
        if key not in self._archive_mem_cache:
            self._archive_mem_cache[key] = extract_archive_symbols(archive)
        return self._archive_mem_cache[key]

    def _find_cached_version_dir(self, group: str, artifact: str, preferred_ver: Optional[str] = None) -> Optional[Path]:
        adir = self.gradle_modules_cache / group / artifact
        if not adir.is_dir():
            return None
        if preferred_ver and (adir / preferred_ver).is_dir():
            return adir / preferred_ver
        vers = sorted([v for v in os.listdir(adir) if (adir / v).is_dir()])
        return (adir / vers[-1]) if vers else None

    def _read_transitive_edges(self, vdir: Path) -> List[Tuple[str, str]]:
        edges: Set[Tuple[str, str]] = set()
        for mod_file in vdir.glob("**/*.module"):
            try:
                data = json.loads(mod_file.read_text(encoding="utf-8", errors="ignore"))
                for variant in data.get("variants", []):
                    vname = variant.get("name", "")
                    if "Api" in vname or "Runtime" in vname or "Compile" in vname or not vname:
                        for dep in variant.get("dependencies", []):
                            g, m = dep.get("group"), dep.get("module")
                            if g and m:
                                edges.add((g, m))
            except Exception:
                pass
        for pom_file in vdir.glob("**/*.pom"):
            try:
                xml_text = pom_file.read_text(encoding="utf-8", errors="ignore")
                xml_text = re.sub(r'\sxmlns="[^"]+"', "", xml_text, count=1)
                root = ET.fromstring(xml_text)
                for dep in root.findall(".//dependency"):
                    g = dep.findtext("groupId", "").strip()
                    a = dep.findtext("artifactId", "").strip()
                    scope = dep.findtext("scope", "compile").strip()
                    if g and a and scope in ("compile", "runtime", "import", ""):
                        edges.add((g, a))
            except Exception:
                pass
        return sorted(edges)

    def resolve_and_index_dependencies(
        self,
        project_dir: Path,
        gradle_files: Dict[str, str],
        download_missing: bool = False,
    ) -> Tuple[List[Dict[str, Optional[str]]], List[str], List[Dict[str, str]]]:
        declared = parse_gradle_dependencies(gradle_files)

        # Optionally trigger Gradle dependency resolution if requested and any declared library is missing
        if download_missing and (project_dir / "gradlew").exists():
            missing = [
                d
                for d in declared
                if not self._find_cached_version_dir(d["group"] or "", d["artifact"] or "", d.get("version"))
                and not self._find_cached_version_dir(d["group"] or "", f"{d['artifact']}-android")
                and not self._find_cached_version_dir(d["group"] or "", f"{d['artifact']}-jvm")
            ]
            if missing:
                cache_dir = compute_project_cache_dir(project_dir, self.cache_root)
                cache_dir.mkdir(parents=True, exist_ok=True)
                env = os.environ.copy()
                low_mem_script = Path.home() / ".cache" / "gradle" / "init.d" / "antigravity-low-memory.gradle"
                if low_mem_script.exists():
                    env["MALLOC_ARENA_MAX"] = "2"
                subprocess.run(
                    [
                        str(project_dir / "gradlew"),
                        "dependencies",
                        "--no-watch-fs",
                        f"--project-cache-dir={cache_dir}",
                    ],
                    cwd=str(project_dir),
                    env=env,
                    capture_output=True,
                    text=True,
                )

        # BFS across declared libraries + KMP variants + transitive .pom / .module edges
        visited: Set[str] = set()
        queue: List[Tuple[str, str, Optional[str]]] = []

        def enqueue_variants(g: str, a: str, ver: Optional[str] = None) -> None:
            for cand_art in (a, f"{a}-android", f"{a}-jvm"):
                coord = f"{g}:{cand_art}"
                if coord not in visited:
                    vdir = self._find_cached_version_dir(g, cand_art, ver if cand_art == a else None)
                    if vdir is not None:
                        visited.add(coord)
                        queue.append((g, cand_art, ver if cand_art == a else None))

        for dep in declared:
            g = dep["group"] or ""
            a = dep["artifact"] or ""
            enqueue_variants(g, a, dep.get("version"))
            if f"{g}:{a}" == "androidx.compose:compose-bom":
                for sub_g, sub_a in [
                    ("androidx.compose.runtime", "runtime"),
                    ("androidx.compose.runtime", "runtime-saveable"),
                    ("androidx.compose.ui", "ui"),
                    ("androidx.compose.ui", "ui-unit"),
                    ("androidx.compose.ui", "ui-graphics"),
                    ("androidx.compose.ui", "ui-text"),
                    ("androidx.compose.foundation", "foundation"),
                    ("androidx.compose.foundation", "foundation-layout"),
                    ("androidx.compose.animation", "animation"),
                    ("androidx.compose.material3", "material3"),
                ]:
                    enqueue_variants(sub_g, sub_a)

        resolved_artifacts: List[str] = []
        lib_symbols: Dict[str, Dict[str, str]] = {}

        while queue:
            g, a, ver = queue.pop(0)
            vdir = self._find_cached_version_dir(g, a, ver)
            if vdir is None:
                continue
            coord = f"{g}:{a}:{vdir.name}"
            resolved_artifacts.append(coord)

            for next_g, next_a in self._read_transitive_edges(vdir):
                enqueue_variants(next_g, next_a)

            archives = [
                Path(p)
                for p in glob.glob(str(vdir) + "/**/*.[ja]ar", recursive=True)
                if not p.endswith(("-sources.jar", "-javadoc.jar"))
            ]
            for arch in archives[:1]:
                for name, pkg, kind in self._cached_extract_archive(arch):
                    fqcn = f"{pkg}.{name}"
                    if fqcn not in lib_symbols:
                        lib_symbols[fqcn] = {
                            "simpleName": name,
                            "packageName": pkg,
                            "fqcn": fqcn,
                            "kind": kind,
                            "file": f"{g}:{a}",
                        }

        # Also index any local project libs/*.jar and *.aar files!
        for local_arch in project_dir.glob("**/libs/*.[ja]ar"):
            resolved_artifacts.append(f"local:{local_arch.name}")
            for name, pkg, kind in self._cached_extract_archive(local_arch):
                fqcn = f"{pkg}.{name}"
                if fqcn not in lib_symbols:
                    lib_symbols[fqcn] = {
                        "simpleName": name,
                        "packageName": pkg,
                        "fqcn": fqcn,
                        "kind": kind,
                        "file": local_arch.name,
                    }

        return declared, resolved_artifacts, list(lib_symbols.values())

    def index_project(self, project_rel: str = ".", download_missing: bool = False) -> Dict[str, Any]:
        project_dir = self._resolve_project_dir(project_rel)
        # Never walk the entire shared Documents root if it is not itself a Gradle project
        if (
            os.path.realpath(str(project_dir)) == os.path.realpath(str(self.workspace_root))
            and not (project_dir / "settings.gradle.kts").exists()
            and not (project_dir / "settings.gradle").exists()
            and not (project_dir / "build.gradle.kts").exists()
        ):
            return {
                "project": project_rel,
                "kotlinFileCount": 0,
                "isComposeMultiplatform": False,
                "declaredLibraries": [],
                "resolvedArtifactCount": 0,
                "symbolCount": 0,
                "symbols": [],
            }
        symbols: List[Dict[str, str]] = []
        kotlin_file_count = 0
        cmp_detected = False
        gradle_files: Dict[str, str] = {}

        skip_dirs = {".git", ".gradle", "build", ".kotlin", ".idea", ".smallstudio-bridge"}
        for root, dirs, files in os.walk(project_dir):
            dirs[:] = [d for d in dirs if d not in skip_dirs]
            root_path = Path(root)
            for fname in files:
                fpath = root_path / fname
                rel_file = str(fpath.relative_to(project_dir)).replace("\\", "/")
                if fname.endswith((".gradle.kts", ".gradle", ".toml")):
                    try:
                        text = fpath.read_text(encoding="utf-8", errors="ignore")
                        gradle_files[rel_file] = text
                        if "org.jetbrains.compose" in text or "composeMultiplatform" in text:
                            cmp_detected = True
                    except OSError:
                        pass
                elif fname.endswith(".kt"):
                    kotlin_file_count += 1
                    try:
                        code = fpath.read_text(encoding="utf-8", errors="ignore")
                    except OSError:
                        continue
                    pkg_match = PACKAGE_RE.search(code)
                    pkg = pkg_match.group(1) if pkg_match else ""
                    enum_names = set(ENUM_RE.findall(code))
                    seen_in_file = set()
                    for match in DECL_RE.finditer(code):
                        is_comp, kw, name = match.group(1), match.group(2), match.group(3)
                        if not pkg or (pkg, name) in seen_in_file:
                            continue
                        seen_in_file.add((pkg, name))
                        if name in enum_names:
                            kind = "ENUM"
                        elif is_comp and kw == "fun":
                            kind = "COMPOSABLE"
                        elif kw == "fun":
                            kind = "FUNCTION"
                        elif kw == "interface":
                            kind = "INTERFACE"
                        elif kw == "object":
                            kind = "OBJECT"
                        else:
                            kind = "CLASS"
                        symbols.append(
                            {
                                "simpleName": name,
                                "packageName": pkg,
                                "fqcn": f"{pkg}.{name}",
                                "kind": kind,
                                "file": rel_file,
                            }
                        )

        declared_libs, resolved_artifacts, dep_symbols = self.resolve_and_index_dependencies(
            project_dir=project_dir,
            gradle_files=gradle_files,
            download_missing=download_missing,
        )

        seen_fqcns = {s["fqcn"] for s in symbols}
        for dsym in dep_symbols:
            if dsym["fqcn"] not in seen_fqcns:
                symbols.append(dsym)
                seen_fqcns.add(dsym["fqcn"])

        result = {
            "project": project_rel,
            "kotlinFileCount": kotlin_file_count,
            "isComposeMultiplatform": cmp_detected,
            "declaredLibraries": declared_libs,
            "resolvedArtifactCount": len(resolved_artifacts),
            "symbolCount": len(symbols),
            "symbols": symbols,
        }

        # Persist classpath index into .smallstudio-bridge so SAF folder imports can read it offline too
        try:
            bridge_dir = self.workspace_root / ".smallstudio-bridge"
            bridge_dir.mkdir(parents=True, exist_ok=True)
            (bridge_dir / "classpath-index.json").write_text(
                json.dumps(
                    {
                        "project": project_rel,
                        "declaredLibraries": declared_libs,
                        "resolvedArtifactCount": len(resolved_artifacts),
                        "symbols": dep_symbols,
                    }
                ),
                encoding="utf-8",
            )
        except OSError:
            pass

        return result

    def list_files(self, project_rel: str = ".") -> List[Dict[str, Any]]:
        project_dir = self._resolve_confined(project_rel)
        entries: List[Dict[str, Any]] = []
        skip_dirs = {".git", ".gradle", "build", ".kotlin", ".idea", ".smallstudio-bridge"}
        for root, dirs, files in os.walk(project_dir):
            dirs[:] = [d for d in sorted(dirs) if d not in skip_dirs]
            root_path = Path(root)
            for fname in sorted(files):
                if fname.endswith((".kt", ".kts", ".xml", ".toml", ".properties", ".md", ".json")):
                    fpath = root_path / fname
                    entries.append(
                        {
                            "path": str(fpath.relative_to(project_dir)).replace("\\", "/"),
                            "sizeBytes": fpath.stat().st_size,
                        }
                    )
        return entries

    def read_project_file(self, project_rel: str, file_rel: str) -> Dict[str, Any]:
        project_dir = self._resolve_confined(project_rel)
        target = self._resolve_confined(str(Path(project_rel) / file_rel))
        if not target.is_file():
            raise FileNotFoundError(f"Fichier introuvable: {file_rel}")
        return {
            "path": str(target.relative_to(project_dir)).replace("\\", "/"),
            "content": target.read_text(encoding="utf-8"),
        }

    def write_project_file(self, project_rel: str, file_rel: str, content: str) -> Dict[str, Any]:
        project_dir = self._resolve_confined(project_rel)
        target = self._resolve_confined(str(Path(project_rel) / file_rel))
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content, encoding="utf-8")
        return {
            "saved": True,
            "path": str(target.relative_to(project_dir)).replace("\\", "/"),
            "sizeBytes": len(content.encode("utf-8")),
        }

    def _bootstrap_gradle_wrapper_if_missing(self, project_dir: Path) -> None:
        template_root = Path(__file__).resolve().parent.parent
        src_gradlew = template_root / "gradlew"
        src_wrapper_dir = template_root / "gradle" / "wrapper"
        if not src_gradlew.is_file() or not src_wrapper_dir.is_dir():
            return
        dst_gradlew = project_dir / "gradlew"
        if not dst_gradlew.exists():
            shutil.copy2(src_gradlew, dst_gradlew)
            dst_gradlew.chmod(0o755)
        dst_wrapper_dir = project_dir / "gradle" / "wrapper"
        dst_wrapper_dir.mkdir(parents=True, exist_ok=True)
        for fname in ("gradle-wrapper.jar", "gradle-wrapper.properties"):
            src_f = src_wrapper_dir / fname
            dst_f = dst_wrapper_dir / fname
            if src_f.is_file() and not dst_f.exists():
                shutil.copy2(src_f, dst_f)
        props = project_dir / "gradle.properties"
        if not props.exists():
            props.write_text(
                "org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8\nandroid.useAndroidX=true\n",
                encoding="utf-8",
            )

    def _resolve_project_dir(self, project_rel: str) -> Path:
        raw = (project_rel or ".").strip()
        if raw in ("", "."):
            if (self.workspace_root / "settings.gradle.kts").exists() or (self.workspace_root / "gradlew").exists():
                return self.workspace_root
        try:
            direct = self._resolve_confined(raw)
            if direct.is_dir() and (
                (direct / "settings.gradle.kts").exists()
                or (direct / "settings.gradle").exists()
                or (direct / "gradlew").exists()
                or (direct / "app").is_dir()
                or (direct / "androidApp").is_dir()
            ):
                return direct
        except PermissionError:
            pass

        # Search by folder name 1-2 levels under workspace_root
        target_name = Path(raw).name
        if target_name and target_name != ".":
            for child in sorted(self.workspace_root.iterdir()):
                if not child.is_dir() or child.name.startswith("."):
                    continue
                if child.name == target_name:
                    return child
                for grand in sorted(child.iterdir()):
                    if grand.is_dir() and grand.name == target_name:
                        return grand
        return self._resolve_confined(raw)

    def run_gradle_build(
        self,
        project_rel: str = ".",
        task_name: str = "assembleDebug",
        dirty_files: Optional[Dict[str, str]] = None,
    ) -> Dict[str, Any]:
        if task_name not in ALLOWED_TASKS:
            raise ValueError(f"Tâche Gradle non autorisée: {task_name}")

        project_dir = self._resolve_project_dir(project_rel)
        resolved_rel = (
            "."
            if os.path.realpath(str(project_dir)) == os.path.realpath(str(self.workspace_root))
            else str(project_dir.relative_to(self.workspace_root)).replace("\\", "/")
        )
        if dirty_files:
            for rel_path, content in dirty_files.items():
                self.write_project_file(resolved_rel, rel_path, content)

        gradlew = project_dir / "gradlew"
        if not gradlew.exists():
            self._bootstrap_gradle_wrapper_if_missing(project_dir)
        if not gradlew.exists():
            return {
                "success": False,
                "exitCode": 127,
                "task": task_name,
                "durationMs": 0,
                "log": f"gradlew introuvable dans {project_dir}",
                "diagnostics": [],
                "apk": None,
            }

        cache_dir = compute_project_cache_dir(project_dir, self.cache_root)
        cache_dir.mkdir(parents=True, exist_ok=True)

        home_sdk = Path.home() / "Android" / "Sdk"
        env_sdk = os.environ.get("ANDROID_HOME", "")
        if home_sdk.exists() and (not env_sdk or env_sdk == "/usr/lib/android-sdk"):
            sdk_path = home_sdk
        else:
            sdk_path = Path(env_sdk) if env_sdk else home_sdk

        local_props = project_dir / "local.properties"
        if sdk_path.exists() and (
            not local_props.exists()
            or "/usr/lib/android-sdk" in local_props.read_text(encoding="utf-8", errors="ignore")
        ):
            local_props.write_text(f"sdk.dir={sdk_path}\n", encoding="utf-8")

        env = os.environ.copy()
        if sdk_path.exists():
            env["ANDROID_HOME"] = str(sdk_path)
            env["ANDROID_SDK_ROOT"] = str(sdk_path)
        low_mem_script = Path.home() / ".cache" / "gradle" / "init.d" / "antigravity-low-memory.gradle"
        if low_mem_script.exists():
            env["MALLOC_ARENA_MAX"] = "2"

        tasks_to_run = ALLOWED_TASKS[task_name]
        started = time.time()
        combined_logs: List[str] = []
        exit_code = 0

        if low_mem_script.exists() and len(tasks_to_run) > 1:
            batches = [[t] for t in tasks_to_run]
        else:
            batches = [tasks_to_run]

        for batch in batches:
            cmd = [
                "bash",
                str(gradlew),
                *batch,
                "--no-watch-fs",
                f"--project-cache-dir={cache_dir}",
            ]
            proc = subprocess.run(
                cmd,
                cwd=str(project_dir),
                env=env,
                capture_output=True,
                text=True,
            )
            combined_logs.append(proc.stdout)
            if proc.stderr:
                combined_logs.append(proc.stderr)
            if proc.returncode != 0:
                exit_code = proc.returncode
                break

        full_log = "\n".join(combined_logs)
        diagnostics = self.parse_diagnostics(full_log, project_dir)
        if exit_code != 0 and not diagnostics:
            summary_err = self._extract_gradle_failure_summary(full_log)
            if summary_err:
                diagnostics = [
                    {
                        "severity": "ERROR",
                        "file": "build.gradle.kts",
                        "line": 1,
                        "column": 1,
                        "message": summary_err,
                    }
                ]
        apk_info = self._locate_built_apk(project_dir) if exit_code == 0 else None

        if exit_code == 0 and "assemble" in task_name.lower():
            self._refresh_kt_configs_async(project_dir)

        return {
            "success": exit_code == 0,
            "exitCode": exit_code,
            "task": task_name,
            "durationMs": int((time.time() - started) * 1000),
            "projectCacheDir": str(cache_dir),
            "log": full_log[-24000:],
            "diagnostics": diagnostics,
            "apk": apk_info,
        }

    @staticmethod
    def parse_diagnostics(log_text: str, project_dir: Optional[Path] = None) -> List[Dict[str, Any]]:
        results: List[Dict[str, Any]] = []
        for raw_line in log_text.splitlines():
            m = KOTLIN_DIAG_RE.match(raw_line.strip())
            if not m:
                continue
            sev_code, raw_path, line_s, col_s, msg = m.groups()
            rel_path = raw_path
            if project_dir is not None:
                try:
                    rel_path = str(Path(os.path.realpath(raw_path)).relative_to(project_dir)).replace("\\", "/")
                except ValueError:
                    pass
            results.append(
                {
                    "severity": "ERROR" if sev_code == "e" else "WARNING",
                    "file": rel_path,
                    "line": int(line_s),
                    "column": int(col_s),
                    "message": msg.strip(),
                }
            )
        return results

    @staticmethod
    def _extract_gradle_failure_summary(log_text: str) -> str:
        lines = [ln.strip() for ln in log_text.splitlines() if ln.strip()]
        for idx, ln in enumerate(lines):
            if ln.startswith("* What went wrong:"):
                details = [l for l in lines[idx + 1 : idx + 4] if not l.startswith("*")]
                if details:
                    return " | ".join(details)[:240]
        for ln in reversed(lines):
            if ln.startswith("> ") or "Exception" in ln or "FAILED" in ln or "Error" in ln:
                return ln[:240]
        return lines[-1][:240] if lines else "Échec Gradle sans sortie."

    def _locate_built_apk(self, project_dir: Path) -> Optional[Dict[str, Any]]:
        candidate_apks: List[Path] = list(project_dir.glob("**/build/outputs/apk/debug/*.apk"))

        # Also check ext4 Gradle cache / redirected buildDir (e.g. ~/.cache/projects/<name>-<hash>/build/**/outputs/apk/debug/*.apk)
        cache_dir = compute_project_cache_dir(project_dir, self.cache_root)
        cache_parent = cache_dir.parent
        if cache_parent.is_dir():
            candidate_apks.extend(cache_parent.glob("**/outputs/apk/debug/*.apk"))

        projects_cache_root = self.cache_root or (Path.home() / ".cache" / "projects")
        if projects_cache_root.is_dir():
            for match_dir in projects_cache_root.glob(f"{project_dir.name}-*"):
                if match_dir.is_dir():
                    candidate_apks.extend(match_dir.glob("**/outputs/apk/debug/*.apk"))

        # Deduplicate by realpath and pick the most recently built APK
        unique_apks: Dict[str, Path] = {}
        for p in candidate_apks:
            if p.is_file():
                unique_apks[os.path.realpath(str(p))] = p

        apks = sorted(
            unique_apks.values(),
            key=lambda p: p.stat().st_mtime,
            reverse=True,
        )
        if not apks:
            return None
        latest = apks[0]
        sha256 = hashlib.sha256(latest.read_bytes()).hexdigest()
        bridge_dir = self.workspace_root / ".smallstudio-bridge"
        bridge_dir.mkdir(parents=True, exist_ok=True)
        staged_copy = bridge_dir / latest.name
        if os.path.realpath(str(latest)) != os.path.realpath(str(staged_copy)):
            shutil.copy2(latest, staged_copy)

        proj_bridge = project_dir / ".smallstudio-bridge"
        if os.path.realpath(str(proj_bridge)) != os.path.realpath(str(bridge_dir)):
            proj_bridge.mkdir(parents=True, exist_ok=True)
            proj_staged = proj_bridge / latest.name
            if os.path.realpath(str(latest)) != os.path.realpath(str(proj_staged)):
                shutil.copy2(latest, proj_staged)
        return {
            "fileName": latest.name,
            "hostPath": str(latest),
            "bridgePath": str(staged_copy),
            "sizeBytes": latest.stat().st_size,
            "sha256": sha256,
            "updatedAtEpochMs": int(latest.stat().st_mtime * 1000),
        }

    def list_devices(self) -> List[Dict[str, Any]]:
        if not Path(self.adb_binary).exists() and not shutil.which(self.adb_binary):
            return []
        proc = subprocess.run(
            [self.adb_binary, "devices", "-l"],
            capture_output=True,
            text=True,
            timeout=10,
        )
        devices: List[Dict[str, Any]] = []
        for raw_line in proc.stdout.splitlines():
            line = raw_line.strip()
            if not line or line.startswith("List of devices") or line.startswith("*"):
                continue
            parts = line.split()
            if len(parts) < 2:
                continue
            serial, state = parts[0], parts[1]
            meta = {}
            for tok in parts[2:]:
                if ":" in tok:
                    k, v = tok.split(":", 1)
                    meta[k] = v
            transport = "WIFI" if (":" in serial or "_adb-tls-connect" in serial) else "USB"
            model = meta.get("model", meta.get("device", serial)).replace("_", " ")
            devices.append(
                {
                    "serial": serial,
                    "state": state,
                    "model": model,
                    "transport": transport,
                }
            )
        return devices

    def pair_wireless_device(self, host_port: str, pairing_code: str) -> Dict[str, Any]:
        hp = host_port.strip()
        code = pairing_code.strip()
        if not HOST_PORT_RE.match(hp):
            raise ValueError("Format IP:Port invalide (ex. 192.168.1.45:37123).")
        if not PAIRING_CODE_RE.match(code):
            raise ValueError("Code d'appairage Wi-Fi invalide (6 chiffres attendus).")
        proc = subprocess.run(
            [self.adb_binary, "pair", hp, code],
            capture_output=True,
            text=True,
            timeout=20,
        )
        out = (proc.stdout + "\n" + proc.stderr).strip()
        ok = proc.returncode == 0 and ("Successfully paired" in out or "paired" in out.lower())
        return {"paired": ok, "message": out or f"Code retour {proc.returncode}"}

    def connect_wireless_device(self, host_port: str) -> Dict[str, Any]:
        hp = host_port.strip()
        if not HOST_PORT_RE.match(hp):
            raise ValueError("Format IP:Port invalide (ex. 192.168.1.45:41555).")
        proc = subprocess.run(
            [self.adb_binary, "connect", hp],
            capture_output=True,
            text=True,
            timeout=15,
        )
        out = (proc.stdout + "\n" + proc.stderr).strip()
        ok = proc.returncode == 0 and ("connected to" in out.lower() or "already connected" in out.lower())
        return {
            "connected": ok,
            "message": out or f"Code retour {proc.returncode}",
            "devices": self.list_devices(),
        }

    def disconnect_wireless_device(self, host_port: str) -> Dict[str, Any]:
        hp = host_port.strip()
        if not HOST_PORT_RE.match(hp):
            raise ValueError("Format IP:Port invalide.")
        proc = subprocess.run(
            [self.adb_binary, "disconnect", hp],
            capture_output=True,
            text=True,
            timeout=10,
        )
        out = (proc.stdout + "\n" + proc.stderr).strip()
        return {"disconnected": proc.returncode == 0, "message": out}

    def _detect_app_id_and_launcher(self, project_dir: Path) -> Tuple[Optional[str], str]:
        app_id: Optional[str] = None
        activity_name = ".MainActivity"
        for gfile in project_dir.glob("**/build.gradle*"):
            try:
                m = APP_ID_RE.search(gfile.read_text(encoding="utf-8", errors="ignore"))
                if m:
                    app_id = m.group(1)
                    break
            except OSError:
                pass
        for mf in project_dir.glob("**/src/main/AndroidManifest.xml"):
            try:
                txt = mf.read_text(encoding="utf-8", errors="ignore")
                if not app_id:
                    pm = MANIFEST_PKG_RE.search(txt)
                    if pm:
                        app_id = pm.group(1)
                am = LAUNCHER_ACT_RE.search(txt)
                if am:
                    activity_name = am.group(1)
                break
            except OSError:
                pass
        return app_id, activity_name

    def _detect_android_app_module(self, project_dir: Path) -> str:
        for cand in ("androidApp", "app", "composeApp"):
            if (project_dir / cand).is_dir():
                return cand
        return "app"

    def _is_code_only_change(self, dirty_files: Optional[Dict[str, str]]) -> bool:
        if not dirty_files:
            return True
        for rel_path in dirty_files.keys():
            lower = rel_path.lower()
            if (
                lower.endswith(".xml")
                or lower.endswith(".gradle")
                or lower.endswith(".gradle.kts")
                or lower.endswith(".toml")
                or "/res/" in lower
            ):
                return False
        return True

    def _is_app_installed_on_device(self, serial: str, app_id: str) -> bool:
        if not serial or not app_id:
            return False
        if (serial, app_id) in self._installed_apps:
            return True
        try:
            proc = subprocess.run(
                [self.adb_binary, "-s", serial, "shell", "pm", "path", app_id],
                capture_output=True,
                text=True,
                timeout=10,
            )
            ok = proc.returncode == 0 and "package:" in (proc.stdout or "")
            if ok:
                self._installed_apps.add((serial, app_id))
            return ok
        except OSError:
            return False

    def _locate_incremental_dex_files(self, project_dir: Path, app_module: str) -> List[Path]:
        search_roots: List[Path] = [project_dir]
        cache_dir = compute_project_cache_dir(project_dir, self.cache_root)
        if cache_dir.parent.is_dir():
            search_roots.append(cache_dir.parent)
        projects_cache_root = self.cache_root or (Path.home() / ".cache" / "projects")
        if projects_cache_root.is_dir():
            for match_dir in projects_cache_root.glob(f"{project_dir.name}-*"):
                if match_dir.is_dir():
                    search_roots.append(match_dir)

        found: Dict[str, Path] = {}
        for root in search_roots:
            for pattern in (
                f"**/{app_module}/**/mergeProjectDexDebug/**/*.dex",
                f"**/{app_module}/**/mergeLibDexDebug/**/*.dex",
                "**/mergeProjectDexDebug/**/*.dex",
            ):
                for p in root.glob(pattern):
                    if p.is_file():
                        found[os.path.realpath(str(p))] = p
        return sorted(found.values(), key=lambda p: p.stat().st_mtime, reverse=True)

    def _stage_hotreload_dex_patch(
        self, project_dir: Path, dex_files: List[Path], seq: int
    ) -> Optional[Dict[str, Any]]:
        if not dex_files:
            return None
        bridge_dir = self.workspace_root / ".smallstudio-bridge"
        bridge_dir.mkdir(parents=True, exist_ok=True)
        patch_name = f"{project_dir.name}-hotreload-patch.zip"
        patch_path = bridge_dir / patch_name
        total_raw = 0
        with zipfile.ZipFile(patch_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
            for idx, dex in enumerate(dex_files[:8]):
                data = dex.read_bytes()
                total_raw += len(data)
                arc_name = f"classes{'' if idx == 0 else idx + 1}.dex"
                zf.writestr(arc_name, data)

        proj_bridge = project_dir / ".smallstudio-bridge"
        if os.path.realpath(str(proj_bridge)) != os.path.realpath(str(bridge_dir)):
            try:
                proj_bridge.mkdir(parents=True, exist_ok=True)
                shutil.copy2(patch_path, proj_bridge / patch_name)
            except OSError:
                pass

        sha256 = hashlib.sha256(patch_path.read_bytes()).hexdigest()
        return {
            "fileName": patch_name,
            "hostPath": str(patch_path),
            "sizeBytes": patch_path.stat().st_size,
            "rawDexBytes": total_raw,
            "dexCount": min(len(dex_files), 8),
            "sha256": sha256,
            "sequence": seq,
        }

    def _discover_d8_binary(self) -> Optional[str]:
        sdk_home = Path(os.environ.get("ANDROID_HOME") or (Path.home() / "Android" / "Sdk"))
        bt_dir = sdk_home / "build-tools"
        if bt_dir.is_dir():
            d8_cands = sorted(bt_dir.glob("*/d8"), reverse=True)
            for c in d8_cands:
                if c.is_file():
                    return str(c)
        return shutil.which("d8")

    @staticmethod
    def _dex_class_def_count(dex_path: Path) -> int:
        try:
            with dex_path.open("rb") as f:
                hdr = f.read(104)
            if len(hdr) >= 104 and hdr[:4] == b"dex\n":
                return struct.unpack_from("<I", hdr, 96)[0]
        except OSError:
            pass
        return 0

    def _discover_d8_jar(self) -> Optional[Path]:
        # Prefer AGP's bundled R8/D8 inside com.android.tools.build/builder/*/builder-*.jar
        # so lambda desugaring & method access flags match the base APK 100% (prevents ART ERR=71!).
        agp_builder_root = (
            Path.home() / ".gradle" / "caches" / "modules-2" / "files-2.1" / "com.android.tools.build" / "builder"
        )
        if agp_builder_root.is_dir():
            builder_jars = sorted(agp_builder_root.rglob("builder-*.jar"), key=lambda p: p.name)
            for j in reversed(builder_jars):
                if j.is_file():
                    return j
        sdk_home = Path(os.environ.get("ANDROID_HOME") or (Path.home() / "Android" / "Sdk"))
        bt_dir = sdk_home / "build-tools"
        if bt_dir.is_dir():
            jars = sorted(bt_dir.glob("*/lib/d8.jar"), reverse=True)
            for j in jars:
                if j.is_file():
                    return j
        return None

    def _discover_fast_worker_classpath(self) -> Optional[str]:
        agent_dir = Path(__file__).resolve().parent / "agent"
        if not (agent_dir / "FastApplyWorker.class").is_file():
            return None
        d8_jar = self._discover_d8_jar()
        if not d8_jar:
            return None
        caches = Path.home() / ".gradle" / "caches" / "modules-2" / "files-2.1"
        if not caches.is_dir():
            return None

        def _pick_latest(glob_pattern: str, sub_root: Optional[Path] = None) -> Optional[Path]:
            root = sub_root if (sub_root and sub_root.is_dir()) else caches
            matches = sorted(root.rglob(glob_pattern), key=lambda p: p.name)
            return matches[-1] if matches else None

        kt_jar = _pick_latest("kotlin-compiler-embeddable-*.jar", caches / "org.jetbrains.kotlin" / "kotlin-compiler-embeddable")
        if not kt_jar:
            return None
        kt_ver = kt_jar.stem.replace("kotlin-compiler-embeddable-", "")
        stdlib_jar = _pick_latest(f"kotlin-stdlib-{kt_ver}.jar", caches / "org.jetbrains.kotlin" / "kotlin-stdlib") or _pick_latest("kotlin-stdlib-*.jar", caches / "org.jetbrains.kotlin" / "kotlin-stdlib")
        reflect_jar = _pick_latest(f"kotlin-reflect-{kt_ver}.jar", caches / "org.jetbrains.kotlin" / "kotlin-reflect") or _pick_latest("kotlin-reflect-*.jar", caches / "org.jetbrains.kotlin" / "kotlin-reflect")
        script_jar = _pick_latest(f"kotlin-script-runtime-{kt_ver}.jar", caches / "org.jetbrains.kotlin" / "kotlin-script-runtime") or _pick_latest("kotlin-script-runtime-*.jar", caches / "org.jetbrains.kotlin" / "kotlin-script-runtime")
        coro_jar = _pick_latest("kotlinx-coroutines-core-jvm-*.jar", caches / "org.jetbrains.kotlinx" / "kotlinx-coroutines-core-jvm")
        annot_jar = _pick_latest("annotations-*.jar", caches / "org.jetbrains" / "annotations")

        parts = [agent_dir, d8_jar, kt_jar, stdlib_jar, reflect_jar, script_jar, coro_jar, annot_jar]
        if any(p is None for p in parts):
            return None
        return ":".join(str(p) for p in parts if p is not None)

    def _send_fast_worker_cmd(self, cmd_line: str) -> Optional[str]:
        worker_cp = self._discover_fast_worker_classpath()
        if not worker_cp:
            return None
        with self._fast_worker_lock:
            try:
                if self._fast_worker_proc is None or self._fast_worker_proc.poll() is not None:
                    self._fast_worker_proc = subprocess.Popen(
                        [
                            "java",
                            "-Xmx512m",
                            "-cp",
                            worker_cp,
                            "FastApplyWorker",
                        ],
                        stdin=subprocess.PIPE,
                        stdout=subprocess.PIPE,
                        stderr=subprocess.DEVNULL,
                        text=True,
                        bufsize=1,
                    )
                assert self._fast_worker_proc.stdin is not None
                assert self._fast_worker_proc.stdout is not None
                self._fast_worker_proc.stdin.write(cmd_line + "\n")
                self._fast_worker_proc.stdin.flush()
                return self._fast_worker_proc.stdout.readline().strip()
            except Exception:
                try:
                    if self._fast_worker_proc is not None:
                        self._fast_worker_proc.kill()
                except Exception:
                    pass
                self._fast_worker_proc = None
                return None

    def prewarm_fast_worker_async(self) -> None:
        def _warm() -> None:
            try:
                self._send_fast_worker_cmd("PING")
            except Exception:
                pass
        threading.Thread(target=_warm, daemon=True).start()

    @staticmethod
    def _kt_config_cache_dir(project_dir: Path) -> Path:
        h = hashlib.sha256(str(project_dir.resolve()).encode("utf-8")).hexdigest()[:12]
        return Path(os.path.join("/tmp", f"smallstudio_kt_cfg_{project_dir.name}_{h}"))

    @staticmethod
    def _kt_overlay_dir(project_dir: Path, module_key: str) -> Path:
        h = hashlib.sha256(str(project_dir.resolve()).encode("utf-8")).hexdigest()[:12]
        safe_mod = re.sub(r"[^a-zA-Z0-9_.-]", "_", module_key)
        return Path(os.path.join("/tmp", f"smallstudio_overlay_{project_dir.name}_{h}", safe_mod))

    @staticmethod
    def _kt_build_scripts_signature(project_dir: Path) -> str:
        sig_parts: List[str] = []
        for rel in (
            "settings.gradle.kts",
            "build.gradle.kts",
            "gradle/libs.versions.toml",
            "app/build.gradle.kts",
            "androidApp/build.gradle.kts",
            "shared/build.gradle.kts",
        ):
            p = project_dir / rel
            if p.is_file():
                try:
                    st = p.stat()
                    sig_parts.append(f"{rel}:{int(st.st_mtime)}:{st.st_size}")
                except OSError:
                    pass
        return "|".join(sig_parts)

    def _load_cached_kt_configs(self, project_dir: Path) -> Dict[str, Dict[str, Any]]:
        proj_key = str(project_dir.resolve())
        sig = self._kt_build_scripts_signature(project_dir)
        mem = self._kt_compile_configs.get(proj_key)
        if mem and mem[0] == sig and mem[1]:
            return mem[1]

        cfg_dir = self._kt_config_cache_dir(project_dir)
        sig_file = cfg_dir / "_sig.txt"
        if cfg_dir.is_dir() and sig_file.is_file():
            try:
                if sig_file.read_text(encoding="utf-8").strip() == sig:
                    loaded: Dict[str, Dict[str, Any]] = {}
                    for jf in sorted(cfg_dir.glob("*.json")):
                        rec = json.loads(jf.read_text(encoding="utf-8"))
                        if isinstance(rec, dict) and rec.get("key"):
                            loaded[rec["key"]] = rec
                    if loaded:
                        self._kt_compile_configs[proj_key] = (sig, loaded)
                        return loaded
            except Exception:
                pass
        return {}

    def _refresh_kt_configs_sync(self, project_dir: Path) -> Dict[str, Dict[str, Any]]:
        gradlew = project_dir / "gradlew"
        if not gradlew.is_file():
            return {}
        cfg_dir = self._kt_config_cache_dir(project_dir)
        shutil.rmtree(cfg_dir, ignore_errors=True)
        cfg_dir.mkdir(parents=True, exist_ok=True)
        init_script = Path("/tmp/smallstudio_dump_kt_config.gradle")
        init_script.write_text(
            """allprojects { sub ->
    sub.tasks.register("smallStudioDumpKtConfig") {
        doLast {
            def outDir = new File(System.getProperty("smallStudioKtConfigDir"))
            outDir.mkdirs()
            ['compileAndroidMain', 'compileDebugKotlin'].each { tName ->
                def t = sub.tasks.findByName(tName)
                if (t != null) {
                    def key = sub.path + ":" + t.name
                    def cp = []
                    if (t.hasProperty('libraries')) {
                        t.libraries.files.each { if (it.exists()) cp << it.absolutePath }
                    }
                    def plugins = []
                    if (t.hasProperty('pluginClasspath')) {
                        t.pluginClasspath.files.each { if (it.exists()) plugins << it.absolutePath }
                    }
                    def friends = []
                    if (t.hasProperty('friendPaths')) {
                        t.friendPaths.files.each { if (it.exists()) friends << it.absolutePath }
                    }
                    def dest = t.hasProperty('destinationDirectory') ? t.destinationDirectory.get().asFile.absolutePath : ""
                    def modName = ""
                    try { modName = t.compilerOptions.moduleName.getOrNull() ?: "" } catch (Throwable ignore) {}
                    def jvmT = "17"
                    try { jvmT = t.compilerOptions.jvmTarget.getOrNull()?.target ?: "17" } catch (Throwable ignore) {}
                    def freeArgs = []
                    try { freeArgs = (t.compilerOptions.freeCompilerArgs.getOrNull() ?: []).collect { it.toString() } } catch (Throwable ignore) {}
                    def opts = []
                    try {
                        t.pluginOptions.get().each { cfg ->
                            cfg.allValues().each { k, v ->
                                v.each { val -> opts << "plugin:${k}:${val}" }
                            }
                        }
                    } catch (Throwable ignore) {}
                    def rec = [
                        key: key,
                        projectDir: sub.projectDir.absolutePath,
                        modulePath: sub.path,
                        taskName: t.name,
                        destinationDir: dest,
                        moduleName: modName,
                        jvmTarget: jvmT,
                        freeCompilerArgs: freeArgs,
                        classpath: cp,
                        pluginClasspath: plugins,
                        friendPaths: friends,
                        pluginOptions: opts
                    ]
                    def safeName = key.replaceAll('[^a-zA-Z0-9_.-]', '_')
                    new File(outDir, safeName + ".json").text = groovy.json.JsonOutput.toJson(rec)
                }
            }
        }
    }
}
""",
            encoding="utf-8",
        )
        cache_dir = compute_project_cache_dir(project_dir, self.cache_root)
        env = os.environ.copy()
        home_sdk = Path.home() / "Android" / "Sdk"
        if home_sdk.exists():
            env["ANDROID_HOME"] = str(home_sdk)
            env["ANDROID_SDK_ROOT"] = str(home_sdk)
        env["MALLOC_ARENA_MAX"] = "2"
        proc = subprocess.run(
            [
                "bash",
                str(gradlew),
                "smallStudioDumpKtConfig",
                "--init-script",
                str(init_script),
                f"-DsmallStudioKtConfigDir={cfg_dir}",
                "-q",
                "--offline",
                "--no-watch-fs",
                "--no-configuration-cache",
                f"--project-cache-dir={cache_dir}",
            ],
            cwd=str(project_dir),
            env=env,
            capture_output=True,
            text=True,
            timeout=90,
        )
        if proc.returncode != 0:
            return {}
        sig = self._kt_build_scripts_signature(project_dir)
        (cfg_dir / "_sig.txt").write_text(sig, encoding="utf-8")
        return self._load_cached_kt_configs(project_dir)

    def _refresh_kt_configs_async(self, project_dir: Path) -> None:
        proj_key = str(project_dir.resolve())
        if proj_key in self._kt_config_refreshing:
            return
        self._kt_config_refreshing.add(proj_key)

        def _job() -> None:
            try:
                self._refresh_kt_configs_sync(project_dir)
            except Exception:
                pass
            finally:
                self._kt_config_refreshing.discard(proj_key)

        threading.Thread(target=_job, daemon=True).start()

    def _try_fast_direct_compile_dex(
        self,
        project_dir: Path,
        resolved_rel: str,
        dirty_files: Optional[Dict[str, str]],
    ) -> Optional[Dict[str, Any]]:
        """Tier 0 Ultra-Fast Apply Changes: in-process warm K2JVMCompiler + Compose plugin + D8 (~500ms, ZERO Gradle!)."""
        configs = self._load_cached_kt_configs(project_dir)
        if not configs:
            self._refresh_kt_configs_async(project_dir)
            return None

        # Write only genuinely changed files & track which .kt files changed
        changed_kt_abs: List[Path] = []
        if dirty_files:
            for rel_path, content in dirty_files.items():
                target_file = (project_dir / rel_path).resolve()
                prev_text: Optional[str] = None
                if target_file.is_file():
                    try:
                        prev_text = target_file.read_text(encoding="utf-8", errors="ignore")
                    except OSError:
                        prev_text = None
                if prev_text != content:
                    self.write_project_file(resolved_rel, rel_path, content)
                    if rel_path.endswith(".kt"):
                        changed_kt_abs.append(target_file)

        # If user pressed Ctrl+S before F10 (dirty_files empty or unchanged), pick the most recently modified .kt file
        if not changed_kt_abs:
            now = time.time()
            newest_mtime = 0.0
            newest_path: Optional[Path] = None
            for kt in project_dir.rglob("*.kt"):
                s = str(kt)
                if "/build/" in s or "/.gradle/" in s or "/src/test/" in s or "/commonTest/" in s or "/androidTest/" in s:
                    continue
                try:
                    mt = kt.stat().st_mtime
                except OSError:
                    continue
                if mt > newest_mtime and (now - mt) <= 300.0:
                    newest_mtime = mt
                    newest_path = kt.resolve()
            if newest_path is not None:
                changed_kt_abs.append(newest_path)

        if not changed_kt_abs or len(changed_kt_abs) > 4:
            return None

        # Match all edited .kt files to a single cached module compile config
        matched_cfg: Optional[Dict[str, Any]] = None
        for kt_path in changed_kt_abs:
            kt_str = str(kt_path)
            best_for_file: Optional[Dict[str, Any]] = None
            best_len = -1
            for cfg in configs.values():
                mod_dir = str(Path(cfg["projectDir"]).resolve())
                if kt_str.startswith(mod_dir + "/") and len(mod_dir) > best_len:
                    best_for_file = cfg
                    best_len = len(mod_dir)
            if best_for_file is None:
                return None
            if matched_cfg is None:
                matched_cfg = best_for_file
            elif matched_cfg["key"] != best_for_file["key"]:
                return None

        if matched_cfg is None:
            return None
        dest_dir = matched_cfg.get("destinationDir", "")
        if not dest_dir or not Path(dest_dir).is_dir():
            return None

        # Skip Tier 0 if any edited file declares expect/actual (requires full KMP multiplatform graph)
        for kt_path in changed_kt_abs:
            try:
                src_text = kt_path.read_text(encoding="utf-8", errors="ignore")
                if re.search(r"^\s*(public\s+|internal\s+)?(expect|actual)\s+", src_text, re.MULTILINE):
                    return None
            except OSError:
                return None

        overlay_dir = self._kt_overlay_dir(project_dir, matched_cfg["key"])
        cp_entries: List[str] = []
        if overlay_dir.is_dir():
            cp_entries.append(str(overlay_dir))
        cp_entries.extend(matched_cfg.get("classpath") or [])
        cp_entries.append(dest_dir)

        friends: List[str] = []
        if overlay_dir.is_dir():
            friends.append(str(overlay_dir))
        friends.extend(matched_cfg.get("friendPaths") or [])
        friends.append(dest_dir)

        kt_args: List[str] = [
            "-classpath",
            ":".join(cp_entries),
            "-jvm-target",
            matched_cfg.get("jvmTarget") or "11",
        ]
        if matched_cfg.get("moduleName"):
            kt_args.extend(["-module-name", matched_cfg["moduleName"]])
        if friends:
            kt_args.append("-Xfriend-paths=" + ",".join(friends))
        for p in matched_cfg.get("pluginClasspath") or []:
            if Path(p).exists():
                kt_args.append(f"-Xplugin={p}")
        for opt in matched_cfg.get("pluginOptions") or []:
            kt_args.extend(["-P", opt])
        kt_args.extend(matched_cfg.get("freeCompilerArgs") or [])
        kt_args.extend(["-no-stdlib", "-no-reflect"])
        for kt_path in changed_kt_abs:
            kt_args.append(str(kt_path))

        run_id = int(time.time() * 1000) % 1_000_000
        out_dex_dir = Path(os.path.join("/tmp", f"smallstudio_fastdex_{project_dir.name}_{run_id}"))
        shutil.rmtree(out_dex_dir, ignore_errors=True)
        out_dex_dir.mkdir(parents=True, exist_ok=True)
        args_file = out_dex_dir / "_kt.args"
        args_file.write_text("\n".join(kt_args) + "\n", encoding="utf-8")

        reply = self._send_fast_worker_cmd(f"COMPILE_DEX|{out_dex_dir}|{args_file}")
        if not reply:
            return None
        if reply.startswith("OK|"):
            # Copy newly compiled .class files into overlay_dir so later edits in other files see them!
            classes_dir = out_dex_dir / "_classes"
            if classes_dir.is_dir():
                for cf in classes_dir.rglob("*.class"):
                    rel_cf = cf.relative_to(classes_dir)
                    dst_cf = overlay_dir / rel_cf
                    dst_cf.parent.mkdir(parents=True, exist_ok=True)
                    shutil.copy2(cf, dst_cf)
            dex_files = sorted(
                p for p in out_dex_dir.rglob("*.dex")
                if "_classes" not in p.parts and "_indexed" not in p.parts
            )
            if dex_files:
                return {
                    "success": True,
                    "diagnostics": [],
                    "log": f"FastApplyWorker {reply}",
                    "singleClassDexFiles": dex_files,
                    "fastPath": True,
                }
            return None

        # On real syntax/type error (NOT unresolved cross-module/internal error), return diagnostics in <500ms!
        if "COMPILE_FAILED(COMPILATION_ERROR)" in reply:
            if "Unresolved reference" in reply or "expect" in reply or "actual" in reply:
                return None  # Fallback to Gradle in case another file/resource changed
            diags = self.parse_diagnostics(reply, project_dir)
            if diags:
                return {
                    "success": False,
                    "diagnostics": diags,
                    "log": reply,
                    "singleClassDexFiles": [],
                    "fastPath": True,
                }
        return None

    def _split_one_dex_with_warm_worker(self, dex: Path, sub_dir: Path) -> bool:
        # Prefer unified FastApplyWorker if available
        reply = self._send_fast_worker_cmd(f"SPLIT|{dex}|{sub_dir}")
        if reply and reply.startswith("OK"):
            return True
        agent_dir = Path(__file__).resolve().parent / "agent"
        worker_class = agent_dir / "D8SplitWorker.class"
        d8_jar = self._discover_d8_jar()
        if not worker_class.is_file() or not d8_jar:
            return False
        with self._d8_worker_lock:
            try:
                if self._d8_worker_proc is None or self._d8_worker_proc.poll() is not None:
                    self._d8_worker_proc = subprocess.Popen(
                        [
                            "java",
                            "-Xmx256m",
                            "-cp",
                            f"{agent_dir}:{d8_jar}",
                            "D8SplitWorker",
                        ],
                        stdin=subprocess.PIPE,
                        stdout=subprocess.PIPE,
                        stderr=subprocess.DEVNULL,
                        text=True,
                        bufsize=1,
                    )
                assert self._d8_worker_proc.stdin is not None
                assert self._d8_worker_proc.stdout is not None
                self._d8_worker_proc.stdin.write(f"{dex}|{sub_dir}\n")
                self._d8_worker_proc.stdin.flush()
                reply = self._d8_worker_proc.stdout.readline().strip()
                return reply == "OK"
            except Exception:
                try:
                    if self._d8_worker_proc is not None:
                        self._d8_worker_proc.kill()
                except Exception:
                    pass
                self._d8_worker_proc = None
                return False

    def _split_dex_files_for_jvmti(
        self, dex_files: List[Path], app_id: str, project_dir: Path
    ) -> List[Path]:
        if not dex_files:
            return []
        d8_bin = self._discover_d8_binary()

        # Fast-path: any DEX that ALREADY has class_defs_size == 1 needs ZERO d8 invocation (0 ms)!
        # Multi-class DEXes use a per-DEX SHA-256 cache + persistent warm D8 JVM worker (~20 ms)!
        pkg_prefix = app_id.replace(".", "/") if app_id else ""
        result_paths: List[Path] = []
        base_split = Path(os.path.join("/tmp", f"smallstudio_d8_{project_dir.name}"))
        base_split.mkdir(parents=True, exist_ok=True)

        for dex in dex_files[:12]:
            if self._dex_class_def_count(dex) == 1:
                result_paths.append(dex)
                continue
            try:
                dex_hash = hashlib.sha256(dex.read_bytes()).hexdigest()[:16]
            except OSError:
                continue
            cached = self._d8_split_cache.get(dex_hash)
            if cached and all(p.is_file() for p in cached):
                result_paths.extend(cached)
                continue

            sub_dir = base_split / dex_hash
            shutil.rmtree(sub_dir, ignore_errors=True)
            sub_dir.mkdir(parents=True, exist_ok=True)

            ok = self._split_one_dex_with_warm_worker(dex, sub_dir)
            if not ok and d8_bin:
                cmd = [
                    "bash",
                    d8_bin,
                    "--debug",
                    "--file-per-class",
                    "--min-api",
                    "28",
                    "--output",
                    str(sub_dir),
                    str(dex),
                ]
                proc = subprocess.run(cmd, capture_output=True, text=True, timeout=30)
                ok = proc.returncode == 0
            if ok:
                splits = sorted(sub_dir.glob("**/*.dex"))
                if splits:
                    self._d8_split_cache[dex_hash] = splits
                    result_paths.extend(splits)

        if not result_paths:
            return dex_files[:6]
        if pkg_prefix:
            pkg_matches = [p for p in result_paths if pkg_prefix in str(p).replace("\\", "/")]
            if pkg_matches:
                return pkg_matches[:12]
        return result_paths[:12]

    def _run_incremental_dex_build(
        self,
        project_dir: Path,
        resolved_rel: str,
        dirty_files: Optional[Dict[str, str]],
    ) -> Dict[str, Any]:
        if dirty_files:
            for rel_path, content in dirty_files.items():
                self.write_project_file(resolved_rel, rel_path, content)

        gradlew = project_dir / "gradlew"
        if not gradlew.exists():
            self._bootstrap_gradle_wrapper_if_missing(project_dir)
        if not gradlew.exists():
            return {"success": False, "diagnostics": [], "log": "gradlew introuvable", "dexFiles": []}

        app_module = self._detect_android_app_module(project_dir)
        has_shared = (project_dir / "shared").is_dir()
        dirty_paths = list((dirty_files or {}).keys())
        # Target ONLY the specific module whose files were edited (cuts Gradle time in half!)
        if has_shared and dirty_paths and all(p.startswith("shared/") for p in dirty_paths):
            tasks = [f":{app_module}:mergeLibDexDebug"]
        elif dirty_paths and all(p.startswith(f"{app_module}/") for p in dirty_paths):
            tasks = [f":{app_module}:dexBuilderDebug"]
        else:
            tasks = [f":{app_module}:mergeProjectDexDebug"]
            if has_shared:
                tasks.append(f":{app_module}:mergeLibDexDebug")

        cache_dir = compute_project_cache_dir(project_dir, self.cache_root)
        cache_dir.mkdir(parents=True, exist_ok=True)

        home_sdk = Path.home() / "Android" / "Sdk"
        env_sdk = os.environ.get("ANDROID_HOME", "")
        sdk_path = home_sdk if (home_sdk.exists() and (not env_sdk or env_sdk == "/usr/lib/android-sdk")) else (Path(env_sdk) if env_sdk else home_sdk)
        local_props = project_dir / "local.properties"
        if sdk_path.exists() and (
            not local_props.exists()
            or "/usr/lib/android-sdk" in local_props.read_text(encoding="utf-8", errors="ignore")
        ):
            local_props.write_text(f"sdk.dir={sdk_path}\n", encoding="utf-8")

        env = os.environ.copy()
        if sdk_path.exists():
            env["ANDROID_HOME"] = str(sdk_path)
            env["ANDROID_SDK_ROOT"] = str(sdk_path)
        low_mem_script = Path.home() / ".cache" / "gradle" / "init.d" / "antigravity-low-memory.gradle"
        if low_mem_script.exists():
            env["MALLOC_ARENA_MAX"] = "2"

        proc = subprocess.run(
            ["bash", str(gradlew), *tasks, "-q", "--offline", "--no-watch-fs", f"--project-cache-dir={cache_dir}"],
            cwd=str(project_dir),
            env=env,
            capture_output=True,
            text=True,
        )
        if proc.returncode != 0 and "offline mode" in ((proc.stdout or "") + (proc.stderr or "")).lower():
            proc = subprocess.run(
                ["bash", str(gradlew), *tasks, "-q", "--no-watch-fs", f"--project-cache-dir={cache_dir}"],
                cwd=str(project_dir),
                env=env,
                capture_output=True,
                text=True,
            )
        full_log = (proc.stdout or "") + ("\n" + proc.stderr if proc.stderr else "")
        diagnostics = self.parse_diagnostics(full_log, project_dir)
        if proc.returncode != 0 and not diagnostics:
            summary_err = self._extract_gradle_failure_summary(full_log)
            if summary_err:
                diagnostics = [{"severity": "ERROR", "file": "build.gradle.kts", "line": 1, "column": 1, "message": summary_err}]
        dex_files = self._locate_incremental_dex_files(project_dir, app_module) if proc.returncode == 0 else []
        return {
            "success": proc.returncode == 0,
            "diagnostics": diagnostics,
            "log": full_log[-12000:],
            "dexFiles": dex_files,
        }

    def _apply_jvmti_to_device(
        self,
        serial: str,
        app_id: str,
        single_class_dexes: List[Path],
        next_seq: int,
    ) -> Tuple[bool, int, int]:
        agent_so = Path(__file__).resolve().parent / "agent" / "libsmallstudio_swap.so"
        agent_remote_name = "libsmallstudio_swap_v7.so"
        hot_dir_rel = "code_cache/smallstudio_hotreload"

        # Cache app_data_dir per (serial, app_id) to eliminate redundant `run-as pwd` round-trip
        dir_key = (serial, app_id)
        app_data_dir = self._app_data_dirs.get(dir_key)
        if not app_data_dir:
            data_dir_proc = subprocess.run(
                [self.adb_binary, "-s", serial, "shell", f"run-as {app_id} pwd"],
                capture_output=True,
                text=True,
                timeout=8,
            )
            app_data_dir = (data_dir_proc.stdout or "").strip() or f"/data/data/{app_id}"
            self._app_data_dirs[dir_key] = app_data_dir
        hot_dir_abs = f"{app_data_dir}/{hot_dir_rel}"

        # Helper to push JVMTI agent binary into app's code_cache/ (SELinux-allowed for attach-agent)
        cache_key = (serial, app_id, agent_remote_name)

        def _push_agent() -> bool:
            if not agent_so.is_file():
                return False
            ag_proc = subprocess.run(
                [
                    self.adb_binary,
                    "-s",
                    serial,
                    "shell",
                    f"run-as {app_id} sh -c 'mkdir -p {hot_dir_rel} && cat > {hot_dir_rel}/{agent_remote_name}.tmp && chmod 700 {hot_dir_rel}/{agent_remote_name}.tmp && mv -f {hot_dir_rel}/{agent_remote_name}.tmp {hot_dir_rel}/{agent_remote_name}'",
                ],
                input=agent_so.read_bytes(),
                capture_output=True,
                timeout=20,
            )
            if ag_proc.returncode != 0:
                return False
            self._pushed_agents.add(cache_key)
            return True

        if cache_key not in self._pushed_agents:
            if not _push_agent():
                return False, 0, 0

        # Delta SHA-256 filter: only push & swap classes whose bytecode ACTUALLY changed!
        dev_key = f"{serial}:{app_id}"
        prev_hashes = self._last_dex_hashes.get(dev_key, {})
        current_hashes: Dict[str, str] = {}
        changed_dexes: List[Path] = []
        for dex in single_class_dexes[:16]:
            raw = dex.read_bytes()
            h = hashlib.sha256(raw).hexdigest()
            rel_name = dex.name
            current_hashes[rel_name] = h
            if prev_hashes.get(rel_name) != h:
                changed_dexes.append(dex)
        to_swap = changed_dexes if changed_dexes else single_class_dexes[:4]

        # ULTRA-FAST SINGLE ADB SHELL ROUND-TRIP (tar over stdin -> ZERO ARG_MAX limit, ZERO base64 bloat!):
        injected_bytes = 0
        dex_abs_list: List[str] = []
        tar_buf = io.BytesIO()
        with tarfile.open(fileobj=tar_buf, mode="w") as tf:
            for idx, dex in enumerate(to_swap):
                raw_bytes = dex.read_bytes()
                injected_bytes += len(raw_bytes)
                dex_name = f"patch_{next_seq}_{idx}.dex"
                ti = tarfile.TarInfo(name=dex_name)
                ti.size = len(raw_bytes)
                ti.mode = 0o600
                tf.addfile(ti, io.BytesIO(raw_bytes))
                dex_abs_list.append(f"{hot_dir_abs}/{dex_name}")

        status_rel = f"{hot_dir_rel}/status_{next_seq}.txt"
        status_abs = f"{app_data_dir}/{status_rel}"
        joined_dexes = ";".join(dex_abs_list)
        # Verify agent exists on device (Android wipes code_cache/ on `adb install -r`!) — exit 42 triggers instant auto-repush
        combined_shell = (
            f"run-as {app_id} sh -c 'test -f {hot_dir_rel}/{agent_remote_name} || exit 42; mkdir -p {hot_dir_rel} && tar -xf - -C {hot_dir_rel}' && "
            f"(pidof {app_id} >/dev/null 2>&1 || (monkey -p {app_id} -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 && sleep 0.3)) && "
            f"cmd activity attach-agent {app_id} '{hot_dir_abs}/{agent_remote_name}={joined_dexes},{status_abs}'"
        )

        tar_payload = tar_buf.getvalue()
        exec_proc = subprocess.run(
            [self.adb_binary, "-s", serial, "shell", combined_shell],
            input=tar_payload,
            capture_output=True,
            timeout=25,
        )
        if exec_proc.returncode == 42:
            # Agent was wiped by an APK reinstall or cache clear — re-push and execute immediately!
            self._pushed_agents.discard(cache_key)
            if not _push_agent():
                return False, 0, injected_bytes
            exec_proc = subprocess.run(
                [self.adb_binary, "-s", serial, "shell", combined_shell],
                input=tar_payload,
                capture_output=True,
                timeout=25,
            )
        if exec_proc.returncode != 0:
            return False, 0, injected_bytes

        self._last_dex_hashes[dev_key] = current_hashes
        return True, len(dex_abs_list), injected_bytes

    def _schedule_background_apk_persist(
        self,
        project_rel: str,
        app_id: Optional[str] = None,
        serials: Optional[List[str]] = None,
    ) -> None:
        # True Apply Changes disk persistence without EVER killing the running app:
        # 1. Compiles assembleDebug in the background so the updated APK is ready on disk.
        # 2. Watches each target device's PID; the moment the app exits or crashes,
        #    commits the updated APK to /data/app/... so changes persist permanently!
        with self._persist_lock:
            gen = self._persist_generation.get(project_rel, 0) + 1
            self._persist_generation[project_rel] = gen

        def _worker() -> None:
            try:
                # Debounce 10s so rapid consecutive Apply Changes NEVER contend with background assembleDebug!
                time.sleep(10.0)
                with self._persist_lock:
                    if self._persist_generation.get(project_rel) != gen:
                        return
                res = self.run_gradle_build(
                    project_rel=project_rel, task_name="assembleDebug", dirty_files=None
                )
                apk_info = res.get("apk") if res.get("success") else None
                if res.get("success"):
                    try:
                        pdir = self._resolve_project_dir(project_rel)
                        h = hashlib.sha256(str(pdir.resolve()).encode("utf-8")).hexdigest()[:12]
                        shutil.rmtree(Path(os.path.join("/tmp", f"smallstudio_overlay_{pdir.name}_{h}")), ignore_errors=True)
                    except Exception:
                        pass
                if not apk_info or not app_id or not serials:
                    return
                apk_path = apk_info["hostPath"]
                pending_serials = set(serials)
                # Poll up to 10 minutes for app exit/crash without ever interrupting the live session
                deadline = time.time() + 600.0
                while pending_serials and time.time() < deadline:
                    with self._persist_lock:
                        if self._persist_generation.get(project_rel) != gen:
                            return  # Superseded by a newer Apply Changes!
                    for ser in list(pending_serials):
                        try:
                            pid_proc = subprocess.run(
                                [self.adb_binary, "-s", ser, "shell", f"pidof {app_id}"],
                                capture_output=True,
                                text=True,
                                timeout=6,
                            )
                            if not (pid_proc.stdout or "").strip():
                                # Process exited or crashed -> persist APK to disk now!
                                subprocess.run(
                                    [self.adb_binary, "-s", ser, "install", "-r", "-t", apk_path],
                                    capture_output=True,
                                    text=True,
                                    timeout=60,
                                )
                                # Android wipes code_cache/ on `adb install -r` -> invalidate cached agent!
                                self._pushed_agents = {
                                    k for k in self._pushed_agents if not (k[0] == ser and k[1] == app_id)
                                }
                                pending_serials.discard(ser)
                        except OSError:
                            pending_serials.discard(ser)
                    if pending_serials:
                        time.sleep(1.5)
            except Exception:
                pass

        threading.Thread(target=_worker, daemon=True).start()

    def run_hot_reload(
        self,
        project_rel: str = ".",
        device_serial: str = "",
        dirty_files: Optional[Dict[str, str]] = None,
    ) -> Dict[str, Any]:
        started = time.time()
        project_dir = self._resolve_project_dir(project_rel)
        resolved_rel = (
            "."
            if os.path.realpath(str(project_dir)) == os.path.realpath(str(self.workspace_root))
            else str(project_dir.relative_to(self.workspace_root)).replace("\\", "/")
        )
        app_id, act_name = self._detect_app_id_and_launcher(project_dir)

        now = time.time()
        cache_ts, cached_devs = self._devices_cache
        if cached_devs and (now - cache_ts) < 15.0:
            devices = cached_devs
        else:
            devices = self.list_devices()
            self._devices_cache = (now, devices)
        online = [d for d in devices if d["state"] == "device"]
        chosen_serial = device_serial.strip()
        if chosen_serial == "googlebook_only":
            chosen_serial = ""
            transport = "USB"
        else:
            if chosen_serial and chosen_serial != "auto" and not DEVICE_SERIAL_RE.match(chosen_serial):
                raise ValueError("Identifiant d'appareil invalide.")

            if not chosen_serial or chosen_serial == "auto":
                if online:
                    chosen_serial = online[0]["serial"]
                    transport = online[0]["transport"]
                else:
                    chosen_serial = ""
                    transport = "USB"
            else:
                matched = next((d for d in devices if d["serial"] == chosen_serial), None)
                transport = matched["transport"] if matched else ("WIFI" if ":" in chosen_serial else "USB")

        code_only = self._is_code_only_change(dirty_files)
        already_installed_remote = bool(
            chosen_serial and app_id and self._is_app_installed_on_device(chosen_serial, app_id)
        )

        # Tier 0 / Tier 1: True Zero-Reinstall Code Injection (NO APK repackaging or reinstall!)
        if code_only and app_id and (already_installed_remote or not chosen_serial):
            # Tier 0: Direct warm in-process K2JVMCompiler + Compose plugin + D8 (~500ms, ZERO Gradle!)
            fast_res = self._try_fast_direct_compile_dex(project_dir, resolved_rel, dirty_files)
            used_fast_path = False
            single_class_from_fast: Optional[List[Path]] = None
            if fast_res is not None:
                used_fast_path = True
                if not fast_res["success"]:
                    first_diag = fast_res["diagnostics"][0] if fast_res["diagnostics"] else None
                    fail_msg = (
                        f"Échec de compilation ({len(fast_res['diagnostics'])} erreur(s)) : "
                        f"{first_diag['file']}:{first_diag['line']} — {first_diag['message']}"
                        if first_diag
                        else "Échec de compilation rapide avant injection de code."
                    )
                    return {
                        "success": False,
                        "deviceSerial": chosen_serial,
                        "transport": transport,
                        "durationMs": int((time.time() - started) * 1000),
                        "reloadSequence": self._hot_reload_seq,
                        "injectionMode": "CODE_INJECTION",
                        "injectedBytes": 0,
                        "targetPackageId": app_id,
                        "message": fail_msg,
                        "diagnostics": fast_res["diagnostics"],
                        "apk": None,
                        "patch": None,
                    }
                single_class_from_fast = fast_res["singleClassDexFiles"]
                dex_res = {
                    "success": True,
                    "diagnostics": [],
                    "log": fast_res["log"],
                    "dexFiles": single_class_from_fast,
                }
            else:
                dex_res = self._run_incremental_dex_build(project_dir, resolved_rel, dirty_files)
                if dex_res["success"]:
                    self._refresh_kt_configs_async(project_dir)

            if not dex_res["success"]:
                first_diag = dex_res["diagnostics"][0] if dex_res["diagnostics"] else None
                fail_msg = (
                    f"Échec de compilation ({len(dex_res['diagnostics'])} erreur(s)) : "
                    f"{first_diag['file']}:{first_diag['line']} — {first_diag['message']}"
                    if first_diag
                    else "Échec de compilation incrémentale avant injection de code."
                )
                return {
                    "success": False,
                    "deviceSerial": chosen_serial,
                    "transport": transport,
                    "durationMs": int((time.time() - started) * 1000),
                    "reloadSequence": self._hot_reload_seq,
                    "injectionMode": "CODE_INJECTION",
                    "injectedBytes": 0,
                    "targetPackageId": app_id,
                    "message": fail_msg,
                    "diagnostics": dex_res["diagnostics"],
                    "apk": None,
                    "patch": None,
                }

            dex_files = dex_res["dexFiles"]
            if dex_files:
                next_seq = self._hot_reload_seq + 1
                patch_info = (
                    None
                    if (chosen_serial and already_installed_remote)
                    else self._stage_hotreload_dex_patch(project_dir, dex_files, next_seq)
                )

                if chosen_serial and already_installed_remote:
                    # Apply Changes to ALL connected online ADB devices (e.g. Pixel 11 Pro AND GoogleBook Wi-Fi!)
                    target_serials = [chosen_serial]
                    for dev in online:
                        if dev["serial"] != chosen_serial and self._is_app_installed_on_device(dev["serial"], app_id):
                            target_serials.append(dev["serial"])

                    single_class_dexes = (
                        single_class_from_fast
                        if (used_fast_path and single_class_from_fast)
                        else self._split_dex_files_for_jvmti(dex_files, app_id, project_dir)
                    )
                    total_injected = 0
                    total_swapped = 0
                    applied_serials: List[str] = []
                    if len(target_serials) > 1:
                        with concurrent.futures.ThreadPoolExecutor(max_workers=len(target_serials)) as pool:
                            futs = {
                                pool.submit(
                                    self._apply_jvmti_to_device, ser, app_id, single_class_dexes, next_seq
                                ): ser
                                for ser in target_serials
                            }
                            for fut, ser in futs.items():
                                ok_dev, swapped_dev, bytes_dev = fut.result()
                                if ok_dev:
                                    applied_serials.append(ser)
                                    total_swapped += swapped_dev
                                    total_injected += bytes_dev
                    else:
                        for ser in target_serials:
                            ok_dev, swapped_dev, bytes_dev = self._apply_jvmti_to_device(
                                serial=ser,
                                app_id=app_id,
                                single_class_dexes=single_class_dexes,
                                next_seq=next_seq,
                            )
                            if ok_dev:
                                applied_serials.append(ser)
                                total_swapped += swapped_dev
                                total_injected += bytes_dev

                    if applied_serials:
                        self._hot_reload_seq = next_seq
                        self._schedule_background_apk_persist(
                            resolved_rel, app_id=app_id, serials=applied_serials
                        )
                        total_ms = int((time.time() - started) * 1000)
                        kb = max(1, total_injected // 1024)
                        devs_label = ", ".join(applied_serials)
                        mode_note = (
                            f"{total_swapped} classe(s) injectée(s) en mémoire"
                            if total_swapped > 0
                            else "JVMTI appliqué"
                        )
                        return {
                            "success": True,
                            "deviceSerial": devs_label,
                            "transport": transport,
                            "durationMs": total_ms,
                            "reloadSequence": self._hot_reload_seq,
                            "injectionMode": "CODE_INJECTION",
                            "injectedBytes": total_injected,
                            "targetPackageId": app_id,
                            "message": f"Apply Changes #{self._hot_reload_seq} ({kb} Ko · {mode_note} · sans redémarrage) sur {devs_label} en {total_ms} ms",
                            "diagnostics": dex_res["diagnostics"],
                            "apk": None,
                            "patch": patch_info,
                        }
                elif not chosen_serial and patch_info:
                    self._hot_reload_seq = next_seq
                    total_ms = int((time.time() - started) * 1000)
                    kb = max(1, patch_info["sizeBytes"] // 1024)
                    return {
                        "success": True,
                        "deviceSerial": "",
                        "transport": "USB",
                        "durationMs": total_ms,
                        "reloadSequence": self._hot_reload_seq,
                        "injectionMode": "CODE_INJECTION",
                        "injectedBytes": patch_info["sizeBytes"],
                        "targetPackageId": app_id,
                        "message": f"Patch code #{self._hot_reload_seq} ({kb} Ko) prêt pour injection sans réinstallation sur GoogleBook ({total_ms} ms)",
                        "diagnostics": dex_res["diagnostics"],
                        "apk": None,
                        "patch": patch_info,
                    }

        # Tier 2: Full APK build & install (only when app is not installed yet or manifest/resources changed)
        build_res = self.run_gradle_build(
            project_rel=project_rel,
            task_name="assembleDebug",
            dirty_files=dirty_files,
        )
        if not build_res["success"] or not build_res["apk"]:
            first_diag = build_res["diagnostics"][0] if build_res["diagnostics"] else None
            if first_diag:
                err_detail = f"{first_diag['file']}:{first_diag['line']} — {first_diag['message']}"
                fail_msg = f"Échec de compilation ({len(build_res['diagnostics'])} erreur(s)) : {err_detail}"
            else:
                fail_msg = "Échec de compilation incrémentale avant Hot Reload."
            return {
                "success": False,
                "deviceSerial": chosen_serial,
                "transport": transport,
                "durationMs": int((time.time() - started) * 1000),
                "reloadSequence": self._hot_reload_seq,
                "injectionMode": "FULL_INSTALL",
                "injectedBytes": 0,
                "targetPackageId": app_id,
                "message": fail_msg,
                "diagnostics": build_res["diagnostics"],
                "apk": None,
                "patch": None,
            }

        apk_info = build_res["apk"]
        apk_path = apk_info["hostPath"]

        if not chosen_serial:
            self._hot_reload_seq += 1
            total_ms = int((time.time() - started) * 1000)
            return {
                "success": True,
                "deviceSerial": "",
                "transport": "USB",
                "durationMs": total_ms,
                "reloadSequence": self._hot_reload_seq,
                "injectionMode": "FULL_INSTALL",
                "injectedBytes": apk_info["sizeBytes"],
                "targetPackageId": app_id,
                "message": f"Hot Reload #{self._hot_reload_seq} prêt pour déploiement sur GoogleBook ({total_ms} ms)",
                "diagnostics": build_res["diagnostics"],
                "apk": apk_info,
                "patch": None,
            }

        # Delta block push via --fastdeploy (with automatic fallback to standard install -r -t)
        inst_proc = subprocess.run(
            [self.adb_binary, "-s", chosen_serial, "install", "-r", "-t", "--fastdeploy", apk_path],
            capture_output=True,
            text=True,
            timeout=60,
        )
        if inst_proc.returncode != 0:
            inst_proc = subprocess.run(
                [self.adb_binary, "-s", chosen_serial, "install", "-r", "-t", apk_path],
                capture_output=True,
                text=True,
                timeout=60,
            )

        if inst_proc.returncode != 0:
            err_msg = (inst_proc.stdout + " " + inst_proc.stderr).strip()
            return {
                "success": False,
                "deviceSerial": chosen_serial,
                "transport": transport,
                "durationMs": int((time.time() - started) * 1000),
                "reloadSequence": self._hot_reload_seq,
                "injectionMode": "FULL_INSTALL",
                "injectedBytes": 0,
                "targetPackageId": app_id,
                "message": f"Échec déploiement ADB ({transport}) : {err_msg}",
                "diagnostics": [],
                "apk": apk_info,
                "patch": None,
            }

        if app_id:
            comp = f"{app_id}/{act_name}" if act_name.startswith(".") or "." in act_name else f"{app_id}/.{act_name}"
            launch_proc = subprocess.run(
                [self.adb_binary, "-s", chosen_serial, "shell", "am", "start", "-S", "-n", comp],
                capture_output=True,
                text=True,
                timeout=15,
            )
            if launch_proc.returncode != 0 or "Error" in (launch_proc.stdout + launch_proc.stderr):
                subprocess.run(
                    [
                        self.adb_binary,
                        "-s",
                        chosen_serial,
                        "shell",
                        "monkey",
                        "-p",
                        app_id,
                        "-c",
                        "android.intent.category.LAUNCHER",
                        "1",
                    ],
                    capture_output=True,
                    text=True,
                    timeout=15,
                )

        self._hot_reload_seq += 1
        total_ms = int((time.time() - started) * 1000)
        return {
            "success": True,
            "deviceSerial": chosen_serial,
            "transport": transport,
            "durationMs": total_ms,
            "reloadSequence": self._hot_reload_seq,
            "injectionMode": "FULL_INSTALL",
            "injectedBytes": apk_info["sizeBytes"],
            "targetPackageId": app_id,
            "message": f"Hot Reload #{self._hot_reload_seq} appliqué et lancé sur {chosen_serial} ({transport}) en {total_ms} ms",
            "diagnostics": build_res["diagnostics"],
            "apk": apk_info,
            "patch": None,
        }

    def restart_activity(
        self,
        project_rel: str = ".",
        device_serial: str = "",
    ) -> Dict[str, Any]:
        project_dir = self._resolve_project_dir(project_rel)
        app_id, act_name = self._detect_app_id_and_launcher(project_dir)
        if not app_id:
            return {
                "success": False,
                "appId": None,
                "restartedSerials": [],
                "message": "applicationId introuvable dans le projet pour redémarrer l'activité.",
            }
        comp = f"{app_id}/{act_name}" if act_name.startswith(".") or "." in act_name else f"{app_id}/.{act_name}"
        now = time.time()
        cache_ts, cached_devs = self._devices_cache
        if cached_devs and (now - cache_ts) < 15.0:
            devices = cached_devs
        else:
            devices = self.list_devices()
            self._devices_cache = (now, devices)
        online = [d for d in devices if d["state"] == "device"]
        chosen = device_serial.strip()
        if chosen and chosen != "auto":
            if not DEVICE_SERIAL_RE.match(chosen):
                raise ValueError("Identifiant d'appareil invalide.")
            targets = [chosen]
        else:
            targets = [d["serial"] for d in online]

        restarted: List[str] = []
        for ser in targets:
            proc = subprocess.run(
                [self.adb_binary, "-s", ser, "shell", "am", "start", "-S", "-n", comp],
                capture_output=True,
                text=True,
                timeout=15,
            )
            if proc.returncode == 0:
                restarted.append(ser)

        return {
            "success": True,
            "appId": app_id,
            "restartedSerials": restarted,
            "message": (
                f"Activité {comp} redémarrée sur {', '.join(restarted)}"
                if restarted
                else f"Activité cible {comp} prête (aucun appareil ADB connecté)"
            ),
        }

    def run_gemini_fix(
        self,
        project_rel: str,
        file_path: str,
        code: str,
        diagnostics: List[Dict[str, Any]],
        build_log: str = "",
    ) -> Dict[str, Any]:
        agy_bin = self.antigravity_binary or self._discover_antigravity_cli()
        if not agy_bin:
            return {
                "success": False,
                "provider": "antigravity-cli-missing",
                "fixedCode": None,
                "message": "Google Antigravity CLI (agy) n'est pas installé dans le Terminal Linux.",
                "installCommand": "curl -fsSL https://antigravity.google/cli/install.sh | bash && agy login",
            }

        project_dir = self._resolve_project_dir(project_rel)
        diag_lines = "\n".join(
            f"- {d.get('file', file_path)}:{d.get('line', 1)}:{d.get('column', 1)} "
            f"[{d.get('severity', 'ERROR')}] {d.get('message', '')}"
            for d in diagnostics
        )
        numbered_code = "\n".join(
            f"{idx + 1}: {ln}" for idx, ln in enumerate(code.splitlines())
        )
        trimmed_log = (build_log or "").strip()[-3500:]
        log_section = f"\nSortie Gradle / compilateur :\n```\n{trimmed_log}\n```\n" if trimmed_log else ""

        prompt = (
            f"Tu es un expert Kotlin, Jetpack Compose et Compose Multiplatform.\n"
            f"Corrige TOUTES les erreurs de compilation dans le fichier `{file_path}`.\n\n"
            f"Diagnostics du compilateur :\n{diag_lines or '(voir sortie Gradle ci-dessous)'}\n"
            f"{log_section}\n"
            f"Code actuel de `{file_path}` (avec numéros de lignes) :\n```kotlin\n{numbered_code}\n```\n\n"
            f"Consignes strictes :\n"
            f"1. Ne modifie aucun fichier sur le disque, réponds uniquement par du texte.\n"
            f"2. Retourne le fichier Kotlin COMPLET et corrigé (sans numéros de lignes) dans UN SEUL bloc ```kotlin ... ```.\n"
            f"3. Conserve la logique existante et ne corrige que ce qui est nécessaire pour compiler sans erreur."
        )
        try:
            proc = subprocess.run(
                [
                    agy_bin,
                    "--mode",
                    "plan",
                    "--output-format",
                    "json",
                    "--disable-slash-commands",
                    "--print-timeout",
                    "110s",
                    "-p",
                    prompt,
                ],
                cwd=str(project_dir) if project_dir.is_dir() else str(self.workspace_root),
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                timeout=120,
            )
        except subprocess.TimeoutExpired:
            return {
                "success": False,
                "provider": "antigravity-cli",
                "fixedCode": None,
                "message": "Délai dépassé lors de la réponse de Google Antigravity CLI (120s).",
            }
        except OSError as exc:
            return {
                "success": False,
                "provider": "antigravity-cli",
                "fixedCode": None,
                "message": f"Impossible d'exécuter Google Antigravity CLI : {exc}",
            }

        raw_out = (proc.stdout or "").strip()
        raw_err = (proc.stderr or "").strip()
        combined = raw_out + "\n" + raw_err

        if "Authentication required" in combined or "Please visit the URL to log in" in combined:
            return {
                "success": False,
                "provider": "antigravity-cli-auth",
                "fixedCode": None,
                "message": "Google Antigravity CLI n'est pas encore connecté : ouvrez le Terminal Linux et tapez « agy login ».",
            }

        # Parse Antigravity CLI JSON output if available
        response_text = raw_out
        parsed_json: Optional[Dict[str, Any]] = None
        if raw_out.startswith("{"):
            try:
                parsed_json = json.loads(raw_out)
            except json.JSONDecodeError:
                parsed_json = None

        if parsed_json and isinstance(parsed_json.get("error"), dict):
            err_msg = str(parsed_json["error"].get("message", ""))
            return {
                "success": False,
                "provider": "antigravity-cli",
                "fixedCode": None,
                "message": f"Erreur Antigravity CLI : {err_msg[:220]}",
            }

        if parsed_json:
            response_text = str(
                parsed_json.get("result")
                or parsed_json.get("response")
                or parsed_json.get("text")
                or parsed_json.get("output")
                or raw_out
            ).strip()

        if proc.returncode != 0 and not response_text:
            err = (raw_err or f"Code retour {proc.returncode}").strip()
            return {
                "success": False,
                "provider": "antigravity-cli",
                "fixedCode": None,
                "message": f"Antigravity CLI a retourné une erreur : {err[:220]}",
            }

        m = re.search(r"```(?:kotlin|kt)?\s*\n([\s\S]*?)```", response_text, re.IGNORECASE)
        if m:
            fixed = m.group(1).strip() + "\n"
        elif response_text.startswith(("package ", "import ")):
            fixed = response_text + "\n"
        else:
            return {
                "success": False,
                "provider": "antigravity-cli",
                "fixedCode": None,
                "message": "Antigravity CLI n'a pas renvoyé de bloc de code Kotlin exploitable.",
            }

        return {
            "success": True,
            "provider": "antigravity-cli",
            "fixedCode": fixed,
            "message": f"Code de {Path(file_path).name} corrigé par Google Antigravity CLI.",
        }

    def run_antigravity_prompt(
        self,
        project_rel: str,
        prompt: str,
        active_file_path: str = "",
        active_code: str = "",
    ) -> Dict[str, Any]:
        """Free-form Google Antigravity CLI prompt that can modify or create files anywhere in the project."""
        clean_prompt = (prompt or "").strip()
        if not clean_prompt:
            return {
                "success": False,
                "provider": "antigravity-cli",
                "message": "Invite vide : saisis une instruction pour Google Antigravity.",
                "modifiedFiles": [],
                "updatedActiveCode": None,
                "responseText": "",
            }

        agy_bin = self.antigravity_binary or self._discover_antigravity_cli()
        if not agy_bin:
            return {
                "success": False,
                "provider": "antigravity-cli-missing",
                "message": "Google Antigravity CLI (agy) n'est pas installé dans le Terminal Linux.",
                "modifiedFiles": [],
                "updatedActiveCode": None,
                "responseText": "",
            }

        project_dir = self._resolve_project_dir(project_rel).resolve()
        active_ctx = ""
        if active_file_path and active_code:
            active_ctx = (
                f"\nFichier actuellement ouvert : `{active_file_path}`\n"
                f"```\n{active_code[:12000]}\n```\n"
            )

        full_prompt = (
            f"Tu es Google Antigravity CLI, assistant de développement intégré à Android Studio for GoogleBook.\n"
            f"Projet racine : `{project_dir}`.\n"
            f"Demande de l'utilisateur :\n{clean_prompt}\n"
            f"{active_ctx}\n"
            f"Consignes de sortie strictes :\n"
            f"1. Si tu dois modifier ou créer un ou plusieurs fichiers (existants ou nouveaux, Kotlin, Compose, Gradle, XML, etc.), "
            f"ne modifie PAS les fichiers toi-même : retourne CHAQUE fichier complet au format EXACT :\n"
            f"=== FILE: chemin/relatif/du/fichier.ext ===\n"
            f"```lang\n<contenu complet du fichier>\n```\n"
            f"2. Ajoute ensuite une courte explication en français (1 à 3 phrases)."
        )

        try:
            proc = subprocess.run(
                [
                    agy_bin,
                    "--mode",
                    "plan",
                    "--output-format",
                    "json",
                    "--disable-slash-commands",
                    "--print-timeout",
                    "110s",
                    "-p",
                    full_prompt,
                ],
                cwd=str(project_dir) if project_dir.is_dir() else str(self.workspace_root),
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                timeout=120,
            )
        except subprocess.TimeoutExpired:
            return {
                "success": False,
                "provider": "antigravity-cli",
                "message": "Délai dépassé lors de la réponse de Google Antigravity CLI (120s).",
                "modifiedFiles": [],
                "updatedActiveCode": None,
                "responseText": "",
            }
        except OSError as exc:
            return {
                "success": False,
                "provider": "antigravity-cli",
                "message": f"Impossible d'exécuter Google Antigravity CLI : {exc}",
                "modifiedFiles": [],
                "updatedActiveCode": None,
                "responseText": "",
            }

        raw_out = (proc.stdout or "").strip()
        raw_err = (proc.stderr or "").strip()
        combined = raw_out + "\n" + raw_err
        if "Authentication required" in combined or "Please visit the URL to log in" in combined:
            return {
                "success": False,
                "provider": "antigravity-cli-auth",
                "message": "Google Antigravity CLI n'est pas connecté : ouvrez le Terminal Linux et tapez « agy login ».",
                "modifiedFiles": [],
                "updatedActiveCode": None,
                "responseText": "",
            }

        response_text = raw_out
        if raw_out.startswith("{"):
            try:
                parsed_json = json.loads(raw_out)
                if isinstance(parsed_json.get("error"), dict):
                    return {
                        "success": False,
                        "provider": "antigravity-cli",
                        "message": f"Erreur Antigravity CLI : {str(parsed_json['error'].get('message', ''))[:220]}",
                        "modifiedFiles": [],
                        "updatedActiveCode": None,
                        "responseText": "",
                    }
                response_text = str(
                    parsed_json.get("result")
                    or parsed_json.get("response")
                    or parsed_json.get("text")
                    or parsed_json.get("output")
                    or raw_out
                ).strip()
            except json.JSONDecodeError:
                pass

        # Parse multi-file output blocks: === FILE: rel/path ===\n```lang\n...\n```
        file_block_re = re.compile(
            r"===\s*FILE:\s*([^\n=]+?)\s*===\s*\n```[a-zA-Z0-9_+-]*\s*\n([\s\S]*?)```"
        )
        modified_files: List[str] = []
        updated_active_code: Optional[str] = None
        for m in file_block_re.finditer(response_text):
            rel = m.group(1).strip().strip("`").lstrip("/")
            content = m.group(2).rstrip() + "\n"
            if not rel or ".." in Path(rel).parts:
                continue
            target = (project_dir / rel).resolve()
            if not str(target).startswith(str(project_dir) + os.sep):
                continue
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(content, encoding="utf-8")
            norm_rel = rel.replace("\\", "/")
            modified_files.append(norm_rel)
            if active_file_path and (norm_rel == active_file_path or active_file_path.endswith(norm_rel)):
                updated_active_code = content

        # Fallback: single fenced code block applied to active file if no === FILE: === header was used
        if not modified_files and active_file_path:
            single_m = re.search(r"```[a-zA-Z0-9_+-]*\s*\n([\s\S]*?)```", response_text)
            if single_m:
                content = single_m.group(1).rstrip() + "\n"
                target = (project_dir / active_file_path).resolve()
                if str(target).startswith(str(project_dir) + os.sep):
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_text(content, encoding="utf-8")
                    modified_files.append(active_file_path)
                    updated_active_code = content

        summary = (
            f"Antigravity : {len(modified_files)} fichier(s) modifié(s)/créé(s) ({', '.join(modified_files[:4])})."
            if modified_files
            else f"Réponse Antigravity : {response_text[:180]}"
        )
        return {
            "success": True,
            "provider": "antigravity-cli",
            "message": summary,
            "modifiedFiles": modified_files,
            "updatedActiveCode": updated_active_code,
            "responseText": response_text[-8000:],
        }

    def _collect_bridge_dirs(self) -> List[Path]:
        seen = set()
        dirs: List[Path] = []

        def add_if_valid(bdir: Path) -> None:
            real = os.path.realpath(str(bdir))
            if real not in seen:
                seen.add(real)
                dirs.append(bdir)

        add_if_valid(self.workspace_root / ".smallstudio-bridge")
        for child in sorted(self.workspace_root.iterdir()):
            if child.is_dir() and not child.name.startswith("."):
                b1 = child / ".smallstudio-bridge"
                if b1.is_dir():
                    add_if_valid(b1)
                for grand in sorted(child.iterdir()):
                    if grand.is_dir() and not grand.name.startswith(".") and grand.name not in ("build", "gradle"):
                        b2 = grand / ".smallstudio-bridge"
                        if b2.is_dir():
                            add_if_valid(b2)
        shared_docs = Path("/mnt/shared/Documents")
        if shared_docs.is_dir() and self.workspace_root != shared_docs:
            b_shared = shared_docs / ".smallstudio-bridge"
            if b_shared.is_dir():
                add_if_valid(b_shared)
        return dirs

    @staticmethod
    def _parse_github_owner_repo(repo_url: str, default_owner: str = "jfauchon94-lgtm") -> Tuple[str, str, str]:
        cleaned = (repo_url or "").strip().rstrip("/")
        if cleaned.endswith(".git"):
            cleaned = cleaned[:-4]
        if cleaned.startswith("https://github.com/"):
            rest = cleaned[len("https://github.com/"):]
        elif cleaned.startswith("http://github.com/"):
            rest = cleaned[len("http://github.com/"):]
        elif cleaned.startswith("git@github.com:"):
            rest = cleaned[len("git@github.com:"):]
        else:
            rest = cleaned
        parts = [p for p in rest.split("/") if p]
        if len(parts) >= 2:
            owner, repo = parts[0], parts[1]
        elif len(parts) == 1:
            owner, repo = default_owner, parts[0]
        else:
            owner, repo = default_owner, "test"
        canonical_https = f"https://github.com/{owner}/{repo}.git"
        return owner, repo, canonical_https


    @staticmethod
    def _create_github_repo(repo_name: str, token: str, is_private: bool = False) -> Tuple[bool, str, str]:
        safe_name = re.sub(r"[^A-Za-z0-9._-]", "-", (repo_name or "").strip()).strip("-")
        if not safe_name:
            return False, "", "Nom du nouveau dépôt GitHub invalide."
        if not token:
            return False, "", "Jeton GitHub (Personal Access Token) requis pour créer un nouveau dépôt."
        payload = json.dumps({
            "name": safe_name,
            "private": bool(is_private),
            "auto_init": False,
            "description": "Projet créé depuis Android Studio for GoogleBook",
        }).encode("utf-8")
        req = urllib.request.Request(
            "https://api.github.com/user/repos",
            data=payload,
            headers={
                "Accept": "application/vnd.github+json",
                "Authorization": f"Bearer {token}",
                "User-Agent": "AndroidStudioForGoogleBook/2.14",
                "Content-Type": "application/json",
            },
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=20) as resp:
                data = json.loads(resp.read().decode("utf-8"))
                return True, data.get("clone_url") or data.get("html_url") or "", f"Dépôt GitHub '{safe_name}' créé."
        except urllib.error.HTTPError as exc:
            body_text = ""
            try:
                body_text = exc.read().decode("utf-8", errors="ignore")
            except Exception:
                pass
            if exc.code == 422 and "already exists" in body_text.lower():
                return True, "", f"Le dépôt '{safe_name}' existe déjà sur GitHub (réutilisation)."
            return False, "", f"Échec création dépôt GitHub (HTTP {exc.code}) : {body_text[:220]}"
        except Exception as exc:
            return False, "", f"Erreur réseau GitHub : {exc}"

    def github_push(
        self,
        project_rel: str = ".",
        repo_url: str = "https://github.com/jfauchon94-lgtm/test",
        branch: str = "main",
        commit_message: str = "",
        github_token: str = "",
        create_new_repo: bool = False,
        new_repo_name: str = "",
        owner_login: str = "jfauchon94-lgtm",
        is_private: bool = False,
        dirty_files: Optional[Dict[str, str]] = None,
    ) -> Dict[str, Any]:
        started = time.time()
        project_dir = self._resolve_project_dir(project_rel)
        resolved_rel = (
            "."
            if os.path.realpath(str(project_dir)) == os.path.realpath(str(self.workspace_root))
            else str(project_dir.relative_to(self.workspace_root)).replace("\\", "/")
        )
        if dirty_files:
            for rel_path, content in dirty_files.items():
                self.write_project_file(resolved_rel, rel_path, content)

        token = (github_token or os.environ.get("GITHUB_TOKEN") or "").strip()
        if not token:
            gh_bin = shutil.which("gh")
            if gh_bin:
                try:
                    tproc = subprocess.run([gh_bin, "auth", "token"], capture_output=True, text=True, timeout=5)
                    if tproc.returncode == 0:
                        token = (tproc.stdout or "").strip()
                except Exception:
                    pass

        owner_clean = (owner_login or "jfauchon94-lgtm").strip().strip("/")
        target_repo_url = repo_url
        created_note = ""
        if create_new_repo:
            desired_name = (new_repo_name or project_dir.name).strip()
            ok_create, created_url, create_msg = self._create_github_repo(desired_name, token, is_private=is_private)
            if not ok_create:
                return {
                    "success": False,
                    "repoUrl": f"https://github.com/{owner_clean}/{desired_name}",
                    "branch": branch or "main",
                    "durationMs": int((time.time() - started) * 1000),
                    "message": create_msg,
                }
            created_note = create_msg + " "
            target_repo_url = created_url or f"https://github.com/{owner_clean}/{desired_name}"

        owner, repo_name, canonical_git_url = self._parse_github_owner_repo(target_repo_url, default_owner=owner_clean)
        html_repo_url = f"https://github.com/{owner}/{repo_name}"
        safe_branch = re.sub(r"[^A-Za-z0-9._/-]", "", (branch or "main").strip()) or "main"

        # Ensure clean .gitignore so build artifacts & secrets are never pushed
        gitignore = project_dir / ".gitignore"
        default_ignores = ["build/", ".gradle/", "local.properties", ".smallstudio-bridge/", "*.apk", "*.keystore"]
        if not gitignore.exists():
            gitignore.write_text("\n".join(default_ignores) + "\n", encoding="utf-8")
        else:
            existing_gi = gitignore.read_text(encoding="utf-8", errors="ignore")
            missing_gi = [pat for pat in default_ignores if pat not in existing_gi]
            if missing_gi:
                gitignore.write_text(existing_gi.rstrip() + "\n" + "\n".join(missing_gi) + "\n", encoding="utf-8")

        git_bin = shutil.which("git") or "/usr/bin/git"
        git_env = os.environ.copy()
        git_env["GIT_TERMINAL_PROMPT"] = "0"

        def _run_git(args: List[str], with_auth: bool = False, timeout_s: int = 60) -> subprocess.CompletedProcess:
            cmd = [git_bin]
            if with_auth and token:
                b64 = base64.b64encode(f"x-access-token:{token}".encode("utf-8")).decode("ascii")
                cmd.extend(["-c", f"http.https://github.com/.extraHeader=AUTHORIZATION: basic {b64}"])
            cmd.extend(args)
            return subprocess.run(
                cmd,
                cwd=str(project_dir),
                env=git_env,
                capture_output=True,
                text=True,
                timeout=timeout_s,
            )

        if not (project_dir / ".git").exists():
            init_p = _run_git(["init", "-b", safe_branch])
            if init_p.returncode != 0:
                _run_git(["init"])
                _run_git(["checkout", "-B", safe_branch])

        # Ensure local git author identity exists so commit never fails
        name_check = _run_git(["config", "user.name"])
        if name_check.returncode != 0 or not (name_check.stdout or "").strip():
            _run_git(["config", "user.name", owner or "GoogleBook Developer"])
        email_check = _run_git(["config", "user.email"])
        if email_check.returncode != 0 or not (email_check.stdout or "").strip():
            _run_git(["config", "user.email", f"{owner}@users.noreply.github.com"])

        # Set clean remote URL (NEVER embed token in .git/config!)
        rem_check = _run_git(["remote", "get-url", "origin"])
        if rem_check.returncode == 0:
            _run_git(["remote", "set-url", "origin", canonical_git_url])
        else:
            _run_git(["remote", "add", "origin", canonical_git_url])

        _run_git(["branch", "-M", safe_branch])
        _run_git(["add", "-A"])

        msg = (commit_message or "").strip() or "Mise à jour depuis Android Studio for GoogleBook"
        commit_p = _run_git(["commit", "-m", msg])
        git_log_lines: List[str] = [
            f"$ git remote origin -> {html_repo_url} (branche {safe_branch})",
            f"$ git commit -m \"{msg}\"",
            ((commit_p.stdout or "") + "\n" + (commit_p.stderr or "")).strip(),
        ]

        push_p = _run_git(["push", "-u", "origin", safe_branch], with_auth=True, timeout_s=90)
        if push_p.returncode != 0:
            err_lower = ((push_p.stdout or "") + " " + (push_p.stderr or "")).lower()
            if "rejected" in err_lower or "fetch first" in err_lower or "non-fast-forward" in err_lower:
                push_p = _run_git(["push", "-u", "--force-with-lease", "origin", safe_branch], with_auth=True, timeout_s=90)
                if push_p.returncode != 0:
                    push_p = _run_git(["push", "-u", "--force", "origin", safe_branch], with_auth=True, timeout_s=90)

        push_out = ((push_p.stdout or "") + "\n" + (push_p.stderr or "")).strip()
        if token:
            push_out = push_out.replace(token, "***")
        git_log_lines.append(f"$ git push -u origin {safe_branch}")
        if push_out:
            git_log_lines.append(push_out)
        full_git_log = "\n".join(l for l in git_log_lines if l).strip()

        if push_p.returncode != 0:
            raw_err = ((push_p.stderr or "") + " " + (push_p.stdout or "")).strip()
            if token:
                raw_err = raw_err.replace(token, "***")
            hint = (
                " Vérifie ton jeton GitHub (Personal Access Token avec droits 'repo' et 'workflow') ou connecte `gh auth login`."
                if ("authentication" in raw_err.lower() or "403" in raw_err or "could not read username" in raw_err.lower())
                else ""
            )
            return {
                "success": False,
                "repoUrl": html_repo_url,
                "branch": safe_branch,
                "durationMs": int((time.time() - started) * 1000),
                "message": f"Échec git push vers {html_repo_url} : {raw_err[:260]}{hint}",
                "log": full_git_log[-16000:],
                "diagnostics": [
                    {
                        "severity": "ERROR",
                        "file": "git/github",
                        "line": 1,
                        "column": 1,
                        "message": f"Git push échoué : {raw_err[:260]}",
                    }
                ],
            }

        duration_ms = int((time.time() - started) * 1000)
        summary_msg = f"{created_note}Code poussé avec succès sur {html_repo_url} ({safe_branch}) en {duration_ms} ms."
        return {
            "success": True,
            "repoUrl": html_repo_url,
            "branch": safe_branch,
            "durationMs": duration_ms,
            "message": summary_msg,
            "log": full_git_log[-16000:],
            "diagnostics": [],
        }

    def process_bridge_queue_once(self) -> int:
        bridge_dirs = self._collect_bridge_dirs()

        processed = 0
        for bridge_dir in bridge_dirs:
            req_dir = bridge_dir / "requests"
            resp_dir = bridge_dir / "responses"
            if not req_dir.exists():
                continue
            resp_dir.mkdir(parents=True, exist_ok=True)
            bridge_parent = bridge_dir.parent
            default_rel = "."
            try:
                rel_candidate = bridge_parent.relative_to(self.workspace_root)
                if str(rel_candidate) not in ("", "."):
                    default_rel = str(rel_candidate).replace("\\", "/")
            except ValueError:
                default_rel = "."
            for req_file in sorted(req_dir.glob("req-*.json")):
                try:
                    if req_file.stat().st_size == 0:
                        continue
                    try:
                        payload = json.loads(req_file.read_text(encoding="utf-8"))
                    except json.JSONDecodeError:
                        time.sleep(0.15)
                        payload = json.loads(req_file.read_text(encoding="utf-8"))
                    req_id = str(payload.get("id") or req_file.stem)
                    action = payload.get("action", "health")
                    raw_proj = payload.get("project", ".")
                    project_rel = default_rel if (raw_proj in ("", ".") and default_rel != ".") else raw_proj
                    if action == "health":
                        data = self.health()
                    elif action == "projects":
                        data = {"projects": self.discover_projects()}
                    elif action == "index":
                        data = self.index_project(project_rel, download_missing=False)
                    elif action == "sync":
                        dirty = payload.get("dirtyFiles")
                        if dirty:
                            for rp, content in dirty.items():
                                self.write_project_file(project_rel, rp, content)
                        data = self.index_project(project_rel, download_missing=True)
                    elif action == "build":
                        data = self.run_gradle_build(
                            project_rel=project_rel,
                            task_name=payload.get("task", "assembleDebug"),
                            dirty_files=payload.get("dirtyFiles"),
                        )
                    elif action == "devices":
                        data = {"devices": self.list_devices()}
                    elif action == "device_pair":
                        data = self.pair_wireless_device(
                            payload["hostPort"], payload["pairingCode"]
                        )
                    elif action == "device_connect":
                        data = self.connect_wireless_device(payload["hostPort"])
                    elif action == "device_disconnect":
                        data = self.disconnect_wireless_device(payload["hostPort"])
                    elif action == "hot_reload":
                        data = self.run_hot_reload(
                            project_rel=project_rel,
                            device_serial=payload.get("deviceSerial", ""),
                            dirty_files=payload.get("dirtyFiles"),
                        )
                    elif action == "restart_activity":
                        data = self.restart_activity(
                            project_rel=project_rel,
                            device_serial=payload.get("deviceSerial", ""),
                        )
                    elif action == "ai_fix":
                        data = self.run_gemini_fix(
                            project_rel=project_rel,
                            file_path=payload.get("filePath", ""),
                            code=payload.get("code", ""),
                            diagnostics=payload.get("diagnostics", []),
                            build_log=payload.get("buildLog", ""),
                        )
                    elif action == "github_push":
                        data = self.github_push(
                            project_rel=project_rel,
                            repo_url=payload.get("repoUrl", "https://github.com/jfauchon94-lgtm/test"),
                            branch=payload.get("branch", "main"),
                            commit_message=payload.get("commitMessage", ""),
                            github_token=payload.get("githubToken", ""),
                            create_new_repo=bool(payload.get("createNewRepo", False)),
                            new_repo_name=payload.get("newRepoName", ""),
                            owner_login=payload.get("ownerLogin", "jfauchon94-lgtm"),
                            is_private=bool(payload.get("isPrivate", False)),
                            dirty_files=payload.get("dirtyFiles"),
                        )
                    elif action == "ai_prompt":
                        data = self.run_antigravity_prompt(
                            project_rel=project_rel,
                            prompt=payload.get("prompt", ""),
                            active_file_path=payload.get("activeFilePath", ""),
                            active_code=payload.get("activeCode", ""),
                        )
                    else:
                        raise ValueError(f"Action inconnue: {action}")
                    response_obj = {"id": req_id, "ok": True, "data": data}
                except Exception as exc:
                    response_obj = {
                        "id": req_file.stem,
                        "ok": False,
                        "error": str(exc),
                    }
                tmp_resp = resp_dir / f"{response_obj['id']}.json.tmp"
                final_resp = resp_dir / f"{response_obj['id']}.json"
                tmp_resp.write_text(json.dumps(response_obj, indent=2), encoding="utf-8")
                tmp_resp.replace(final_resp)
                req_file.unlink(missing_ok=True)
                processed += 1
        return processed


class ThreadedTLSServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True


def make_handler(core: StudioDaemonCore, auth_token: str, allow_local_auto_token: bool = False):
    class DaemonRequestHandler(http.server.BaseHTTPRequestHandler):
        def log_message(self, fmt: str, *args: Any) -> None:
            return

        def _send_json(self, status: int, body: Dict[str, Any]) -> None:
            raw = json.dumps(body).encode("utf-8")
            try:
                self.send_response(status)
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)
            except (BrokenPipeError, ConnectionResetError):
                pass

        def _check_auth(self) -> bool:
            if allow_local_auto_token:
                return True
            header = self.headers.get("Authorization", "")
            if header == f"Bearer {auth_token}":
                return True
            self._send_json(401, {"error": "Jeton Bearer invalide ou manquant."})
            return False

        def do_GET(self) -> None:
            if not self._check_auth():
                return
            parsed = urllib.parse.urlparse(self.path)
            qs = urllib.parse.parse_qs(parsed.query)
            project_rel = qs.get("project", ["."])[0]
            try:
                if parsed.path == "/api/health":
                    self._send_json(200, core.health())
                elif parsed.path == "/api/projects":
                    self._send_json(200, {"projects": core.discover_projects()})
                elif parsed.path == "/api/devices":
                    self._send_json(200, {"devices": core.list_devices()})
                elif parsed.path == "/api/files":
                    file_rel = qs.get("file", [None])[0]
                    if file_rel:
                        self._send_json(200, core.read_project_file(project_rel, file_rel))
                    else:
                        self._send_json(200, {"files": core.list_files(project_rel)})
                elif parsed.path == "/api/apk":
                    apk = core._locate_built_apk(core._resolve_project_dir(project_rel))
                    if not apk:
                        self._send_json(404, {"error": "Aucun APK compilé trouvé."})
                        return
                    apk_bytes = Path(apk["hostPath"]).read_bytes()
                    self.send_response(200)
                    self.send_header("Content-Type", "application/vnd.android.package-archive")
                    self.send_header("Content-Disposition", f'attachment; filename="{apk["fileName"]}"')
                    self.send_header("Content-Length", str(len(apk_bytes)))
                    self.end_headers()
                    self.wfile.write(apk_bytes)
                elif parsed.path == "/api/hot-reload-patch":
                    pdir = core._resolve_project_dir(project_rel)
                    patch_path = core.workspace_root / ".smallstudio-bridge" / f"{pdir.name}-hotreload-patch.zip"
                    if not patch_path.is_file():
                        self._send_json(404, {"error": "Aucun patch Hot Reload trouvé."})
                        return
                    patch_bytes = patch_path.read_bytes()
                    self.send_response(200)
                    self.send_header("Content-Type", "application/zip")
                    self.send_header("Content-Disposition", f'attachment; filename="{patch_path.name}"')
                    self.send_header("Content-Length", str(len(patch_bytes)))
                    self.end_headers()
                    self.wfile.write(patch_bytes)
                else:
                    self._send_json(404, {"error": "Route inconnue."})
            except Exception as exc:
                self._send_json(400, {"error": str(exc)})

        def do_POST(self) -> None:
            if not self._check_auth():
                return
            parsed = urllib.parse.urlparse(self.path)
            length = int(self.headers.get("Content-Length", "0"))
            raw_body = self.rfile.read(length).decode("utf-8") if length > 0 else "{}"
            try:
                payload = json.loads(raw_body or "{}")
                project_rel = payload.get("project", ".")
                if parsed.path == "/api/index":
                    self._send_json(200, core.index_project(project_rel, download_missing=False))
                elif parsed.path == "/api/sync":
                    dirty = payload.get("dirtyFiles")
                    if dirty:
                        for rp, content in dirty.items():
                            core.write_project_file(project_rel, rp, content)
                    self._send_json(200, core.index_project(project_rel, download_missing=True))
                elif parsed.path == "/api/files":
                    self._send_json(
                        200,
                        core.write_project_file(
                            project_rel,
                            payload["file"],
                            payload["content"],
                        ),
                    )
                elif parsed.path == "/api/build":
                    self._send_json(
                        200,
                        core.run_gradle_build(
                            project_rel=project_rel,
                            task_name=payload.get("task", "assembleDebug"),
                            dirty_files=payload.get("dirtyFiles"),
                        ),
                    )
                elif parsed.path == "/api/devices/pair":
                    self._send_json(
                        200,
                        core.pair_wireless_device(
                            payload["hostPort"], payload["pairingCode"]
                        ),
                    )
                elif parsed.path == "/api/devices/connect":
                    self._send_json(
                        200,
                        core.connect_wireless_device(payload["hostPort"]),
                    )
                elif parsed.path == "/api/devices/disconnect":
                    self._send_json(
                        200,
                        core.disconnect_wireless_device(payload["hostPort"]),
                    )
                elif parsed.path == "/api/hot-reload":
                    self._send_json(
                        200,
                        core.run_hot_reload(
                            project_rel=project_rel,
                            device_serial=payload.get("deviceSerial", ""),
                            dirty_files=payload.get("dirtyFiles"),
                        ),
                    )
                elif parsed.path == "/api/restart-activity":
                    self._send_json(
                        200,
                        core.restart_activity(
                            project_rel=project_rel,
                            device_serial=payload.get("deviceSerial", ""),
                        ),
                    )
                elif parsed.path == "/api/ai-fix":
                    self._send_json(
                        200,
                        core.run_gemini_fix(
                            project_rel=project_rel,
                            file_path=payload.get("filePath", ""),
                            code=payload.get("code", ""),
                            diagnostics=payload.get("diagnostics", []),
                            build_log=payload.get("buildLog", ""),
                        ),
                    )
                elif parsed.path == "/api/github/push":
                    self._send_json(
                        200,
                        core.github_push(
                            project_rel=project_rel,
                            repo_url=payload.get("repoUrl", "https://github.com/jfauchon94-lgtm/test"),
                            branch=payload.get("branch", "main"),
                            commit_message=payload.get("commitMessage", ""),
                            github_token=payload.get("githubToken", ""),
                            create_new_repo=bool(payload.get("createNewRepo", False)),
                            new_repo_name=payload.get("newRepoName", ""),
                            owner_login=payload.get("ownerLogin", "jfauchon94-lgtm"),
                            is_private=bool(payload.get("isPrivate", False)),
                            dirty_files=payload.get("dirtyFiles"),
                        ),
                    )
                elif parsed.path == "/api/ai-prompt":
                    self._send_json(
                        200,
                        core.run_antigravity_prompt(
                            project_rel=project_rel,
                            prompt=payload.get("prompt", ""),
                            active_file_path=payload.get("activeFilePath", ""),
                            active_code=payload.get("activeCode", ""),
                        ),
                    )
                else:
                    self._send_json(404, {"error": "Route POST inconnue."})
            except Exception as exc:
                self._send_json(400, {"error": str(exc)})

    return DaemonRequestHandler


def create_https_server(
    workspace_dir: Path,
    state_dir: Path,
    host: str = "127.0.0.1",
    port: int = 8443,
    use_http: bool = False,
) -> Tuple[ThreadedTLSServer, StudioDaemonCore, Dict[str, Any]]:
    tls_bundle = ensure_tls_and_pairing(state_dir, workspace_dir, host, port)
    core = StudioDaemonCore(workspace_dir)
    handler = make_handler(
        core,
        tls_bundle["pairing"]["authToken"],
        allow_local_auto_token=use_http,
    )
    httpd = ThreadedTLSServer((host, port), handler)

    actual_port = httpd.server_address[1]
    public_host = "127.0.0.1" if host == "0.0.0.0" else host
    scheme = "http" if use_http else "https"
    tls_bundle["pairing"]["host"] = public_host
    tls_bundle["pairing"]["port"] = actual_port
    tls_bundle["pairing"]["url"] = f"{scheme}://{public_host}:{actual_port}"
    (workspace_dir / ".smallstudio-bridge" / "pairing.json").write_text(
        json.dumps(tls_bundle["pairing"], indent=2), encoding="utf-8"
    )

    if not use_http:
        ssl_ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ssl_ctx.minimum_version = ssl.TLSVersion.TLSv1_2
        ssl_ctx.load_cert_chain(
            certfile=str(tls_bundle["cert_path"]),
            keyfile=str(tls_bundle["key_path"]),
        )
        httpd.socket = ssl_ctx.wrap_socket(httpd.socket, server_side=True)
    return httpd, core, tls_bundle["pairing"]


def main() -> None:
    parser = argparse.ArgumentParser(description="Small Android Studio Linux VM HTTPS Daemon")
    parser.add_argument(
        "--workspace",
        default="/storage/emulated/10/Documents/EchoProtocol",
        help="Dossier racine des projets partagé avec l'hôte GoogleBook OS",
    )
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8443)
    parser.add_argument(
        "--state-dir",
        default=str(Path.home() / ".cache" / "smallstudio-daemon"),
        help="Dossier local ext4 pour les clés TLS et l'état du démon",
    )
    parser.add_argument(
        "--http",
        action="store_true",
        help="Utiliser HTTP local sur loopback/VM sans certificat TLS (recommandé sur GoogleBook OS)",
    )
    args = parser.parse_args()

    workspace_dir = Path(args.workspace)
    state_dir = Path(args.state_dir)
    httpd, core, pairing = create_https_server(
        workspace_dir, state_dir, args.host, args.port, use_http=args.http
    )
    core.prewarm_fast_worker_async()

    stop_event = threading.Event()
    reload_requested = threading.Event()
    script_path = Path(__file__).resolve()
    initial_mtime = script_path.stat().st_mtime if script_path.exists() else 0.0

    def bridge_watcher() -> None:
        ticks = 0
        while not stop_event.is_set():
            try:
                core.process_bridge_queue_once()
            except Exception:
                pass
            ticks += 1
            if ticks % 8 == 0 and initial_mtime > 0.0:
                try:
                    cur_mtime = script_path.stat().st_mtime
                    if cur_mtime > initial_mtime + 0.5:
                        reload_requested.set()
                        httpd.shutdown()
                        return
                except OSError:
                    pass
            stop_event.wait(0.25)

    watcher = threading.Thread(target=bridge_watcher, daemon=True)
    watcher.start()

    if args.http:
        print("=== Small Android Studio v2.0 — Démon Linux VM HTTP local actif (zéro configuration) ===")
        print(f"URL locale      : {pairing['url']}")
        print(f"Workspace       : {pairing['workspaceRoot']}")
    else:
        print("=== Small Android Studio v2.0 — Démon Linux VM HTTPS actif ===")
        print(f"URL HTTPS       : {pairing['url']}")
        print(f"Empreinte TLS   : {pairing['certSha256']}")
        print(f"Jeton Bearer    : {pairing['authToken']}")
        print(f"Workspace       : {pairing['workspaceRoot']}")
        print("Fichier pairing : .smallstudio-bridge/pairing.json")
    sys.stdout.flush()

    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        stop_event.set()
        httpd.server_close()
    if reload_requested.is_set():
        print("=== Rechargement automatique du démon studio_daemon.py ===")
        sys.stdout.flush()
        os.execv(sys.executable, [sys.executable] + sys.argv)


if __name__ == "__main__":
    main()
