#!/usr/bin/env python3
"""
Checks an XLIFF 1.2 file written by `kmpResourcesExport` against translate-toolkit, the library behind Weblate and
Pootle (https://github.com/translate/translate).

Usage:
    translate_toolkit_roundtrip.py <exported.xlf> <output-dir>

The script
  1. reads the file the way Weblate's two XLIFF 1.2 formats do: `factory.getobject` / `xliff.xlifffile` ("XLIFF 1.2
     translation file", every <trans-unit> is a unit) and `poxliff.PoXliffFile` ("XLIFF 1.2 with gettext
     extensions", a <group restype="x-gettext-plurals"> is one plural unit with a multistring source),
  2. compares what the toolkit sees with the raw XML (stdlib ElementTree): every unit, every plural group as a
     plural unit with all forms in file order, notes and translate="no",
  3. fills every translatable target through the toolkit API with fill_target() and saves the result as
     `<output-dir>/plain.xlf` and `<output-dir>/poxliff.xlf`,
  4. runs the toolkit's own converters xliff2po and po2xliff and writes `<output-dir>/converted.po` and
     `<output-dir>/po2xliff.xlf`. This is not a usable round trip for our files: xliff2po reads them as plain
     XLIFF (datatype is not "po"), so plural forms become separate msgids and forms with the same source are
     merged, and po2xliff writes new numeric ids without resname. The observations are printed, not asserted.
  5. sets workflow states through the toolkit API (STATE_ACTIONS: fuzzy, review needed, target = source) and writes
     `<output-dir>/states.xlf`, so the test can check which of these targets the import applies.

Setup: python3 -m venv .venv && .venv/bin/pip install -r tools/xliff-check/requirements.txt

Every observation is printed to stdout as one tab-separated line (see emit()); values are JSON strings so newlines
and tabs survive. The JUnit test KMP Resources runs this from (TranslateToolkitCompatibilityTest) checks these lines
against the catalog and imports the written files. Exit code 0 means every check in this script passed; a failed
check raises AssertionError (exit code 1).
"""

import io
import json
import os
import re
import sys
import xml.etree.ElementTree as ET

from translate.convert.po2xliff import po2xliff
from translate.convert.xliff2po import xliff2po
from translate.misc.multistring import multistring
from translate.storage import factory, po, poxliff, xliff

NS = "{urn:oasis:names:tc:xliff:document:1.2}"
PLURAL_RESTYPE = "x-gettext-plurals"
PLACEHOLDER = re.compile(r"%\d+\$[sd]")

# What write_states() does per resname; TranslateToolkitCompatibilityTest checks the import of the result.
STATE_ACTIONS = {
    "save": "fuzzy",
    ":feature:auth/greeting": "review",
    ":feature:auth/days[0]": "identical",
    ":feature:auth/days[1]": "identical",
    ":feature:auth/days[2]": "identical",
}


def fill_target(key, source):
    """
    The translation written for the unit [key] with [source]. Contains every character that is easy to get wrong
    (quotes, markup characters, newline, emoji) plus the positional placeholders of the source, so the import's
    format check passes. TranslateToolkitCompatibilityTest.fillTarget implements the same rule.
    """
    placeholders = " ".join(PLACEHOLDER.findall(source))
    return f"T[{key}] it's \"quoted\" <b> & </b> 😀\nline 2 {placeholders}"


def emit(kind, *values):
    """Prints one observation: the kind, then every value as a JSON string, tab-separated."""
    print("\t".join([kind] + [json.dumps(v, ensure_ascii=False) for v in values]))


def local_id(unit):
    """The unit id without the `<file original>` prefix translate-toolkit adds in getid()."""
    return unit.xmlelement.get("id")


def resname(unit):
    return unit.xmlelement.get("resname")


