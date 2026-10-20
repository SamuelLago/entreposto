import pathlib
import re
import subprocess
import xml.etree.ElementTree as X

ROOT = pathlib.Path(__file__).resolve().parents[1]
OUT = ROOT / "docs/diagramas"
OUT.mkdir(parents=True, exist_ok=True)
CLI = "/Applications/draw.io.app/Contents/MacOS/draw.io"


def diagram(name, nodes, edges):
    root = X.Element("mxGraphModel", page="0", background="#ffffff")
    r = X.SubElement(root, "root")
    X.SubElement(r, "mxCell", id="0")
    X.SubElement(r, "mxCell", id="1", parent="0")
    for id, label, x, y, w, h in nodes:
        c = X.SubElement(
            r,
            "mxCell",
            id=id,
            value=label.replace("\n", "<br>"),
            parent="1",
            vertex="1",
            style="rounded=1;whiteSpace=wrap;html=1;fillColor=#f1f6f3;strokeColor=#315b4d;fontColor=#17392f;fontFamily=Arial;fontSize=15;spacing=12;",
        )
        X.SubElement(
            c,
            "mxGeometry",
            x=str(x),
            y=str(y),
            width=str(w),
            height=str(h),
            attrib={"as": "geometry"},
        )
    for i, edge in enumerate(edges):
        a, b, label, *route = edge
        c = X.SubElement(
            r,
            "mxCell",
            id="e" + str(i),
            value=label,
            source=a,
            target=b,
            parent="1",
            edge="1",
            style="edgeStyle=orthogonalEdgeStyle;rounded=1;html=1;endArrow=block;strokeColor=#315b4d;fontFamily=Arial;fontSize=12;labelBackgroundColor=#ffffff;",
        )
        geo = X.SubElement(c, "mxGeometry", relative="1", attrib={"as": "geometry"})
        if route:
            points = X.SubElement(geo, "Array", attrib={"as": "points"})
            for x, y in route[0]:
                X.SubElement(points, "mxPoint", x=str(x), y=str(y))
    file = OUT / (name + ".drawio")
    X.ElementTree(root).write(file, encoding="utf-8", xml_declaration=True)
    for fmt in ["png", "svg"]:
        p = subprocess.run(
            [
                CLI,
                "-x",
                "-f",
                fmt,
                "-e",
                "-b",
                "20",
                "-s",
                "1.5",
                "-o",
                str(OUT / (name + ".drawio." + fmt)),
                str(file),
            ],
            capture_output=True,
            text=True,
        )
        if p.returncode:
            raise RuntimeError(p.stderr)


