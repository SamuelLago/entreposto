#!/usr/bin/env python3
"""Ensaios reais, exclusivamente contra o perfil local b2b-eval (porta 8444)."""

import argparse
import concurrent.futures
import datetime
import json
import os
import pathlib
import ssl
import subprocess
import threading
import time
import urllib.error
import urllib.request
import uuid
from functools import cache

from provenance import snapshot

ROOT = pathlib.Path(__file__).resolve().parents[1]
BASE = "https://localhost:8444"
OUT = None
TOKENS = {}


@cache
def tls_context():
    return ssl.create_default_context(cafile=str(ROOT / ".local/tls/cert.pem"))


def api(method, path, body=None, who="admin", key=None, expected=(200,), timeout=30):
    headers = {"Content-Type": "application/json"}
    if who:
        headers["Authorization"] = "Bearer " + TOKENS[who]
    if key:
        headers["Idempotency-Key"] = key
    req = urllib.request.Request(
        BASE + path,
        data=json.dumps(body).encode() if body is not None else None,
        headers=headers,
        method=method,
    )
    try:
        with urllib.request.urlopen(req, context=tls_context(), timeout=timeout) as r:
            code, raw = r.status, r.read()
    except urllib.error.HTTPError as e:
        code, raw = e.code, e.read()
    try:
        value = json.loads(raw)
    except (json.JSONDecodeError, UnicodeDecodeError):
        value = {"raw": raw.decode(errors="replace")[:500]}
    if code not in expected:
        raise AssertionError(f"{method} {path}: {code}: {value}")
    return value


def login():
    for name, email in [
        ("admin", "admin"),
        ("buyer", "lojista1"),
        ("buyer2", "lojista2"),
        ("supplier", "fornecedor1"),
        ("supplier2", "fornecedor2"),
    ]:
        TOKENS[name] = api(
            "POST",
            "/api/auth/login",
            {"email": email + "@example.test", "password": "DemoLocal!2026"},
            who=None,
        )["token"]


def fault(service, name, count):
    prefix = {"catalog": "/stock", "payment": "/payment", "commercial": ""}[service]
    return api("POST", prefix + "/api/lab/faults", {"name": name, "remaining": count})


def fixture(stock=10, suppliers=1, price=1000):
    tag = str(uuid.uuid4())[:8]
    p = api(
        "POST",
        "/stock/api/catalog/products",
        {"name": "Ensaio sintético " + tag, "category": "Avaliação"},
    )["id"]
    v = api(
        "POST",
        f"/stock/api/catalog/products/{p}/variants",
        {"name": "Unidade", "attributes": {}},
    )["id"]
    offers = []
    for i in range(1, suppliers + 1):
        offers.append(
            api(
                "POST",
                "/stock/api/catalog/offers",
                {
                    "supplier_id": f"supplier-{i}",
                    "supplier_name": f"Fornecedor sintético {i}",
                    "variant_id": v,
                    "sku": "TEST-" + tag,
                    "price_cents": price + i * 100,
                    "freight_cents": 900 + i * 200,
                    "dispatch_cents": 100 * i,
                    "physical": stock,
                    "safety": 0,
                },
            )
        )
    return v, offers


def quote(v, quantity=1, supplier=None):
    body = {"lines": [{"variant_id": v, "quantity": quantity}]}
    if supplier:
        body["supplier_id"] = supplier
    return api("POST", "/api/quotes", body, who="buyer")


def order(q, key=None):
    return api(
        "POST",
        "/api/orders",
        {"quote_id": q["id"]},
        who="buyer",
        key=key or str(uuid.uuid4()),
    )


def settled(oid, states=("CONFIRMED", "REJECTED", "CANCELLED"), timeout=90):
    start = time.monotonic()
    while time.monotonic() - start < timeout:
        o = api("GET", "/api/orders/" + oid, who="buyer")
        if o["state"] in states:
            return o
        time.sleep(0.15)
    raise AssertionError("Pedido não convergiu: " + json.dumps(o))