def raw_view(path):
    """What the file contains, read with the standard library only (independent of translate-toolkit)."""
    root = ET.parse(path).getroot()
    units, groups = [], []
    for group in root.iter(f"{NS}group"):
        children = [u.get("resname") for u in group.findall(f"{NS}trans-unit")]
        groups.append((group.get("resname"), group.get("restype"), group.get("translate"), children))
    for unit in root.iter(f"{NS}trans-unit"):
        target = unit.find(f"{NS}target")
        units.append({
            "resname": unit.get("resname"),
            "id": unit.get("id"),
            "translate": unit.get("translate") != "no",
            "notes": [n.text or "" for n in unit.findall(f"{NS}note")],
            "has_target": target is not None,
        })
    return units, groups


def check_plain(path, raw_units, out_path):
    """Weblate's "XLIFF 1.2 translation file": factory.getobject returns xliff.xlifffile, one unit per <trans-unit>."""
    store = factory.getobject(path)
    assert type(store) is xliff.xlifffile, f"factory.getobject returned {type(store)}"
    emit("PLAIN_CLASS", type(store).__module__ + "." + type(store).__name__)
    units = store.units
    assert [resname(u) for u in units] == [u["resname"] for u in raw_units], "units differ from the raw XML"
    for unit, raw in zip(units, raw_units):
        assert local_id(unit) == raw["id"]
        assert unit.getid().endswith(raw["id"]), unit.getid()
        assert not unit.hasplural(), f"{raw['resname']} is plural in plain mode"
        assert unit.istranslatable() == raw["translate"], raw["resname"]
        assert unit.getnotes() == "\n".join(raw["notes"]), (unit.getnotes(), raw["notes"])
        emit("PLAIN_UNIT", resname(unit), unit.source, unit.istranslatable(), unit.getnotes())
        # The workflow state as the toolkit reads it from state/approved, before anything is changed.
        emit("PLAIN_STATE", resname(unit), unit.isfuzzy(), unit.istranslated(), unit.isapproved())
        if unit.istranslatable():
            unit.target = fill_target(resname(unit), unit.source)
        else:
            assert unit.target is None or unit.target == "", f"{raw['resname']}: translate=no unit has a target"
    with open(out_path, "wb") as f:
        store.serialize(f)
    # Read back: the toolkit returns what it wrote.
    again = xliff.xlifffile.parsefile(out_path)
    for unit in again.units:
        if unit.istranslatable():
            assert unit.target == fill_target(resname(unit), unit.source), resname(unit)


def check_poxliff(path, raw_units, raw_groups, out_path):
    """Weblate's "XLIFF 1.2 with gettext extensions": PoXliffFile, a plural group is one unit with plural forms."""
    with open(path, "rb") as f:
        store = poxliff.PoXliffFile.parsefile(f)
    plural_groups = {name: children for name, restype, _, children in raw_groups if restype == PLURAL_RESTYPE}
    plural_children = {child for children in plural_groups.values() for child in children}
    expected = []  # The toolkit's unit stream: plural groups replace their first child, other units stay.
    for raw in raw_units:
        if raw["resname"] in plural_children:
            group = next(name for name, children in plural_groups.items() if raw["resname"] in children)
            if plural_groups[group][0] == raw["resname"]:
                expected.append(("plural", group))
        else:
            expected.append(("unit", raw["resname"]))
    seen = [("plural" if u.hasplural() else "unit", resname(u)) for u in store.units]
    assert seen == expected, f"poxliff unit stream {seen} != {expected}"

    raw_by_name = {u["resname"]: u for u in raw_units}
    for unit in store.units:
        if unit.hasplural():
            children = plural_groups[resname(unit)]
            assert isinstance(unit.source, multistring)
            assert [resname(u) for u in unit.units] == children
            assert unit.source.strings == [u.source for u in unit.units]
            translatable = all(raw_by_name[c]["translate"] for c in children)
            assert unit.istranslatable() == translatable, resname(unit)
            # Notes of the child units are collected on the group (iterdescendants), duplicates removed.
            notes = list(dict.fromkeys(n for c in children for n in raw_by_name[c]["notes"]))
            assert unit.getnotes() == "\n".join(notes), (unit.getnotes(), notes)
            emit("PO_PLURAL", resname(unit), unit.istranslatable(), unit.getnotes(), *unit.source.strings)
            emit("PO_PLURAL_CHILDREN", resname(unit), *children)
            if unit.istranslatable():
                unit.target = multistring([fill_target(resname(u), u.source) for u in unit.units])
        else:
            raw = raw_by_name[resname(unit)]
            assert unit.istranslatable() == raw["translate"]
            assert unit.getnotes() == "\n".join(raw["notes"])
            emit("PO_UNIT", resname(unit), unit.source, unit.istranslatable(), unit.getnotes())
            if unit.istranslatable():
                unit.target = fill_target(resname(unit), unit.source)
    with open(out_path, "wb") as f:
        store.serialize(f)
    with open(out_path, "rb") as f:
        again = poxliff.PoXliffFile.parsefile(f)
    for unit in again.units:
        if unit.hasplural() and unit.istranslatable():
            assert unit.target.strings == [fill_target(resname(u), u.source) for u in unit.units], resname(unit)
            # The group and the children keep their ids (setid() would renumber children to `id[0]`).
            assert [resname(u) for u in unit.units] == plural_groups[resname(unit)]


