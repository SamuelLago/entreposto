#!/usr/bin/env python3
import base64
import datetime
import hashlib
import hmac
import json
import time

import evaluate as e

run = (
    datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    + "-security"
)
e.OUT = e.ROOT / "evidence" / run
e.OUT.mkdir(parents=True)
e.write("provenance", e.snapshot())
e.login()
results = []


def record(name, data):
    results.append({"case": name, "status": "PASSED", "observed": data})
    e.write("summary", results)


record("ANONYMOUS_DENIED", e.api("GET", "/api/catalog", who=None, expected=(401,)))
record(
    "INVALID_PASSWORD",
    e.api(
        "POST",
        "/api/auth/login",
        {"email": "admin@example.test", "password": "senha-incorreta"},
        who=None,
        expected=(401,),
    ),
)
config = dict(
    x.split("=", 1) for x in (e.ROOT / ".local/config.env").read_text().splitlines()
)


def enc(value):
    return (
        base64.urlsafe_b64encode(json.dumps(value, separators=(",", ":")).encode())
        .rstrip(b"=")
        .decode()
    )


for case, change, alg in [
    ("WRONG_ISSUER", {"iss": "another"}, "HS256"),
    ("WRONG_AUDIENCE", {"aud": "catalog"}, "HS256"),
    ("EXPIRED", {"exp": int(time.time()) - 1}, "HS256"),
    ("UNSUPPORTED_ALGORITHM", {}, "none"),
]:
    now = int(time.time())
    claims = {
        "sub": "admin",
        "org": "admin",
        "name": "Laboratório",
        "role": "ADMIN",
        "iss": "b2b-local",
        "aud": "b2b-api",
        "iat": now,
        "exp": now + 60,
        **change,
    }
    msg = enc({"alg": alg, "typ": "JWT"}) + "." + enc(claims)
    signature = (
        base64.urlsafe_b64encode(
            hmac.new(
                config["JWT_SECRET"].encode(), msg.encode(), hashlib.sha256
            ).digest()
        )
        .rstrip(b"=")
        .decode()
    )
    e.TOKENS["negative"] = msg + "." + signature
    record(case, e.api("GET", "/api/catalog", who="negative", expected=(401,)))
a = e.fixture()[1][0]
b = e.fixture()[1][0]
first, second = sorted([a, b], key=lambda x: x["id"])
csv = (
    "sku,physical,source_version\n" + first["sku"] + ",20,2\n" + second["sku"] + ",99,1"
)
batch = e.api(
    "POST",
    "/stock/api/catalog/imports/preview",
    {"supplier_id": "supplier-1", "csv": csv},
)
assert batch["errors"] == []
conflict = e.api(
    "POST", "/stock/api/catalog/imports/" + batch["id"] + "/apply", expected=(409,)
)
assert (
    e.stock(first["id"])["source_version"] == 1
    and e.stock(first["id"])["physical"] == 10
)
ev = e.evidence(first["id"])
assert len(ev["catalog"]["outbox"]) == 1
record(
    "CSV_ROLLBACK_AFTER_VALID_LINE",
    {
        "preview": batch,
        "conflict": conflict,
        "first_offer": e.stock(first["id"]),
        "evidence": ev,
    },
)
stores = e.api("GET", "/api/storefronts")
store = next(s for s in stores if s["supplier_id"] == "supplier-1")
body = {k: store[k] for k in ["title", "description", "color"]}
body["title"] = "Ateliê Norte — ensaio de personalização"
updated = e.api("PUT", "/api/storefronts/supplier-1", body, who="supplier")
assert updated["title"] == body["title"]
e.api("PUT", "/api/storefronts/supplier-1", body, who="supplier2", expected=(403,))
e.api(
    "PUT",
    "/api/storefronts/supplier-1",
    {k: store[k] for k in ["title", "description", "color"]},
    who="supplier",
)
record("STOREFRONT_SCOPE_AND_PERSONALIZATION", updated)
print("Segurança e rollback de importação: 8 verificações aprovadas", flush=True)
