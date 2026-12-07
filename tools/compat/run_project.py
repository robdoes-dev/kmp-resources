#!/usr/bin/env python3
"""
Builds the compatibility test project (tools/compat/project) with one Gradle / AGP / Kotlin / Compose Multiplatform
combination. Used by the nightly workflow (.github/workflows/compat-nightly.yml) and locally.

The project is copied to build/compat-project/<name>/, gets the Gradle wrapper of samples/demo pointed at the
requested Gradle version, and the versions are patched in. Then, each with --configuration-cache:

  1. kmpResourcesSync                         generates XML and Compose accessors from the catalog; the zh-Hant
                                              folder values-b+zh+Hant must exist for Compose 1.12+ only
  2. kmpResourcesCheck                        must report no error
  3. assembleDebug :shared:compileKotlinJvm   real AGP/AAPT2 compiles and links the generated Android XML;
                                              the Compose module compiles against the generated accessors
  4. kmpResourcesSync                         must not rewrite any file and must reuse the configuration cache

Requires the plugin in mavenLocal (./gradlew :core:publishToMavenLocal :gradle-plugin:publishToMavenLocal),
JDK 17+ in JAVA_HOME and an Android SDK in ANDROID_HOME.

Usage:  python3 tools/compat/run_project.py --gradle 8.8 --agp 8.5.2 --kotlin 2.0.21 --cmp 1.7.3 --compile-sdk 34
        --gradle latest resolves the newest released Gradle version from services.gradle.org.
Exit code 0 if all steps passed. The full log is written to build/compat-project/<name>.log.
"""
import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
PROJECT = os.path.join(ROOT, "tools", "compat", "project")
WRAPPER_SOURCE = os.path.join(ROOT, "samples", "demo")
OUT = os.path.join(ROOT, "build", "compat-project")


def latest_gradle():
    """Newest released Gradle version (services.gradle.org/versions/current)."""
    with urllib.request.urlopen("https://services.gradle.org/versions/current", timeout=30) as response:
        return json.load(response)["version"]


def plugin_version():
    with open(os.path.join(ROOT, "gradle.properties"), encoding="utf-8") as f:
        return re.search(r"(?m)^pluginVersion=(.+)$", f.read()).group(1).strip()


def prepare(dir, gradle, agp, kotlin, cmp, sdk):
    shutil.rmtree(dir, ignore_errors=True)
    shutil.copytree(PROJECT, dir, ignore=shutil.ignore_patterns("build", ".gradle", ".kotlin", ".idea"))
    for name in ("gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties"):
        os.makedirs(os.path.dirname(os.path.join(dir, name)), exist_ok=True)
        shutil.copy2(os.path.join(WRAPPER_SOURCE, name), os.path.join(dir, name))

    def edit(path, replacements):
        """Applies (pattern, replacement) pairs; each pattern must match once, so layout changes fail loudly."""
        p = os.path.join(dir, path)
        with open(p, encoding="utf-8") as f:
            s = f.read()
        for pattern, replacement in replacements:
            s, count = re.subn(pattern, lambda _: replacement, s)
            if count != 1:
                raise SystemExit(f"{path}: '{pattern}' matched {count} times - the project no longer matches the runner")
        with open(p, "w", encoding="utf-8") as f:
            f.write(s)

    edit("gradle/libs.versions.toml", [
        (r'(?m)^agp = ".*"$', f'agp = "{agp}"'),
        (r'(?m)^kotlin = ".*"$', f'kotlin = "{kotlin}"'),
        (r'(?m)^composeMultiplatform = ".*"$', f'composeMultiplatform = "{cmp}"'),
        (r'(?m)^android-compile-sdk = ".*"$', f'android-compile-sdk = "{sdk}"'),
    ])
    edit("settings.gradle.kts", [(r'version "PLUGIN_VERSION"', f'version "{plugin_version()}"')])
    edit("gradle/wrapper/gradle-wrapper.properties", [
        (r"distributionUrl=.*", f"distributionUrl=https\\://services.gradle.org/distributions/gradle-{gradle}-bin.zip"),
    ])