def stock(oid):
    return next(o for o in api("GET", "/stock/api/catalog/offers") if o["id"] == oid)


def evidence(oid):
    return {
        s: api("GET", p + "/api/lab/evidence?correlation=" + oid)
        for s, p in [("commercial", ""), ("catalog", "/stock"), ("payment", "/payment")]
    }


def write(name, value):
    p = OUT / (name + ".json")
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(json.dumps(value, ensure_ascii=False, indent=2, default=str))


def compose(*args):
    env = {**os.environ, "COMPOSE_PROJECT_NAME": "b2b-eval", "HTTPS_PORT": "8444"}
    r = subprocess.run(
        ["docker", "compose", "--env-file", ".local/config.env", *args],
        cwd=ROOT,
        env=env,
        capture_output=True,
        text=True,
    )
    if r.returncode:
        raise AssertionError(r.stderr[-1000:])
    return r.stdout


def ct01():
    v, offers = fixture()
    q = quote(v)
    barrier = threading.Barrier(50)

    def buy(i):
        barrier.wait()
        t = time.monotonic()
        o = order(q)
        o = settled(o["id"])
        return {"index": i, "elapsed_ms": (time.monotonic() - t) * 1000, "order": o}

    with concurrent.futures.ThreadPoolExecutor(max_workers=50) as pool:
        results = list(pool.map(buy, range(50)))
    states = [r["order"]["state"] for r in results]
    o = stock(offers[0]["id"])
    observed = {
        "confirmed": states.count("CONFIRMED"),
        "rejected": states.count("REJECTED"),
        "held": o["held"],
        "committed": o["committed"],
        "atp": o["atp"],
    }
    assert observed == {
        "confirmed": 10,
        "rejected": 40,
        "held": 0,
        "committed": 10,
        "atp": 0,
    }, observed
    return {
        "expected": "10 confirmações, 40 rejeições, 10 unidades confirmadas, nenhuma reserva residual",
        "observed": observed,
        "requests": results,
        "offer": o,
        "sample": evidence(results[0]["order"]["id"]),
    }


def ct02():
    cases = []
    for mode in [
        "decline",
        "timeout",
        "release_failure",
        "allocation_failure",
        "restart",
        "reserve_unknown",
    ]:
        v, offers = fixture()
        q = quote(v)
        if mode in ["decline", "release_failure", "restart"]:
            fault("payment", "payment_decline", 1)
        if mode == "timeout":
            fault("payment", "payment_timeout", 1)
        if mode in ["release_failure", "restart"]:
            fault("catalog", "release_before", 2 if mode == "release_failure" else 100)
        if mode == "allocation_failure":
            fault("catalog", "commit_before", 2)
        if mode == "reserve_unknown":
            fault("catalog", "reserve_after", 1)
        o = order(q)
        if mode == "restart":
            settled(o["id"], ("COMPENSATING",), 30)
            compose("kill", "-s", "SIGKILL", "commercial")
            fault("catalog", "release_before", 0)
            compose("up", "-d", "--no-deps", "commercial")
            time.sleep(5)
        result = settled(o["id"])
        s = stock(offers[0]["id"])
        ev = evidence(o["id"])
        rejected = mode in ["decline", "release_failure", "restart"]
        assert result["state"] == ("REJECTED" if rejected else "CONFIRMED"), result
        assert s["held"] == 0 and s["committed"] == (0 if rejected else 1), s
        actions = [a["action"] for a in ev["catalog"]["audit"]]
        assert actions.count("RESERVATION_RELEASED") == (1 if rejected else 0), actions
        cases.append(
            {
                "case": mode,
                "expected": "REJECTED com liberação única"
                if rejected
                else "CONFIRMED com alocação única",
                "observed": result,
                "stock": s,
                "evidence": ev,
            }
        )
    return cases


