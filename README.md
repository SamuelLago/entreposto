# Entreposto

MVP acadêmico de orquestração B2B para lojistas e fornecedores. Reúne ofertas em um
catálogo, calcula cotações com frete e expedição por fornecedor e acompanha o
pedido da reserva à confirmação. O ambiente local usa dados sintéticos e um
serviço de pagamento simulado.

Projeto de Samuel Schisari Demacq Lago, Engenharia de Software, Uni-FACEF, sob
orientação do Prof. Dr. Leandro Borges.

## Executar

Requer Bash, OpenSSL com suporte a `-addext` e Docker com o plugin Compose
(`docker compose`). A primeira execução baixa imagens e dependências. Reserve
aproximadamente 6 GB de memória para os contêineres.

```sh
./scripts/local.sh up
```

Abra <https://localhost:8443>. O ambiente escuta apenas na interface de loopback.
O script cria o certificado de desenvolvimento em `.local/tls/` e as credenciais
dos serviços em `.local/config.env`. Para clientes HTTP, use
`curl --cacert .local/tls/cert.pem https://localhost:8443/health`.

| Perfil | Conta de demonstração |
|---|---|
| Lojista | `lojista1@example.test`, `lojista2@example.test` |
| Fornecedor | `fornecedor1@example.test`, `fornecedor2@example.test`, `fornecedor3@example.test` |
| Administrador | `admin@example.test` |

As contas sintéticas usam a senha `DemoLocal!2026`. O Compose habilita a carga de
demonstração e o laboratório. Mantenha a aplicação em um ambiente local isolado.

```sh
./scripts/local.sh status
./scripts/local.sh logs commercial
./scripts/local.sh down
```

`down` preserva os volumes. O inventário tem validade de 15 minutos. Com
Python 3, `python3 scripts/prepare_demo.py` envia novas versões do inventário de
demonstração e preserva os pedidos. A variante 29 exemplifica inventário vencido.

## Percurso de demonstração

1. Entre como lojista, compare as ofertas e adicione até cinco variantes. Calcule
   a cotação, confirme o pedido e acompanhe suas etapas.
2. Entre como fornecedor, confira saldo e disponibilidade. Em **Importar
   inventário**, valide um CSV UTF-8 com cabeçalho `sku,physical,source_version`
   antes de aplicar o lote. O formato aceita inteiros e SKUs sem aspas ou vírgulas.
3. Entre como administrador para consultar a auditoria e simular uma recusa ou
   indisponibilidade no laboratório.

## Testar

O build Docker roda os testes unitários Java. Para rodá-los diretamente, use
JDK 21 e Maven 3.9 com `mvn -f backend/pom.xml verify`. O frontend usa Node.js 24
e npm.

```sh
cd frontend
npm ci
npm run build
npx playwright install chromium
npm run test:e2e
cd ..
```

A suíte de navegador usa a demonstração na porta 8443 e altera seus dados
sintéticos. Ela verifica comparação, cotação, pedido, recuperação, importação e
auditoria. Os cenários adicionais são `intervention`, `intervention-unknown`
e `propagation`, passados como argumento após `--`. A medição de propagação
usa a porta 8444 e dura cerca de nove minutos.

As suítes Python usam o perfil `b2b-eval`, com volumes próprios e porta 8444.
Execute-as em sequência, porque as falhas configuradas afetam toda a instância.

```sh
B2B_PROFILE=b2b-eval ./scripts/local.sh up
python3 scripts/evaluate.py --suite smoke --repetitions 1
python3 scripts/evaluate.py --suite core --repetitions 1
python3 scripts/extended_test.py
python3 scripts/inventory_race.py
python3 scripts/transport_test.py
python3 scripts/security_test.py
```

`scripts/extended_test.py` aguarda a expiração real de uma cotação. As suítes
`core` e `transport_test.py` incluem interrupções de serviços desse perfil.
`scripts/load_test.py` executa o ensaio de carga. Para recriar apenas os volumes
de avaliação, use `B2B_PROFILE=b2b-eval ./scripts/local.sh reset-evaluation`.

Os resultados são gravados em `evidence/`, incluindo falhas. Para arquivá-los
localmente, use `python3 scripts/export_evidence.py --destination /caminho/novo`.
O exportador gera um ZIP com manifesto SHA-256 e remove JWTs dos traces na
cópia. A pasta de evidências e os anexos acadêmicos históricos são locais.

## Arquitetura

React e TypeScript servidos por Nginx. Um artefato Spring Boot roda em três
processos, com bancos PostgreSQL e papéis separados para catálogo, comercial
e pagamento. O RabbitMQ transporta eventos para a projeção comercial.

- A disponibilidade desconta reservas, alocações confirmadas e margem do saldo
  informado. O catálogo retorna disponibilidade zero para inventário vencido.
- A cotação avalia até três ofertas por variante, sem dividir um item entre
  fornecedores. A reserva revalida a disponibilidade e os preços em transação.
- A Saga persiste cada etapa. Uma resposta incerta exige reconciliação antes de
  avançar. A Outbox aguarda a confirmação do broker e o consumidor deduplica
  entregas na transação que atualiza a projeção.
- O token de sessão expira em 15 minutos. O laboratório permite testar falhas
  controladas. A comunicação entre os serviços usa HTTP e JWT de serviço.

[Comercial](docs/openapi-commercial.json) · [Catálogo](docs/openapi-catalog.json)
· [Pagamento](docs/openapi-payment.json) · [Diagramas](docs/diagramas/LEIA-ME.md)

O ambiente não integra pagamentos reais, transportadoras nem emissão fiscal.