diagram(
    "arquitetura",
    [
        (
            "ui",
            "<b>Interface React + TypeScript</b>\nLojista · fornecedor · administrador\nHTTPS local via Nginx",
            330,
            0,
            330,
            90,
        ),
        (
            "s",
            "<b>Catálogo e estoque</b>\nProdutos · ofertas · inventário\nReservas atômicas · ATP",
            0,
            190,
            280,
            100,
        ),
        (
            "c",
            "<b>Serviço comercial</b>\nAutenticação · cotações · pedidos\nSaga · projeção de catálogo",
            350,
            190,
            300,
            100,
        ),
        (
            "p",
            "<b>Pagamento simulado</b>\nResultado persistido\nConsulta por identidade",
            730,
            190,
            280,
            100,
        ),
        ("ds", "<b>Banco catalog</b>\nCredencial catalog_app", 0, 390, 280, 75),
        ("dc", "<b>Banco commercial</b>\nCredencial commercial_app", 350, 390, 300, 75),
        ("dp", "<b>Banco payment</b>\nCredencial payment_app", 730, 390, 280, 75),
        (
            "mq",
            "<b>RabbitMQ — integração por eventos</b>\nOs três serviços publicam sua Outbox. O comercial consome e persiste Inbox + projeção.\nFilas duráveis; mensagens persistentes; confirmação de publicação não equivale a consumo.",
            0,
            570,
            1010,
            105,
        ),
        (
            "note",
            "Uma instância PostgreSQL, três bancos. Referências entre serviços são lógicas.\nAPIs internas usam HTTP + JWT. mTLS não implementado.",
            0,
            750,
            1010,
            80,
        ),
    ],
    [
        ("ui", "c", "API"),
        ("ui", "s", "API por papel", [(150, 45), (150, 150)]),
        ("c", "s", "JWT"),
        ("c", "p", "JWT"),
        ("s", "ds", "SQL local"),
        ("c", "dc", "SQL local"),
        ("p", "dp", "SQL local"),
    ],
)
diagram(
    "saga",
    [
        ("r", "Recebido", 0, 0, 180, 65),
        ("rs", "Reservando", 240, 0, 180, 65),
        ("rv", "Reservado", 480, 0, 180, 65),
        ("pg", "Pagamento\nem processamento", 720, 0, 200, 65),
        ("u", "Reserva desconhecida\nConsultar identidade", 220, 160, 220, 80),
        ("pu", "Pagamento desconhecido\nConsultar identidade", 710, 160, 220, 80),
        ("al", "Confirmando alocação\nPreservar reserva se falhar", 700, 330, 240, 85),
        ("ok", "Confirmado", 710, 500, 200, 65),
        (
            "cp",
            "Compensação pendente\nRepetir liberação idempotente",
            370,
            330,
            240,
            85,
        ),
        ("no", "Rejeitado ou cancelado\nReserva liberada", 370, 500, 240, 65),
        (
            "note",
            "Falhas: tentativas em 1, 5, 15 e 30 s; após 5 min, intervenção com estado preservado. Cancelamento só antes de iniciar pagamento. Reinício retoma etapas persistidas.",
            0,
            650,
            930,
            90,
        ),
    ],
    [
        ("r", "rs", ""),
        ("rs", "rv", "Reserva aceita"),
        ("rs", "u", "Resposta incerta"),
        ("u", "rv", "Confirmada"),
        ("rv", "pg", ""),
        ("pg", "pu", "Resposta incerta"),
        ("pu", "al", "Aprovado"),
        ("pg", "al", "Aprovado", [(1000, 35), (1000, 370)]),
        ("pg", "cp", "Recusado", [(680, 35), (680, 280), (490, 280)]),
        ("pu", "cp", "Recusado", [(680, 200), (680, 300), (520, 300)]),
        ("al", "ok", "Alocação confirmada"),
        ("cp", "no", "Liberação confirmada"),
        ("rv", "cp", "Cancelamento autorizado", [(570, 100), (480, 100), (480, 290)]),
    ],
)
diagram(
    "outbox",
    [
        (
            "tx",
            "<b>Transação local</b>\nAlteração de negócio\nAuditoria + Outbox",
            0,
            40,
            260,
            110,
        ),
        (
            "relay",
            "<b>Publicador</b>\nLease recuperável · 250 ms\nConfirm + mandatory",
            350,
            40,
            250,
            110,
        ),
        (
            "broker",
            "<b>RabbitMQ</b>\nFila durável\nMensagem persistente",
            700,
            40,
            240,
            110,
        ),
        (
            "consumer",
            "<b>Transação do consumidor</b>\nInbox(event_id) + projeção\nVersão antiga não sobrescreve nova",
            650,
            270,
            330,
            120,
        ),
        (
            "ack",
            "<b>ACK depois do commit</b>\nRedelivery: Inbox evita reaplicação\nFalhas repetidas → fila de falhas",
            200,
            270,
            330,
            120,
        ),
        (
            "note",
            "Auditoria permanece separada da Outbox. Publicação confirmada não comprova consumo. Duplicatas são possíveis no transporte.",
            100,
            510,
            820,
            70,
        ),
    ],
    [
        ("tx", "relay", "Commit"),
        ("relay", "broker", "Publicação"),
        ("broker", "consumer", "Entrega"),
        ("consumer", "ack", "Commit"),
        ("ack", "broker", "ACK", [(365, 210), (750, 210), (750, 180)]),
    ],
)
# Physical tables and local foreign keys come directly from the migrations.
for service in ["catalog", "commercial"]:
    sql = (
        ROOT / f"backend/src/main/resources/db/{service}/V2__{service}.sql"
    ).read_text()
    tables = []
    edges = []
    for match in re.finditer(r"CREATE TABLE (\w+)\((.*?)\);", sql, re.S):
        name, body = match.groups()
        columns = []
        parts = []
        depth = 0
        start = 0
        for pos, char in enumerate(body):
            if char == "(":
                depth += 1
            elif char == ")":
                depth -= 1
            elif char == "," and depth == 0:
                parts.append(body[start:pos])
                start = pos + 1
        parts.append(body[start:])
        primary = []
        for part in parts:
            if part.startswith("PRIMARY KEY"):
                primary = re.search(r"\((.*?)\)", part).group(1).split(",")
        for col in parts:
            if col.startswith(
                ("PRIMARY KEY", "UNIQUE", "CHECK", "CONSTRAINT", "FOREIGN KEY")
            ):
                continue
            bits = col.split()
            field = bits[0]
            typ = bits[1] if len(bits) > 1 else ""
            columns.append(
                field
                + " : "
                + typ
                + (" [PK]" if "PRIMARY KEY" in col or field in primary else "")
                + (
                    " [FK → " + re.search(r"REFERENCES (\w+)", col).group(1) + "]"
                    if "REFERENCES" in col
                    else ""
                )
            )
            fk = re.search(r"REFERENCES (\w+)", col)
            if fk:
                edges.append((fk.group(1), name, "1 : N"))
        index = len(tables)
        tables.append(
            (
                name,
                "<b>" + name + "</b>\n" + "\n".join(columns),
                index % 3 * 380,
                index // 3 * 390,
                330,
                350,
            )
        )
    diagram("modelo-fisico-" + service, tables, [])
(OUT / "LEIA-ME.md").write_text(
    "Diagramas da implementação local construída em setembro de 2026. Os modelos físicos mostram as tabelas e referências locais extraídas das migrações; campos JSON contêm snapshots de cotação e agrupamentos por fornecedor. Infraestrutura comum: audit, outbox, inbox, deliveries, message_errors e lab_faults em cada banco. O banco payment contém payments(id, request_hash, amount_cents, state, created_at). As migrações são a definição completa e executável. Não existem FKs entre bancos.\n"
)
print(OUT)