def ct03():
    v, offers = fixture()
    o = offers[0]
    time.sleep(1)

    def update(version):
        return api(
            "PUT",
            f"/stock/api/catalog/offers/{o['id']}/inventory",
            {"physical": 10 + version, "source_version": version},
        )

    compose("stop", "rabbitmq")
    try:
        update(2)
        before = api("GET", "/stock/api/lab/status")
        assert before["outbox"]["pending"] > 0
    finally:
        compose("start", "rabbitmq")
    fault("catalog", "relay_after_publish", 1)
    fault("commercial", "consumer_after_commit", 1)
    update(3)
    start = time.monotonic()
    while time.monotonic() - start < 60:
        projection = next(
            (x for x in api("GET", "/api/catalog") if x["id"] == o["id"]), None
        )
        ev = evidence(o["id"])["commercial"]
        if (
            projection
            and projection["source_version"] == 3
            and len(ev["inbox"]) >= 3
            and len(ev.get("deliveries", [])) > len(ev["inbox"])
        ):
            break
        time.sleep(0.3)
    assert projection and projection["source_version"] == 3, projection
    assert len({x["event_id"] for x in ev["inbox"]}) == len(ev["inbox"]) >= 3, ev
    assert len(ev["deliveries"]) > len(ev["inbox"]), ev
    return {
        "expected": "Eventos distintos preservados; projeção versão 3; deduplicação por evento",
        "observed": projection,
        "broker_down": before,
        "evidence": evidence(o["id"]),
        "consumer": api("GET", "/api/lab/status"),
    }


def ct04():
    v, offers = fixture()
    o = offers[0]
    fault("commercial", "before_payment", 100000)
    q = quote(v)
    created = order(q)
    try:
        settled(created["id"], ("RESERVED",), 30)
        path = f"/stock/api/catalog/offers/{o['id']}/inventory"
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            results = list(
                pool.map(
                    lambda b: api("PUT", path, b),
                    [
                        {"physical": 8, "source_version": 2},
                        {"physical": 7, "source_version": 3},
                    ],
                )
            )
        old = api("PUT", path, {"physical": 100, "source_version": 2})
        same = api("PUT", path, {"physical": 7, "source_version": 3})
        conflict = api(
            "PUT", path, {"physical": 99, "source_version": 3}, expected=(409,)
        )
        deficit = api("PUT", path, {"physical": 0, "source_version": 4})
        assert (
            old["source_version"] == 3
            and same["physical"] == 7
            and deficit["held"] == 1
            and deficit["deficit"]
            and deficit["atp"] == 0
        )
    finally:
        fault("commercial", "before_payment", 0)
    final = settled(created["id"])
    assert final["state"] == "CONFIRMED"
    return {
        "expected": "Reserva preservada, versão antiga ignorada, conflito rejeitado e déficit explícito",
        "observed": deficit,
        "updates": results,
        "conflict": conflict,
        "final": final,
        "evidence": evidence(created["id"]),
    }