def check_converters(filled_path, po_path, back_path):
    """xliff2po and po2xliff, the toolkit's own converters, on the filled plain file."""
    with open(filled_path, "rb") as f:
        po_store = xliff2po().convertstore(f.read())
    with open(po_path, "wb") as f:
        po_store.serialize(f)
    po_units = [u for u in po_store.units if not u.isheader()]
    emit("PO_COUNT", len(po_units), sum(1 for u in po_units if u.hasplural()))
    for unit in po_units:
        emit("PO_ENTRY", unit.getcontext(), str(unit.source), str(unit.target), unit.hasplural())

    with open(po_path, "rb") as f:
        reread = po.pofile(f)
    back = po2xliff().convertstore(reread)
    with open(back_path, "wb") as f:
        f.write(back)
    root = ET.fromstring(back)
    for unit in root.iter(f"{NS}trans-unit"):
        target = unit.find(f"{NS}target")
        emit("PO2XLIFF_UNIT", unit.get("id"), unit.get("resname"), unit.find(f"{NS}source").text or "",
             "" if target is None else (target.text or ""))


def write_states(path, out_path):
    """
    Applies STATE_ACTIONS through the toolkit API, the way Weblate changes a unit's state, and saves the file:
    "fuzzy" fills the target and marks it fuzzy (markfuzzy), "review" fills it and marks it as needing review
    (markreviewneeded), "identical" sets the source text as target (settarget). Prints the resulting state and
    approved attributes.
    """
    store = factory.getobject(path)
    for unit in store.units:
        action = STATE_ACTIONS.get(resname(unit))
        if action is None:
            continue
        if action == "identical":
            unit.target = unit.source
        else:
            unit.target = fill_target(resname(unit), unit.source)
            if action == "fuzzy":
                unit.markfuzzy(True)
            else:
                unit.markreviewneeded(True)
        target = unit.getlanguageNode(lang=None, index=1)
        emit("STATES_UNIT", resname(unit), action, target.get("state") or "", unit.xmlelement.get("approved") or "")
    with open(out_path, "wb") as f:
        store.serialize(f)


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    path, out_dir = sys.argv[1], sys.argv[2]
    os.makedirs(out_dir, exist_ok=True)
    import translate
    emit("VERSION", translate.__version__.sver if hasattr(translate.__version__, "sver") else str(translate.__version__))

    raw_units, raw_groups = raw_view(path)
    for name, restype, translate_attr, children in raw_groups:
        emit("RAW_GROUP", name, restype, translate_attr or "", *children)

    plain = os.path.join(out_dir, "plain.xlf")
    check_plain(path, raw_units, plain)
    check_poxliff(path, raw_units, raw_groups, os.path.join(out_dir, "poxliff.xlf"))
    check_converters(plain, os.path.join(out_dir, "converted.po"), os.path.join(out_dir, "po2xliff.xlf"))
    write_states(path, os.path.join(out_dir, "states.xlf"))
    emit("OK")


if __name__ == "__main__":
    main()
