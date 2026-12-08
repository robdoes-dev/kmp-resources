# XLIFF fixtures

| Fixture | Repository | Path | Commit | License | Why |
|---|---|---|---|---|---|
| `symfony-resources-clean.xlf` | [symfony/symfony](https://github.com/symfony/symfony) | `src/Symfony/Component/Translation/Tests/Fixtures/resources-clean.xlf` | `3d4d3557f79b9114773855f286f85e573b019cef` | MIT | XLIFF 1.2 written by another tool: it is the expected output of Symfony's `XliffFileDumper` (`Tests/Dumper/XliffFileDumperTest.php`). Hash-like `id`s with the key in `resname`, an empty `<target>`, a CDATA target with `<` and `&`, several `<note>`s. |

The file is byte-identical to the file at the listed commit (taken 2026-12-06).
