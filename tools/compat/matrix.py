#!/usr/bin/env python3
"""
Compatibility matrix: builds samples/demo with different Gradle / AGP / Kotlin / Compose Multiplatform versions.

For every combination the demo is copied to build/compat/<name>/, versions and plugin setup are patched, and
  ./gradlew kmpResourcesCheck kmpResourcesSync assemble --configuration-cache
runs, followed by a second kmpResourcesSync that must not rewrite anything. The result table is printed and written
to build/compat/RESULTS.md.

Requires the plugin in mavenLocal (./gradlew publishToMavenLocal) and a JDK 21 (JAVA_HOME or /usr/libexec/java_home).

Usage:  python3 tools/compat/matrix.py [combination-name ...]
"""
import os
import re
import shutil
import subprocess
import sys
import time

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
DEMO = os.path.join(ROOT, "samples", "demo")
OUT = os.path.join(ROOT, "build", "compat")

# name, gradle, agp, kotlin, compose multiplatform, compileSdk, expected to work
COMBINATIONS = [
    ("latest", "9.6.1", "9.5.1", "2.4.20", "1.13.0", 37, True),
    ("cmp1.12", "9.6.1", "9.5.1", "2.4.20", "1.12.2", 37, True),
    ("agp8.13", "8.14.3", "8.13.2", "2.2.21", "1.9.3", 35, True),
    ("agp8.7", "8.11.1", "8.7.3", "2.1.21", "1.8.2", 35, True),
    ("minimum", "8.8", "8.5.2", "2.0.21", "1.7.3", 35, True),
    ("below-minimum", "8.7", "8.5.2", "2.0.21", "1.7.3", 35, False),
]


def java_home():
    if os.environ.get("JAVA_HOME_21"):
        return os.environ["JAVA_HOME_21"]
    return subprocess.run(["/usr/libexec/java_home", "-v", "21"], capture_output=True, text=True, check=True).stdout.strip()


def patch(dir, gradle, agp, kotlin, cmp, sdk):
    def edit(path, fn):
        p = os.path.join(dir, path)
        with open(p, encoding="utf-8") as f:
            s = f.read()
        with open(p, "w", encoding="utf-8") as f:
            f.write(fn(s))

    agp8 = agp.startswith("8.")

    def toml(s):
        s = re.sub(r'(?m)^agp = ".*"$', f'agp = "{agp}"', s)
        s = re.sub(r'(?m)^kotlin = ".*"$', f'kotlin = "{kotlin}"', s)
        s = re.sub(r'(?m)^composeMultiplatform = ".*"$', f'composeMultiplatform = "{cmp}"', s)
        s = re.sub(r'(?m)^android-compile-sdk = ".*"$', f'android-compile-sdk = "{sdk}"', s)
        if agp8 and "kotlin-android" not in s:
            s = s.replace("[plugins]\n", '[plugins]\nkotlin-android = { id = "org.jetbrains.kotlin.android", version.ref = "kotlin" }\n')
        return s

    edit("gradle/libs.versions.toml", toml)
    edit("gradle/wrapper/gradle-wrapper.properties",
         lambda s: re.sub(r"distributionUrl=.*", f"distributionUrl=https\\://services.gradle.org/distributions/gradle-{gradle}-bin.zip", s))
    # The foojay resolver is not needed (JDK 21 is installed) and its newest version requires a newer Gradle.
    edit("settings.gradle.kts", lambda s: re.sub(r'\s*id\("org.gradle.toolchains.foojay-resolver-convention"\) version "[^"]+"', "", s))
    if tuple(int(p) for p in cmp.split("-")[0].split(".")[:2]) < (1, 12):
        # composeRuntimeCheck holds hand-written values-b+… folders, which Compose reads only since 1.12.0.
        edit("settings.gradle.kts", lambda s: s.replace('include(":composeRuntimeCheck")', ""))
    if agp8:
        # AGP 8 has no built-in Kotlin: the Android module needs the Kotlin Android plugin.
        edit("build.gradle.kts", lambda s: s.replace("    alias(libs.plugins.android.application) apply false\n",
                                                     "    alias(libs.plugins.android.application) apply false\n    alias(libs.plugins.kotlin.android) apply false\n"))
        edit("androidApp/build.gradle.kts", lambda s: s.replace("    alias(libs.plugins.android.application)\n",
                                                                 "    alias(libs.plugins.android.application)\n    alias(libs.plugins.kotlin.android)\n"))


def run(dir, args, env):
    started = time.time()
    proc = subprocess.run(["./gradlew", "--console=plain", "--no-daemon", *args], cwd=dir, env=env, capture_output=True, text=True)
    return proc.returncode, proc.stdout + proc.stderr, time.time() - started


def first_error(output):
    for marker in ("What went wrong:", "e: ", "error:"):
        i = output.find(marker)
        if i >= 0:
            return " ".join(output[i:i + 400].split())[:300]
    return " ".join(output[-300:].split())


def main():
    wanted = set(sys.argv[1:])
    env = dict(os.environ, JAVA_HOME=java_home())
    os.makedirs(OUT, exist_ok=True)
    rows = []
    for name, gradle, agp, kotlin, cmp, sdk, expected in COMBINATIONS:
        if wanted and name not in wanted:
            continue
        dir = os.path.join(OUT, name)
        shutil.rmtree(dir, ignore_errors=True)
        shutil.copytree(DEMO, dir, ignore=shutil.ignore_patterns("build", ".gradle", ".kotlin", ".idea"))
        patch(dir, gradle, agp, kotlin, cmp, sdk)
        print(f"== {name}: Gradle {gradle}, AGP {agp}, Kotlin {kotlin}, CMP {cmp}", flush=True)
        code, output, seconds = run(dir, ["kmpResourcesCheck", "kmpResourcesSync", "assemble", "--configuration-cache"], env)
        with open(os.path.join(OUT, f"{name}.log"), "w", encoding="utf-8") as f:
            f.write(output)
        note = ""
        if code == 0:
            code2, output2, _ = run(dir, ["kmpResourcesSync", "--configuration-cache"], env)
            rewritten = "KMP Resources: wrote" in output2
            ok = code2 == 0 and not rewritten
            note = "second sync rewrote files" if rewritten else ("" if code2 == 0 else first_error(output2))
        else:
            ok = False
            note = first_error(output)
        status = "pass" if ok else "fail"
        verdict = "as expected" if ok == expected else "UNEXPECTED"
        print(f"   {status} ({verdict}) in {seconds:.0f}s {note}", flush=True)
        rows.append((name, gradle, agp, kotlin, cmp, status, verdict, note))

    table = ["| Combination | Gradle | AGP | Kotlin | Compose MP | Result | Note |", "|---|---|---|---|---|---|---|"]
    for name, gradle, agp, kotlin, cmp, status, verdict, note in rows:
        table.append(f"| {name} | {gradle} | {agp} | {kotlin} | {cmp} | {status} ({verdict}) | {note.replace('|', '/')} |")
    with open(os.path.join(OUT, "RESULTS.md"), "w", encoding="utf-8") as f:
        f.write("\n".join(table) + "\n")
    print("\n".join(table))


if __name__ == "__main__":
    main()
