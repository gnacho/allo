#!/usr/bin/env python3
"""A merge of two cards is one step, refused before it writes, and stays in one book (#338).

Merging moves a person's whole history from one card to another. The tests
check what a merge does today; this checks the shape that keeps it safe as the
code grows, because each of these breaks quietly:

1. `mergeDuplicates` runs inside `store.transaction`, so a crash halfway cannot
   leave the history split between a card that is gone and one that does not
   have it yet.
2. The refusal is asked before anything is written. A check moved below the
   first write would still refuse, after changing half the rows.
3. A row a server already has moves under a NEW local id (`newId()`). With the
   old one, deleting the moved row later would also take back the queued delete
   of the old row on the server, and on the file transport the old file would
   stay in the loser's folder, to come back under the loser on the next read.
4. Duplicates are looked for in the open book only, and a merge across books is
   refused. Doing it would be a move between books as well (#132, #254, #328).
5. Every refusal has words on the screen, in every language.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OCRM = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/data/Ocrm.kt"
CORE = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Duplicates.kt"
SCREEN = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/DuplicatesScreen.kt"
STRINGS = {
    "en": ROOT / "composeApp/src/commonMain/composeResources/values/strings.xml",
    "es": ROOT / "composeApp/src/commonMain/composeResources/values-es/strings.xml",
}


def body(text: str, signature: str) -> str | None:
    """One function, by its braces."""
    m = re.search(signature, text)
    if not m:
        return None
    start = text.index("{", m.end() - 1 if text[m.end() - 1] == "{" else m.end())
    depth = 0
    for i in range(start, len(text)):
        if text[i] == "{":
            depth += 1
        elif text[i] == "}":
            depth -= 1
            if depth == 0:
                return text[m.start():i + 1]
    return None


def main() -> int:
    for p in (OCRM, CORE, SCREEN):
        if not p.exists():
            print(f"CANNOT CHECK: {p.relative_to(ROOT)} is missing. If it moved, move it here too.")
            return 2
    ocrm = OCRM.read_text(encoding="utf-8")
    core = CORE.read_text(encoding="utf-8")
    screen = SCREEN.read_text(encoding="utf-8")
    problems = []

    merge = body(ocrm, r"fun mergeDuplicates\(")
    move = body(ocrm, r"private fun moveRow\(")
    find = body(ocrm, r"fun duplicates\(\)[^{]*")
    refusal = body(ocrm, r"private fun mergeRefusal\(")
    if not (merge and move and refusal):
        print("CANNOT CHECK: mergeDuplicates, moveRow or mergeRefusal is not in Ocrm.kt any more.")
        return 2

    # 1. One transaction.
    if "store.transaction" not in merge:
        problems.append("mergeDuplicates does not run inside store.transaction.")

    # 2. Refused before written.
    writes = [m.start() for m in re.finditer(r"store\.upsert|crm\.(delete|update)|contacts\.delete|moveRow\(", merge)]
    asked = merge.find("mergeRefusal(")
    if asked < 0:
        problems.append("mergeDuplicates does not ask mergeRefusal at all.")
    elif writes and min(writes) < asked:
        problems.append("mergeDuplicates writes something before asking mergeRefusal.")

    # 3. A synced row moves under a new id.
    if "newId()" not in move:
        problems.append("moveRow does not give a synced row a new local id (newId()).")
    if "crm.delete(row.localId)" not in move:
        problems.append("moveRow does not queue the delete of the old row before creating the new one.")

    # 4. One book.
    if find is None or "_book.value" not in find or "Everywhere" in find:
        problems.append("duplicates() no longer reads the open book alone.")
    if "OTHER_BOOK" not in refusal:
        problems.append("mergeRefusal no longer refuses two cards in two books.")

    # 5. Words for every refusal.
    enum = re.search(r"enum class Refusal\s*\{(.*?)\n    \}", core, re.S)
    reasons = re.findall(r"^\s*([A-Z_]+),", enum.group(1), re.M) if enum else []
    if not reasons:
        print("CANNOT CHECK: no Duplicates.Refusal enum in Duplicates.kt.")
        return 2
    for r in reasons:
        m = re.search(r"Duplicates\.Refusal\." + r + r"\s*->\s*Res\.string\.(\w+)", screen)
        if not m:
            problems.append(f"Refusal.{r} has no text on the duplicates screen.")
            continue
        for lang, path in STRINGS.items():
            if f'name="{m.group(1)}"' not in path.read_text(encoding="utf-8"):
                problems.append(f"{m.group(1)} (Refusal.{r}) is missing in {lang}.")

    if problems:
        print("check-a-merge-is-one-step: FAIL")
        for p in problems:
            print("  -", p)
        return 1
    print(f"check-a-merge-is-one-step: OK (one transaction, refused before written, {len(reasons)} refusals worded)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
