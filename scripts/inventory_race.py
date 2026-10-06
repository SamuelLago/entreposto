#!/usr/bin/env python3
"""Reserva e atualização disputam os mesmos locks, sem ordem pré-estabelecida."""

import concurrent.futures
import datetime
import threading
import uuid

import evaluate as e
from load_test import internal_token

run = (
    datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    + "-inventory-race"
)
e.OUT = e.ROOT / "evidence" / run
e.OUT.mkdir(parents=True)
e.write("provenance", e.snapshot())
e.login()
results = []
for repetition in range(1, 11):
    e.TOKENS["internal"] = internal_token()
    v, offers = e.fixture()
    offer = offers[0]
    oid = str(uuid.uuid4())
    barrier = threading.Barrier(2)
    line = {k: offer[k] for k in ["price_cents", "freight_cents", "dispatch_cents"]}
    line.update(offer_id=offer["id"], quantity=1)

    def reserve():
        barrier.wait()
        return e.api(
            "POST",
            "/stock/internal/reservations/" + oid,
            {"lines": [line]},
            who="internal",
        )

    def inventory():
        barrier.wait()
        return e.api(
            "PUT",
            "/stock/api/catalog/offers/" + offer["id"] + "/inventory",
            {"physical": 0, "source_version": 2},
        )

    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        a = pool.submit(reserve)
        b = pool.submit(inventory)
        reservation = a.result()
        updated = b.result()
    final = e.stock(offer["id"])
    held = reservation["state"] == "HELD"
    assert (
        final["physical"] == 0
        and final["atp"] == 0
        and final["held"] == int(held)
        and bool(final["deficit"]) == held
    )
    item = {
        "repetition": repetition,
        "status": "PASSED",
        "expected": "Reserva primeiro: HELD com déficit explícito; inventário primeiro: REJECTED sem reserva. Nenhum compromisso apagado.",
        "initial": offer,
        "reservation": reservation,
        "inventory_response": updated,
        "final": final,
        "evidence": e.evidence(oid),
    }
    results.append(item)
    e.write("summary", results)
    e.api(
        "POST", "/stock/internal/reservations/" + oid + "/release", {}, who="internal"
    )
    print(repetition, reservation["state"], flush=True)
