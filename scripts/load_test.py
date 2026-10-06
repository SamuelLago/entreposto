#!/usr/bin/env python3
"""RNF-01: concorrência oferecida à escrita transacional de reservas."""

import argparse
import base64
import concurrent.futures
import datetime
import hashlib
import hmac
import json
import math
import threading
import time
import uuid

import evaluate as e


def internal_token():
    config = dict(
        line.split("=", 1)
        for line in (e.ROOT / ".local/config.env").read_text().splitlines()
    )

    def enc(obj):
        return (
            base64.urlsafe_b64encode(json.dumps(obj, separators=(",", ":")).encode())
            .rstrip(b"=")
            .decode()
        )

    now = int(time.time())
    payload = {
        "iss": "b2b-local",
        "aud": "catalog",
        "sub": "commercial-service",
        "role": "SERVICE",
        "org": "internal",
        "name": "Controlador local",
        "iat": now,
        "exp": now + 60,
    }
    msg = enc({"alg": "HS256", "typ": "JWT"}) + "." + enc(payload)
    return (
        msg
        + "."
        + base64.urlsafe_b64encode(
            hmac.new(
                config["INTERNAL_SECRET"].encode(), msg.encode(), hashlib.sha256
            ).digest()
        )
        .rstrip(b"=")
        .decode()
    )


def percentile(values, p):
    return sorted(values)[max(0, math.ceil(len(values) * p) - 1)]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--repetitions", type=int, default=10)
    args = parser.parse_args()
    if args.repetitions < 1:
        parser.error("--repetitions deve ser maior que zero.")
    run = (
        datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
        + "-RNF01"
    )
    e.OUT = e.ROOT / "evidence" / run
    e.OUT.mkdir(parents=True)
    e.login()
    e.write("provenance", e.snapshot())
    fixtures = [e.fixture(stock=1000)[1][0] for _ in range(500)]
    e.write("fixtures", fixtures)
    e.write(
        "run",
        {
            "id": run,
            "synthetic": True,
            "operation": "POST reserva; transação local incluindo estoque, itens, auditoria e Outbox",
            "baseline": "saldo físico 1000, reserva zero, confirmado zero, margem zero; liberar todas as reservas antes de cada onda",
            "levels": [50, 100, 500],
            "repetitions": args.repetitions,
            "offered_vs_observed": "Clientes liberados na barreira não equivalem a transações simultâneas; PostgreSQL amostrado separadamente a cada 50 ms.",
        },
    )
    summary = []
    for profile in ["shared", "distributed"]:
        for clients in [50, 100, 500]:
            for repeat in range(1, args.repetitions + 1):
                e.login()
                e.TOKENS["internal"] = internal_token()
                barrier = threading.Barrier(clients + 1)
                lock = threading.Lock()
                active = 0
                peak = 0
                stop = threading.Event()
                samples = []

                def monitor():
                    while not stop.is_set():
                        try:
                            samples.append(
                                {
                                    "t": time.monotonic(),
                                    "metrics": e.api("GET", "/stock/api/lab/metrics"),
                                }
                            )
                        except Exception as ex:
                            samples.append({"error": str(ex)})
                        stop.wait(0.05)

                def reserve(i):
                    nonlocal active, peak
                    offer = fixtures[0 if profile == "shared" else i]
                    oid = str(uuid.uuid4())
                    line = {
                        k: offer[k]
                        for k in ["price_cents", "freight_cents", "dispatch_cents"]
                    }
                    line.update(offer_id=offer["id"], quantity=1)
                    barrier.wait()
                    start = time.monotonic()
                    with lock:
                        active += 1
                        peak = max(peak, active)
                    try:
                        result = e.api(
                            "POST",
                            "/stock/internal/reservations/" + oid,
                            {"lines": [line]},
                            who="internal",
                            timeout=60,
                        )
                        return {
                            "id": oid,
                            "offer_id": offer["id"],
                            "start": start,
                            "elapsed_ms": (time.monotonic() - start) * 1000,
                            "state": result["state"],
                        }
                    except Exception as ex:
                        return {
                            "id": oid,
                            "offer_id": offer["id"],
                            "start": start,
                            "elapsed_ms": (time.monotonic() - start) * 1000,
                            "error": str(ex),
                        }
                    finally:
                        with lock:
                            active -= 1

                before = e.api("GET", "/stock/api/lab/metrics")
                watch = threading.Thread(target=monitor)
                watch.start()
                with concurrent.futures.ThreadPoolExecutor(max_workers=clients) as pool:
                    futures = [pool.submit(reserve, i) for i in range(clients)]
                    start = time.monotonic()
                    barrier.wait()
                    results = [f.result() for f in futures]
                duration = time.monotonic() - start
                stop.set()
                watch.join()
                after = e.api("GET", "/stock/api/lab/metrics")
                latencies = [r["elapsed_ms"] for r in results]
                success = sum(r.get("state") == "HELD" for r in results)
                row = {
                    "profile": profile,
                    "clients": clients,
                    "repetition": repeat,
                    "initiated": len(results),
                    "client_inflight_peak": peak,
                    "successful": success,
                    "errors": clients - success,
                    "elapsed_seconds": duration,
                    "throughput_per_second": success / duration,
                    "median_ms": percentile(latencies, 0.5),
                    "p95_ms": percentile(latencies, 0.95),
                    "p99_ms": percentile(latencies, 0.99),
                    "max_ms": max(latencies),
                    "deadlocks_delta": after["deadlocks"]["deadlocks"]
                    - before["deadlocks"]["deadlocks"],
                    "database_active_peak": max(
                        [
                            sum(
                                x["count"]
                                for x in s.get("metrics", {}).get("database", [])
                                if x["state"] == "active"
                            )
                            for s in samples
                        ]
                        or [0]
                    ),
                    "database_lock_wait_peak": max(
                        [
                            sum(
                                x["count"]
                                for x in s.get("metrics", {}).get("database", [])
                                if x["wait_event_type"] == "Lock"
                            )
                            for s in samples
                        ]
                        or [0]
                    ),
                    "status": "PASSED" if success == clients else "FAILED",
                }
                e.write(
                    f"{profile}/{clients}/{repeat:02}",
                    {
                        "summary": row,
                        "requests": results,
                        "samples": samples,
                        "before": before,
                        "after": after,
                    },
                )
                summary.append(row)
                e.write("summary", summary)
                print(json.dumps(row), flush=True)
                e.TOKENS["internal"] = internal_token()
                with concurrent.futures.ThreadPoolExecutor(max_workers=30) as pool:
                    list(
                        pool.map(
                            lambda r: e.api(
                                "POST",
                                "/stock/internal/reservations/" + r["id"] + "/release",
                                {},
                                who="internal",
                            ),
                            results,
                        )
                    )
                for offer in (
                    fixtures[:1] if profile == "shared" else fixtures[:clients]
                ):
                    e.api(
                        "PUT",
                        "/stock/api/catalog/offers/" + offer["id"] + "/inventory",
                        {"physical": 1000, "source_version": 1000 + len(summary)},
                    )
    print(str(e.OUT))


if __name__ == "__main__":
    main()
