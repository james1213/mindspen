"""Podstawowa walidacja openapi.yaml: składnia, $ref, required vs properties, dyskryminatory,
operationId, parametry ścieżek, oraz zgodność fixtures z polami schematów rekordów.

Użycie: python api/tools/check-contract.py api   (wymaga PyYAML)
"""
import json, re, sys, pathlib
import yaml

api = pathlib.Path(sys.argv[1])
spec = yaml.safe_load((api / "openapi.yaml").read_text(encoding="utf-8"))
errors = []

def resolve(ref):
    node = spec
    for part in ref.lstrip("#/").split("/"):
        if part not in node:
            return None
        node = node[part]
    return node

def walk(node, path="$"):
    if isinstance(node, dict):
        if "$ref" in node and resolve(node["$ref"]) is None:
            errors.append(f"nierozwiązany $ref {node['$ref']} w {path}")
        for k, v in node.items():
            walk(v, f"{path}.{k}")
    elif isinstance(node, list):
        for i, v in enumerate(node):
            walk(v, f"{path}[{i}]")
walk(spec)

schemas = spec["components"]["schemas"]

def props_of(schema):
    if "$ref" in schema:
        return props_of(resolve(schema["$ref"]))
    props, req = dict(schema.get("properties", {})), set(schema.get("required", []))
    for part in schema.get("allOf", []):
        p, r = props_of(part)
        props.update(p); req |= r
    return props, req

for name, s in schemas.items():
    props, req = props_of(s)
    for r in req:
        if r not in props:
            errors.append(f"{name}: required '{r}' bez definicji")
    d = s.get("discriminator")
    if d:
        for val, ref in d["mapping"].items():
            if {"$ref": ref} not in s["oneOf"]:
                errors.append(f"{name}: mapping {val} nie ma w oneOf")
            p, _ = props_of(resolve(ref))
            if d["propertyName"] not in p:
                errors.append(f"{name}: {ref} nie ma pola {d['propertyName']}")

op_ids = []
for path, item in spec["paths"].items():
    path_params = set(re.findall(r"{(\w+)}", path))
    shared = item.get("parameters", [])
    for method, op in item.items():
        if method == "parameters":
            continue
        op_ids.append(op["operationId"])
        params = [resolve(p["$ref"]) if "$ref" in p else p for p in shared + op.get("parameters", [])]
        declared = {p["name"] for p in params if p["in"] == "path"}
        if declared != path_params:
            errors.append(f"{method.upper()} {path}: parametry ścieżki {declared} != {path_params}")
        if not op.get("responses"):
            errors.append(f"{method.upper()} {path}: brak odpowiedzi")
dups = {o for o in op_ids if op_ids.count(o) > 1}
if dups:
    errors.append(f"powtórzone operationId: {dups}")

# Fixtures: każdy rekord ma dokładnie pola ze schematu, a każda łatka tylko pola z *Patch.
record_schema = {d: resolve(r) for d, r in schemas["SyncRecord"]["discriminator"]["mapping"].items()}
patch_schema = {e: schemas[e[0].upper() + e[1:] + "Patch"] for e in ["notebook", "note", "block", "tag", "noteTag", "attachment"]}
n_records = 0
for f in sorted((api / "fixtures" / "sync").glob("*.json")):
    fx = json.loads(f.read_text(encoding="utf-8"))
    recs = list(fx["given"]["records"]) + list(fx["then"]["records"])
    for resp in fx["then"]["responses"]:
        for res in resp["results"]:
            recs += [r for r in (res.get("record"), res.get("conflictCopy")) if r]
    for r in recs:
        n_records += 1
        props, req = props_of(record_schema[r["entity"]])
        if set(r) != set(props):
            errors.append(f"{f.name}: rekord {r['entity']} pola {sorted(set(r) ^ set(props))} niezgodne ze schematem")
    for req_, resp in zip(fx["when"], fx["then"]["responses"]):
        for ch, res in zip(req_["changes"], resp["results"]):
            # Członkostwa nie zmienia się przez push — scenariusz może sprawdzać, że serwer to odrzuca
            allowed = set(patch_schema[ch["entity"]]["properties"]) if ch["entity"] in patch_schema else set()
            extra = set(ch["patch"]) - allowed
            if extra and res.get("reason") != "validation_failed":
                errors.append(f"{f.name}: łatka {ch['entity']} ma nieznane pola {extra}")

print(f"operacji: {len(op_ids)}, schematów: {len(schemas)}, rekordów w fixtures: {n_records}")
if errors:
    print("\n".join("BŁĄD: " + e for e in errors))
    sys.exit(1)
print("OK")
