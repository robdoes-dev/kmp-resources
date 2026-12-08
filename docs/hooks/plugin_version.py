"""MkDocs hook: replaces the `<version>` placeholder in code blocks with the plugin version of this branch.

The version is `pluginVersion` from gradle.properties, the version the release workflow publishes. It is the same
version that README.md and docs/getting-started.md spell out (a release PR updates them, `DocsVersionTest` checks
it), so every snippet on the site shows one version: the current pre-release on staging, the release on main.
"""
import re
from pathlib import Path

_VERSION = None


def on_config(config):
    global _VERSION
    properties = Path(config["config_file_path"]).parent / "gradle.properties"
    match = re.search(r"(?m)^pluginVersion=(\S+)\s*$", properties.read_text(encoding="utf-8"))
    if match is None:
        raise ValueError("gradle.properties has no pluginVersion")
    _VERSION = match.group(1)
    return config


def on_page_markdown(markdown, **kwargs):
    return markdown.replace('version "<version>"', f'version "{_VERSION}"')
