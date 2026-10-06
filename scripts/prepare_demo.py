#!/usr/bin/env python3
"""Envia um novo inventário sintético; preserva pedidos e compromissos existentes."""

import evaluate as e

e.BASE = "https://localhost:8443"
e.login()
count = 0
for offer in e.api("GET", "/stock/api/catalog/offers"):
    if not offer["id"].startswith("o-") or offer["id"].endswith("-29"):
        continue
    physical = max(
        offer["physical"], offer["held"] + offer["committed"] + offer["safety"] + 25
    )
    e.api(
        "PUT",
        "/stock/api/catalog/offers/" + offer["id"] + "/inventory",
        {"physical": physical, "source_version": offer["source_version"] + 1},
    )
    count += 1
print(
    f"{count} ofertas receberam novo inventário sintético; pedidos preservados. A variante 29 permanece vencida intencionalmente."
)
