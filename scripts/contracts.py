"""Gera contratos OpenAPI locais a partir das rotas e dos corpos documentados."""

import json
import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parents[1]
OUT = ROOT / "docs"
OUT.mkdir(exist_ok=True)


def strs(*keys):
    return {key: {"type": "string"} for key in keys}


schemas = {
    "Login": {
        "type": "object",
        "required": ["email", "password"],
        "properties": {
            "email": {"type": "string", "format": "email"},
            "password": {"type": "string", "format": "password", "writeOnly": True},
        },
    },
    "Inventory": {
        "type": "object",
        "required": ["physical", "source_version"],
        "properties": {
            "physical": {"type": "integer", "minimum": 0, "maximum": 1000000},
            "source_version": {"type": "integer", "minimum": 1},
            "observed_at": {"type": "string", "format": "date-time"},
        },
    },
    "Quote": {
        "type": "object",
        "required": ["lines"],
        "properties": {
            "supplier_id": {
                "type": "string",
                "description": "Somente ofertas desta vitrine; omitir para catálogo agregado.",
            },
            "lines": {
                "type": "array",
                "minItems": 1,
                "maxItems": 5,
                "items": {
                    "type": "object",
                    "required": ["variant_id", "quantity"],
                    "properties": {
                        "variant_id": {"type": "string"},
                        "quantity": {"type": "integer", "minimum": 1, "maximum": 1000},
                    },
                },
            },
        },
    },
    "Order": {
        "type": "object",
        "required": ["quote_id"],
        "properties": strs("quote_id"),
    },
    "Import": {
        "type": "object",
        "required": ["csv"],
        "properties": {
            **strs("csv", "supplier_id"),
            "csv": {
                "type": "string",
                "maxLength": 200000,
                "description": "UTF-8: sku,physical,source_version. Sem aspas ou vírgulas em SKU; aplicação atômica após prévia.",
            },
        },
    },
    "Offer": {
        "type": "object",
        "required": [
            "supplier_name",
            "sku",
            "price_cents",
            "freight_cents",
            "dispatch_cents",
            "physical",
            "safety",
        ],
        "properties": {
            **strs("supplier_id", "supplier_name", "variant_id", "sku"),
            **{
                k: {"type": "integer", "minimum": 0}
                for k in [
                    "price_cents",
                    "freight_cents",
                    "dispatch_cents",
                    "physical",
                    "safety",
                ]
            },
        },
    },
    "Reservation": {
        "type": "object",
        "required": ["lines"],
        "properties": {
            "lines": {
                "type": "array",
                "minItems": 1,
                "maxItems": 5,
                "items": {
                    "type": "object",
                    "required": [
                        "offer_id",
                        "quantity",
                        "price_cents",
                        "freight_cents",
                        "dispatch_cents",
                    ],
                    "properties": {
                        **strs("offer_id"),
                        **{
                            k: {"type": "integer", "minimum": 0}
                            for k in [
                                "quantity",
                                "price_cents",
                                "freight_cents",
                                "dispatch_cents",
                            ]
                        },
                    },
                },
            }
        },
    },
    "Payment": {
        "type": "object",
        "required": ["amount_cents"],
        "properties": {"amount_cents": {"type": "integer", "minimum": 1}},
    },
    "User": {
        "type": "object",
        "required": ["email", "name", "password", "role", "organization_id"],
        "properties": {
            **strs("email", "name", "password", "organization_id"),
            "role": {"type": "string", "enum": ["ADMIN", "SUPPLIER", "RETAILER"]},
        },
    },
    "UserAccess": {
        "type": "object",
        "required": ["enabled"],
        "properties": {"enabled": {"type": "boolean"}},
    },
    "Storefront": {
        "type": "object",
        "required": ["title", "description", "color"],
        "properties": {
            **strs("title", "description"),
            "color": {"type": "string", "pattern": "^#[0-9A-Fa-f]{6}$"},
        },
    },
    "Object": {"type": "object", "additionalProperties": True},
    "Error": {"type": "object", "properties": strs("message")},
}
mapping = {
    "/api/auth/login": "Login",
    "/api/quotes": "Quote",
    "/api/orders": "Order",
    "/api/catalog/imports/preview": "Import",
    "/api/catalog/offers": "Offer",
    "/api/users": "User",
    "/api/users/{id}/enabled": "UserAccess",
}
for service, filename in [
    ("commercial", "Commercial"),
    ("catalog", "Catalog"),
    ("payment", "Payment"),
]:
    text = (
        ROOT / f"backend/src/main/java/br/edu/b2b/{service}/{filename}.java"
    ).read_text()
    paths = {}
    matches = list(re.finditer(r'@(Get|Post|Put)Mapping\("([^"]+)"\)', text))
    for i, m in enumerate(matches):
        method, route = m.group(1).lower(), m.group(2)
        chunk = text[
            m.end() : matches[i + 1].start() if i + 1 < len(matches) else len(text)
        ]
        roles = re.search(r"Auth.require\(([^)]*)\)", chunk)
        description = "Papéis: " + (
            roles.group(1).replace('"', "") if roles else "autenticado"
        )
        op = {
            "operationId": service
            + "_"
            + re.sub("[^a-zA-Z0-9]", "_", route)
            + "_"
            + method,
            "summary": route,
            "description": description,
            "responses": {
                "200": {
                    "description": "Operação concluída. Objeto persistido ou lista conforme a rota.",
                    "content": {
                        "application/json": {
                            "schema": {
                                "oneOf": [
                                    {"$ref": "#/components/schemas/Object"},
                                    {
                                        "type": "array",
                                        "items": {
                                            "$ref": "#/components/schemas/Object"
                                        },
                                    },
                                ]
                            }
                        }
                    },
                },
                **{
                    str(code): {
                        "description": msg,
                        "content": {
                            "application/json": {
                                "schema": {"$ref": "#/components/schemas/Error"}
                            }
                        },
                    }
                    for code, msg in [
                        (400, "Entrada inválida"),
                        (401, "JWT ausente, inválido ou expirado"),
                        (403, "Papel ou organização sem autorização"),
                        (404, "Registro não encontrado"),
                        (409, "Conflito de versão, idempotência, estoque ou estado"),
                        (
                            503,
                            "Dependência indisponível ou resultado desconhecido; reconciliar antes de repetir",
                        ),
                    ]
                },
            },
        }
        params = [
            {"name": p, "in": "path", "required": True, "schema": {"type": "string"}}
            for p in re.findall(r"\{([^}]+)\}", route)
        ]
        for optional, p in re.findall(
            r"@RequestParam(\(required\s*=\s*false\))?\s*String (\w+)", chunk
        ):
            params.append(
                {
                    "name": p,
                    "in": "query",
                    "required": not bool(optional),
                    "schema": {"type": "string"},
                }
            )
        if method == "post" and route == "/api/orders":
            params.append(
                {
                    "name": "Idempotency-Key",
                    "in": "header",
                    "required": True,
                    "schema": {"type": "string", "minLength": 1, "maxLength": 150},
                    "description": "Mesma chave e corpo retornam o pedido existente; conteúdo diferente causa 409.",
                }
            )
        if params:
            op["parameters"] = params
        if "@RequestBody" in chunk:
            schema = mapping.get(
                route,
                "Inventory"
                if route.endswith("/inventory")
                else "Storefront"
                if "/storefronts/" in route
                else "Reservation"
                if route == "/internal/reservations/{id}"
                else "Payment"
                if route == "/internal/payments/{id}"
                else "Object",
            )
            op["requestBody"] = {
                "required": True,
                "content": {
                    "application/json": {
                        "schema": {"$ref": "#/components/schemas/" + schema}
                    }
                },
            }
        if route == "/api/auth/login":
            op["security"] = []
        if "{action}" in route:
            op["description"] += (
                "; action ∈ release, commit. Identificador estável por pedido."
            )
        paths.setdefault(route, {})[method] = op
    spec = {
        "openapi": "3.1.0",
        "info": {
            "title": "Entreposto — " + service,
            "version": "0.1.0",
            "description": "Contrato implementado no MVP local. Valores monetários em centavos. JWT externo com emissor b2b-local e audiência b2b-api. Audiência do JWT interno: "
            + service
            + ". Referências entre bancos são lógicas. Avaliação sintética.",
        },
        "servers": [
            {
                "url": "https://localhost:8443"
                + (
                    "/stock"
                    if service == "catalog"
                    else "/payment"
                    if service == "payment"
                    else ""
                )
            }
        ],
        "security": [{"bearerAuth": []}],
        "paths": paths,
        "components": {
            "securitySchemes": {
                "bearerAuth": {
                    "type": "http",
                    "scheme": "bearer",
                    "bearerFormat": "JWT",
                }
            },
            "schemas": schemas,
        },
    }
    (OUT / f"openapi-{service}.json").write_text(
        json.dumps(spec, ensure_ascii=False, indent=2)
    )
print("Contratos gerados em docs/")