def checks():
    v, offers = fixture(suppliers=2)
    q = quote(v, supplier="supplier-2")
    assert q["result"]["lines"][0]["supplier_id"] == "supplier-2"
    key = str(uuid.uuid4())
    o = order(q, key)
    repeated = order(q, key)
    assert o["id"] == repeated["id"]
    api(
        "POST",
        "/api/orders",
        {"quote_id": "other"},
        who="buyer",
        key=key,
        expected=(409,),
    )
    api("GET", "/api/orders/" + o["id"], who="buyer2", expected=(403,))
    api("GET", "/api/orders/" + o["id"], who="supplier", expected=(403,))
    api(
        "PUT",
        f"/stock/api/catalog/offers/{offers[0]['id']}/inventory",
        {"physical": 100, "source_version": 2},
        who="supplier2",
        expected=(403,),
    )
    api("GET", "/api/audit", who="buyer", expected=(403,))
    supplier_offers = api("GET", "/stock/api/catalog/offers", who="supplier")
    assert offers[0]["id"] in {offer["id"] for offer in supplier_offers}
    assert all(offer["supplier_id"] == "supplier-1" for offer in supplier_offers)
    inventory = f"/stock/api/catalog/offers/{offers[0]['id']}/inventory"
    api(
        "PUT",
        inventory,
        {"physical": 20, "source_version": 2, "observed_at": "data inválida"},
        expected=(400,),
    )
    assert stock(offers[0]["id"])["source_version"] == 1
    api("PUT", "/api/users/retailer-1/enabled", {"enabled": "false"}, expected=(400,))
    assert next(
        user for user in api("GET", "/api/users") if user["id"] == "retailer-1"
    )["enabled"]
    api(
        "POST",
        "/payment/internal/payments/unauthorized",
        {"amount_cents": 1},
        who="buyer",
        expected=(403,),
    )
    csv = "sku,physical,source_version\n" + offers[0]["sku"] + ",20,2\nMISSING,5,2"
    batch = api(
        "POST",
        "/stock/api/catalog/imports/preview",
        {"supplier_id": "supplier-1", "csv": csv},
    )
    assert len(batch["errors"]) == 1
    api("POST", "/stock/api/catalog/imports/" + batch["id"] + "/apply", expected=(409,))
    assert stock(offers[0]["id"])["source_version"] == 1
    valid = api(
        "POST",
        "/stock/api/catalog/imports/preview",
        {
            "supplier_id": "supplier-1",
            "csv": "sku,physical,source_version\n" + offers[0]["sku"] + ",20,2",
        },
    )
    applied = api("POST", "/stock/api/catalog/imports/" + valid["id"] + "/apply")
    again = api("POST", "/stock/api/catalog/imports/" + valid["id"] + "/apply")
    assert applied == again
    return {
        "expected": "Isolamento de organizações, vitrine exclusiva, importação atômica e operações idempotentes",
        "observed": "Verificações concluídas",
        "order": settled(o["id"]),
        "invalid_import": batch,
        "valid_import": applied,
    }


def main():
    global OUT
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--suite",
        choices=["smoke", "core", "ct01", "ct02", "ct03", "ct04"],
        default="core",
    )
    parser.add_argument("--repetitions", type=int, default=10)
    args = parser.parse_args()
    if args.repetitions < 1:
        parser.error("--repetitions deve ser maior que zero.")
    run = (
        datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
        + "-"
        + args.suite
    )
    OUT = ROOT / "evidence" / run
    OUT.mkdir(parents=True)
    write(
        "run",
        {
            "id": run,
            "date": datetime.datetime.now(datetime.timezone.utc).isoformat(),
            "synthetic": True,
            "seed": "fixtures UUID isoladas; dados registrados em cada resultado",
            "profile": "b2b-eval",
            "base_url": BASE,
            "repetitions": args.repetitions,
        },
    )
    write("provenance", snapshot())
    login()
    functions = {
        "checks": checks,
        "CT-01": ct01,
        "CT-02": ct02,
        "CT-03": ct03,
        "CT-04": ct04,
    }
    selected = (
        ["checks"]
        if args.suite == "smoke"
        else list(functions)
        if args.suite == "core"
        else [args.suite.upper().replace("CT", "CT-")]
    )
    summary = []
    for name in selected:
        for repeat in range(1, (1 if name == "checks" else args.repetitions) + 1):
            started = time.monotonic()
            item = {"case": name, "repetition": repeat, "status": "FAILED"}
            try:
                item["result"] = functions[name]()
                item["status"] = "PASSED"
            except Exception as e:
                item["error"] = str(e)
            item["elapsed_seconds"] = time.monotonic() - started
            write(f"{name}/{repeat:02}", item)
            summary.append({k: v for k, v in item.items() if k != "result"})
            print(json.dumps(summary[-1]), flush=True)
            write("summary", summary)
            if item["status"] == "FAILED":
                raise SystemExit(1)
    print(str(OUT), flush=True)


if __name__ == "__main__":
    main()