def run(dir, args, log):
    started = time.time()
    proc = subprocess.run(["./gradlew", "--console=plain", "--no-daemon", "--stacktrace", *args],
                          cwd=dir, capture_output=True, text=True)
    output = proc.stdout + proc.stderr
    log.write(f"\n===== ./gradlew {' '.join(args)} (exit {proc.returncode}, {time.time() - started:.0f}s)\n{output}")
    log.flush()
    return proc.returncode, output


def first_error(output):
    for marker in ("What went wrong:", "e: ", "error:", "ERROR:"):
        i = output.find(marker)
        if i >= 0:
            return " ".join(output[i:i + 600].split())[:400]
    return " ".join(output[-400:].split())


def script_folder_problem(dir, cmp, output):
    """Checks the zh-Hant locale of the catalog: the Compose module gets values-b+zh+Hant only with Compose 1.12+
    (older Compose stops the build on that folder), the Android app always. Returns a failure text or None."""
    compose_folder = os.path.join(dir, "shared", "src", "commonMain", "composeResources", "values-b+zh+Hant", "strings.xml")
    android_folder = os.path.join(dir, "androidApp", "src", "main", "res", "values-b+zh+Hant", "strings.xml")
    major, minor = (int(part) for part in re.match(r"(\d+)\.(\d+)", cmp).groups())
    if not os.path.isfile(android_folder):
        return f"no {android_folder}"
    if (major, minor) >= (1, 12):
        return None if os.path.isfile(compose_folder) else f"Compose {cmp} must get {compose_folder}"
    if os.path.exists(compose_folder):
        return f"Compose {cmp} must not get {compose_folder}"
    if "update to Compose 1.12+" not in output:
        return f"no warning about the skipped zh-Hant locale for Compose {cmp}"
    return None


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--gradle", required=True)
    parser.add_argument("--agp", required=True)
    parser.add_argument("--kotlin", required=True)
    parser.add_argument("--cmp", required=True)
    parser.add_argument("--compile-sdk", required=True)
    parser.add_argument("--name", help="directory name below build/compat-project (default: gradle-<version>)")
    a = parser.parse_args()

    gradle = latest_gradle() if a.gradle == "latest" else a.gradle
    name = a.name or f"gradle-{gradle}"
    dir = os.path.join(OUT, name)
    os.makedirs(OUT, exist_ok=True)
    prepare(dir, gradle, a.agp, a.kotlin, a.cmp, a.compile_sdk)
    print(f"== {name}: Gradle {gradle}, AGP {a.agp}, Kotlin {a.kotlin}, Compose Multiplatform {a.cmp}, "
          f"compileSdk {a.compile_sdk}, plugin {plugin_version()}", flush=True)

    steps = [
        ("sync", ["kmpResourcesSync", "--configuration-cache"]),
        ("check", ["kmpResourcesCheck", "--configuration-cache"]),
        ("build", ["assembleDebug", ":shared:compileKotlinJvm", "--configuration-cache"]),
        ("second sync", ["kmpResourcesSync", "--configuration-cache"]),
    ]
    failure = None
    with open(os.path.join(OUT, f"{name}.log"), "w", encoding="utf-8") as log:
        for label, args in steps:
            code, output = run(dir, args, log)
            if code != 0:
                failure = f"{label} failed: {first_error(output)}"
            elif label == "sync":
                failure = script_folder_problem(dir, a.cmp, output)
            elif label == "second sync" and "KMP Resources: wrote" in output:
                failure = "second sync rewrote files"
            elif label == "second sync" and "Reusing configuration cache" not in output:
                failure = "second sync did not reuse the configuration cache"
            print(f"   {label}: {'FAIL - ' + failure if failure else 'ok'}", flush=True)
            if failure:
                break
    if failure is None:
        apk = os.path.join(dir, "androidApp", "build", "outputs", "apk", "debug", "androidApp-debug.apk")
        if not os.path.isfile(apk):
            failure = f"no APK at {apk}"
    print(f"== {name}: {'PASS' if failure is None else 'FAIL'}", flush=True)
    return 0 if failure is None else 1


if __name__ == "__main__":
    sys.exit(main())
