"""MkDocs hook: replaces the `<version>` placeholder in code blocks with the latest released plugin version.

The version is the first stable `## [x.y.z]` heading of CHANGELOG.md, so pre-releases (`2.1.0-rc.1`) built from
staging never end up in the copy-paste snippets.
"""
import re
from pathlib import Path

_VERSION = None


def on_config(config):
    global _VERSION
    changelog = Path(config["config_file_path"]).parent / "CHANGELOG.md"
    match = re.search(r"(?m)^## \[(\d+\.\d+\.\d+)\]\s*$", changelog.read_text(encoding="utf-8"))
    if match is None:
        raise ValueError("CHANGELOG.md has no released version heading")
    _VERSION = match.group(1)
    return config


def on_page_markdown(markdown, **kwargs):
    markdown = markdown.replace('version "<version>"', f'version "{_VERSION}"')
    return markdown.replace(
        "Replace `<version>` with the",
        f"The snippet uses {_VERSION}, the latest release when this page was built; check the",
    )
