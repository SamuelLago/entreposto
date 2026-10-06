#!/usr/bin/env python3
import datetime
import itertools
import time
import uuid

import evaluate as e
from load_test import internal_token

run = (
    datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    + "-extended"
)
e.OUT = e.ROOT / "evidence" / run
e.OUT.mkdir(parents=True)
e.write("provenance", e.snapshot())
e.login()
e.TOKENS["internal"] = internal_token()
results = []


def record(name, data):
    results.append({"case": name, "status": "PASSED", "observed": data})
    e.write("summary", results)
    print(name, flush=True)


def line(o, q=1):
    return {
        **{k: o[k] for k in ["price_cents", "freight_cents", "dispatch_cents"]},
        "offer_id": o["id"],
        "quantity": q,
    }


try:
    v1, a = e.fixture(suppliers=2)
    v2, b = e.fixture(suppliers=2)
    for o, price in [(a[0], 100), (a[1], 10000), (b[0], 10000), (b[1], 100)]:
        updated = e.api(
            "PUT",
            "/stock/api/catalog/offers/" + o["id"],
            {"price_cents": price, "safety": 0},
        )
        o.update(updated)
    q = e.api(
        "POST",
        "/api/quotes",
        {
            "lines": [
                {"variant_id": v1, "quantity": 1},
                {"variant_id": v2, "quantity": 1},
            ]
        },
        who="buyer",
    )
    choices = []
    for pair in itertools.product(a, b):
        suppliers = {o["supplier_id"]: o for o in pair}
        cost = sum(o["price_cents"] for o in pair) + sum(
            o["freight_cents"] + o["dispatch_cents"] for o in suppliers.values()
        )
        choices.append(cost)
    assert (
        q["result"]["total_cents"] == min(choices) and len(q["result"]["groups"]) == 2
    )
    record(
        "MULTI_SUPPLIER_ORACLE",
        {
            "independent_costs": choices,
            "quote": q,
            "order": e.settled(e.order(q)["id"]),
        },
    )
    v, offers = e.fixture()
    o = offers[0]
    oid = str(uuid.uuid4())
    released = e.api(
        "POST", "/stock/internal/reservations/" + oid + "/release", {}, who="internal"
    )
    late = e.api(
        "POST",
        "/stock/internal/reservations/" + oid,
        {"lines": [line(o)]},
        who="internal",
    )
    assert (
        released["state"] == late["state"] == "RELEASED"
        and e.stock(o["id"])["held"] == 0
    )
    record("RELEASE_BEFORE_LATE_RESERVE", {"release": released, "late_reserve": late})
    v, offers = e.fixture()
    o = offers[0]
    oid = str(uuid.uuid4())
    reserve = e.api(
        "POST",
        "/stock/internal/reservations/" + oid,
        {"lines": [line(o)]},
        who="internal",
    )
    repeat = e.api(
        "POST",
        "/stock/internal/reservations/" + oid,
        {"lines": [line(o)]},
        who="internal",
    )
    assert reserve == repeat
    e.api(
        "POST",
        "/stock/internal/reservations/" + oid,
        {"lines": [line(o, 2)]},
        who="internal",
        expected=(409,),
    )
    e.api("POST", "/stock/internal/reservations/" + oid + "/commit", {}, who="internal")
    e.api("POST", "/stock/internal/reservations/" + oid + "/commit", {}, who="internal")
    assert e.stock(o["id"])["committed"] == 1
    record("RESERVATION_COMMIT_IDEMPOTENCY", e.evidence(oid))
    v1, a = e.fixture()
    v2, b = e.fixture(stock=0)
    oid = str(uuid.uuid4())
    r = e.api(
        "POST",
        "/stock/internal/reservations/" + oid,
        {"lines": [line(a[0]), line(b[0])]},
        who="internal",
    )
    assert r["state"] == "REJECTED" and e.stock(a[0]["id"])["held"] == 0
    record("ATOMIC_CART_ROLLBACK", r)
    v, offers = e.fixture()
    o = offers[0]
    q = e.quote(v)
    e.api(
        "PUT",
        "/stock/api/catalog/offers/" + o["id"],
        {"price_cents": 9999, "safety": 0},
    )
    r = e.settled(e.order(q)["id"])
    assert r["state"] == "REJECTED"
    record("PRICE_REVALIDATION", r)
    v, offers = e.fixture()
    q = e.quote(v)
    e.fault("commercial", "before_payment", 100000)
    try:
        o = e.order(q)
        e.settled(o["id"], ("RESERVED",))
        e.api("POST", "/api/orders/" + o["id"] + "/cancel", {}, who="buyer")
        r = e.settled(o["id"])
        assert r["state"] == "CANCELLED"
        record("CANCEL_BEFORE_PAYMENT", e.evidence(o["id"]))
    finally:
        e.fault("commercial", "before_payment", 0)
    v, offers = e.fixture()
    q = e.quote(v)
    o = e.order(q)
    e.settled(o["id"])
    e.api(
        "POST", "/api/orders/" + o["id"] + "/cancel", {}, who="buyer", expected=(409,)
    )
    record("LATE_CANCEL_DENIED", o)
    # The SQL process authenticates as the application role; SET ROLE would be a weaker check.
    cmd = [
        "exec",
        "-T",
        "postgres",
        "sh",
        "-c",
        'PGPASSWORD="$COMMERCIAL_APP_PASSWORD" psql -h postgres -U commercial_app -d commercial -v ON_ERROR_STOP=1 -c "UPDATE audit SET actor=actor WHERE false"',
    ]
    import os
    import subprocess

    p = subprocess.run(
        ["docker", "compose", "--env-file", ".local/config.env", *cmd],
        cwd=e.ROOT,
        env={**os.environ, "COMPOSE_PROJECT_NAME": "b2b-eval"},
        capture_output=True,
        text=True,
    )
    assert p.returncode != 0 and "permission denied" in p.stderr
    record(
        "AUDIT_UPDATE_DENIED", {"exit_code": p.returncode, "message": p.stderr.strip()}
    )
    v, offers = e.fixture()
    o = offers[0]
    old = e.api(
        "PUT",
        "/stock/api/catalog/offers/" + o["id"] + "/inventory",
        {
            "physical": 10,
            "source_version": 2,
            "observed_at": (
                datetime.datetime.now(datetime.timezone.utc)
                - datetime.timedelta(minutes=16)
            ).isoformat(),
        },
    )
    assert old["atp"] == 0
    e.api(
        "POST",
        "/api/quotes",
        {"lines": [{"variant_id": v, "quantity": 1}]},
        who="buyer",
        expected=(409,),
    )
    record("EXPIRED_INVENTORY", old)
    # Real elapsed time; do not change the database clock or edit expiration columns.
    v, offers = e.fixture()
    expired = e.quote(v)
    time.sleep(121)
    e.api(
        "POST",
        "/api/orders",
        {"quote_id": expired["id"]},
        who="buyer",
        key=str(uuid.uuid4()),
        expected=(409,),
    )
    record("EXPIRED_QUOTE", expired)
except Exception as ex:
    results.append({"status": "FAILED", "error": str(ex)})
    e.write("summary", results)
    raise
