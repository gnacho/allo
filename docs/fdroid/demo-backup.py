# Writes the made-up backup the F-Droid screenshots were taken from (#341):
# `python3 docs/fdroid/demo-backup.py en|es` -> ./allo-demo-<lang>.json,
# then More -> Restore a backup on a fresh install. Nobody in it is real.
import json, sys, time, uuid

lang = sys.argv[1]
now = int(time.time())
day = 86400
T = {
    "en": {
        "notes": ["Wants to start climbing again in spring", "Looking for a flat closer to the school"],
        "acts": ["Coffee near the office", "Long call about the move", "Lunch with the whole team", "Sent the photos from the trip"],
        "tasks": ["Return the book about Lisbon", "Send the recipe"],
        "rem": "Call about the garden",
        "bday": "Birthday",
        "org": ["Bakery Ortega", "Hospital Clínico", "Studio Vidal"],
    },
    "es": {
        "notes": ["Quiere volver a escalar en primavera", "Busca piso más cerca del colegio"],
        "acts": ["Café cerca de la oficina", "Llamada larga sobre la mudanza", "Comida con todo el equipo", "Le mandé las fotos del viaje"],
        "tasks": ["Devolver el libro de Lisboa", "Mandar la receta"],
        "rem": "Llamar por lo del huerto",
        "bday": "Cumpleaños",
        "org": ["Panadería Ortega", "Hospital Clínico", "Estudio Vidal"],
    },
}[lang]

people = [
    ("Lucía", "Moreno", "monthly", 41, None),
    ("Daniel", "Ortega", "weekly", 12, T["org"][0]),
    ("Marta", "Ibáñez", "quarterly", 20, T["org"][1]),
    ("Tomás", "Becker", "monthly", 9, None),
    ("Ana", "Ruiz", "yearly", 200, None),
    ("Carlos", "Vidal", None, None, T["org"][2]),
    ("Elena", "Navarro", "monthly", 3, None),
    ("Jorge", "Santos", None, None, None),
]
contacts, items = [], []
book = "demo"
uids = []
for i, (g, f, cad, ago, org) in enumerate(people):
    uid = str(uuid.UUID(int=i + 1))
    uids.append(uid)
    lines = ["BEGIN:VCARD", "VERSION:3.0", f"UID:{uid}", f"FN:{g} {f}", f"N:{f};{g};;;",
             f"TEL;TYPE=CELL:+34 600 1{i}0 {i}{i}{i}", f"EMAIL:{g.lower()}@example.org"]
    if org:
        lines.append(f"ORG:{org}")
    if cad:
        lines.append(f"X-ALLO-CADENCE:{cad}")
    lines.append("END:VCARD")
    contacts.append({"href": f"local:{uid}.vcf", "book": book, "etag": "", "vcard": "\r\n".join(lines) + "\r\n",
                     "dirty": False, "new": False, "deleted": False, "conflict": None})
    if ago is not None:
        items.append({"kind": "activity", "contact": uid, "ago": ago, "data": {
            "summary": T["acts"][i % 4], "kind": ["meeting", "call", "meeting", "message"][i % 4],
            "happened_at": now - ago * day}})

items += [
    {"kind": "note", "contact": uids[0], "data": {"body": T["notes"][0], "created_at": now - 30 * day}},
    {"kind": "note", "contact": uids[1], "data": {"body": T["notes"][1], "created_at": now - 5 * day}},
    {"kind": "task", "contact": uids[0], "data": {"title": T["tasks"][0], "due_at": now + 2 * day}},
    {"kind": "task", "contact": uids[3], "data": {"title": T["tasks"][1], "due_at": now + 5 * day}},
    {"kind": "activity", "contact": uids[0], "data": {"summary": T["acts"][1], "kind": "call", "happened_at": now - 90 * day}},
    {"kind": "activity", "contact": uids[0], "data": {"summary": T["acts"][3], "kind": "message", "happened_at": now - 120 * day}},
]
lt = time.localtime(now + 4 * day)
items.append({"kind": "date", "contact": uids[3], "data": {"label": T["bday"], "kind": "birthday", "month": lt.tm_mon, "day": lt.tm_mday, "year": 1988}})
lt = time.localtime(now + 9 * day)
items.append({"kind": "reminder", "contact": uids[2], "data": {"label": T["rem"], "frequency": "once", "month": lt.tm_mon, "day": lt.tm_mday, "year": lt.tm_year}})

out = []
for n, it in enumerate(items):
    out.append({"local_id": f"demo-{n}", "remote_id": None, "kind": it["kind"], "book": book, "contact": it["contact"],
                "updated_at": now, "data": it["data"]})
json.dump({"allo": 1, "exported_at": now, "contacts": contacts, "items": out, "pending": []},
          open(f"allo-demo-{lang}.json", "w"), ensure_ascii=False)
print("ok", len(contacts), len(out))
