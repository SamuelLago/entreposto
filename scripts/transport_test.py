#!/usr/bin/env python3
"""Falhas de transporte após reinício e mensagem inválida enviada à fila de falhas."""

import datetime
import json
import os
import subprocess
import time
import uuid

import evaluate as e

run = (
    datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    + "-transport"
)
e.OUT = e.ROOT / "evidence" / run
e.OUT.mkdir(parents=True)
e.write("provenance", e.snapshot())
e.login()


def sql(statement):
    p = subprocess.run(
        [
            "docker",
            "compose",
            "--env-file",
            ".local/config.env",
            "exec",
            "-T",
            "postgres",
            "sh",
            "-c",
            'PGPASSWORD="$CATALOG_APP_PASSWORD" psql -h postgres -U catalog_app -d catalog -v ON_ERROR_STOP=1 -At',
        ],
        input=statement,
        text=True,
        capture_output=True,
        cwd=e.ROOT,
        env={**os.environ, "COMPOSE_PROJECT_NAME": "b2b-eval"},
    )
    assert p.returncode == 0, p.stderr
    return p.stdout


v, offers = e.fixture()
oid = offers[0]["id"]
time.sleep(2)
before = e.evidence(oid)
event = before["catalog"]["outbox"][0]["event_id"]
assert len(before["commercial"]["inbox"]) == 1
e.compose("kill", "-s", "SIGKILL", "commercial")
e.compose("up", "-d", "--no-deps", "commercial")
time.sleep(8)
# Reopen the exact same publication identity as a laboratory crash-recovery injection.
sql(
    "UPDATE outbox SET published_at=NULL,next_attempt=now(),lease_until=NULL WHERE event_id='"
    + event
    + "';"
)
time.sleep(3)
after = e.evidence(oid)
assert len(after["commercial"]["inbox"]) == 1 and len(
    after["commercial"]["deliveries"]
) > len(before["commercial"]["deliveries"])
e.write(
    "replay-after-restart",
    {
        "status": "PASSED",
        "fault": "Mesma publicação reaberta após interrupção do consumidor; identidade preservada.",
        "before": before,
        "after": after,
    },
)
bad = str(uuid.uuid4())
failed_before = e.api("GET", "/api/lab/status")["consumer"]["failed"]
payload = json.dumps(
    {
        "event_id": bad,
        "type": "catalog.offer",
        "schema_version": 99,
        "aggregate_id": oid,
        "aggregate_version": 100,
        "correlation_id": bad,
        "payload": {},
    },
    separators=(",", ":"),
)
sql(
    "INSERT INTO outbox(event_id,event_type,aggregate_id,aggregate_version,correlation_id,payload) VALUES('"
    + bad
    + "','catalog.offer','"
    + oid
    + "',100,'"
    + bad
    + "','"
    + payload
    + "'::jsonb);"
)
start = time.monotonic()
while time.monotonic() - start < 30:
    state = e.api("GET", "/api/lab/status")
    if state["consumer"]["failed"] > failed_before:
        break
    time.sleep(0.2)
assert state["consumer"]["failed"] > failed_before
queues = e.compose(
    "exec",
    "-T",
    "rabbitmq",
    "rabbitmqctl",
    "list_queues",
    "name",
    "messages_ready",
    "messages_unacknowledged",
)
assert any(
    len(columns) >= 2 and columns[0] == "commercial.failed" and int(columns[1]) > 0
    for line in queues.splitlines()
    if (columns := line.split())
)
assert not e.evidence(bad)["commercial"]["inbox"]
e.write(
    "poison-message",
    {
        "status": "PASSED",
        "event_id": bad,
        "expected": "Versão inválida não aplicada; tentativas limitadas; fila de falhas",
        "observed": state,
        "queues": queues,
        "catalog": e.evidence(bad)["catalog"],
    },
)
print("Deduplicação após reinício e fila de falhas: PASSED", flush=True)
