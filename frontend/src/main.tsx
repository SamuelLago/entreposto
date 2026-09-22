import "@fontsource/manrope/400.css";
import "@fontsource/manrope/600.css";
import "@fontsource/manrope/700.css";
import { useEffect, useMemo, useState } from "react";
import { createRoot } from "react-dom/client";
import {
  ArrowUpRight,
  ArrowRight,
  Box,
  Boxes,
  ShoppingBag,
  Store,
  Package,
  ClipboardList,
  Users,
  Upload,
  Search,
  Plus,
  Minus,
  X,
  LogOut,
  ShieldCheck,
  FlaskConical,
  Check,
  Clock,
  AlertCircle,
  Layers,
  ChevronRight,
  LayoutGrid,
} from "lucide-react";
import { createApi, type Session } from "./api";
import { Login } from "./Login";
import { Badge, Field, Modal, ProductArt, orderStateLabels } from "./ui";
import "./style.css";

type Row = Record<string, any>;
const money = (n: number) =>
  new Intl.NumberFormat("pt-BR", { style: "currency", currency: "BRL" }).format(
    n / 100,
  );
const date = (s: string) => new Date(s).toLocaleString("pt-BR");
function App() {
  const [session, setSession] = useState<Session | null>(null);
  return session ? (
    <Workspace session={session} onLogout={() => setSession(null)} />
  ) : (
    <Login onLogin={setSession} />
  );
}

function Workspace({
  session: { user, token },
  onLogout,
}: {
  session: Session;
  onLogout: () => void;
}) {
  const api = useMemo(() => createApi(token), [token]);
  const [view, setView] = useState(
      user.role === "SUPPLIER" ? "stock" : "catalog",
    ),
    [error, setError] = useState(""),
    [notice, setNotice] = useState(""),
    [busy, setBusy] = useState(false);
  const [offers, setOffers] = useState<Row[]>([]),
    [stock, setStock] = useState<Row[]>([]),
    [stores, setStores] = useState<Row[]>([]),
    [orders, setOrders] = useState<Row[]>([]),
    [users, setUsers] = useState<Row[]>([]),
    [orgs, setOrgs] = useState<Row[]>([]),
    [products, setProducts] = useState<Row[]>([]),
    [audit, setAudit] = useState<Row[]>([]),
    [lab, setLab] = useState<Row[]>([]);
  const [search, setSearch] = useState(""),
    [category, setCategory] = useState("Todos"),
    [supplier, setSupplier] = useState(""),
    [cart, setCart] = useState<Row[]>([]),
    [quote, setQuote] = useState<Row | null>(null),
    [detail, setDetail] = useState<Row | null>(null),
    [compare, setCompare] = useState<Row | null>(null),
    [form, setForm] = useState<Row | null>(null),
    [formData, setFormData] = useState<Row>({}),
    [csv, setCsv] = useState(
      "sku,physical,source_version\nSKU-01,15,2\nSKU-02,60,2",
    ),
    [batch, setBatch] = useState<Row | null>(null),
    [auditQuery, setAuditQuery] = useState("");
  const role = user.role,
    isAdmin = role === "ADMIN",
    isSupplier = role === "SUPPLIER";
  const perform = async (f: () => Promise<void>) => {
    setError("");
    setNotice("");
    setBusy(true);
    try {
      await f();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  const load = async (signal?: AbortSignal) => {
    const get = (path: string) => api(path, "GET", undefined, {}, signal);
    if (["catalog", "storefront", "cart"].includes(view))
      setOffers(await get("/api/catalog"));
    if (["stock", "imports"].includes(view))
      setStock(await get("/stock/api/catalog/offers"));
    if (view === "orders") {
      setOrders(await get("/api/orders"));
      if (detail) setDetail(await get("/api/orders/" + detail.id));
    }
    if (view === "users") {
      setUsers(await get("/api/users"));
      setOrgs(await get("/api/organizations"));
    }
    if (view === "products")
      setProducts(await get("/stock/api/catalog/products"));
    if (view === "audit")
      setAudit(
        await get(
          "/api/audit" +
            (auditQuery
              ? "?correlation=" + encodeURIComponent(auditQuery)
              : ""),
        ),
      );
    if (view === "lab")
      setLab(
        await Promise.all(
          [
            "/api/lab/status",
            "/stock/api/lab/status",
            "/payment/api/lab/status",
          ].map((path) => get(path)),
        ),
      );
  };
  useEffect(() => {
    const controller = new AbortController();
    let timer: ReturnType<typeof setTimeout>;
    const interval = ["catalog", "storefront", "stock", "orders"].includes(view)
      ? 500
      : 3000;
    async function poll() {
      try {
        await load(controller.signal);
      } catch (error) {
        if (!controller.signal.aborted) setError((error as Error).message);
      } finally {
        if (!controller.signal.aborted) timer = setTimeout(poll, interval);
      }
    }
    void poll();
    return () => {
      controller.abort();
      clearTimeout(timer);
    };
  }, [api, view, detail?.id, auditQuery]);

  useEffect(() => {
    const controller = new AbortController();
    api("/api/storefronts", "GET", undefined, {}, controller.signal)
      .then(setStores)
      .catch((error) => {
        if (!controller.signal.aborted) setError((error as Error).message);
      });
    return () => controller.abort();
  }, [api]);

  const nav = (v: string) => {
    if (v === "catalog" && supplier) {
      setSupplier("");
      setCart([]);
      setQuote(null);
    }
    if (v === "storefront" && view !== "storefront" && view !== "cart") {
      setCart([]);
      setQuote(null);
    }
    setCategory("Todos");
    setView(v);
    setSearch("");
    setError("");
    setNotice("");
    setDetail(null);
    setCompare(null);
  };
  const openForm = (
    title: string,
    path: string,
    fields: Row[],
    initial: Row = {},
    method = "POST",
  ) => {
    setForm({ title, path, fields, method });
    setFormData(initial);
  };
  const add = (p: Row) => {
    if (
      !cart.some((item) => item.variant_id === p.variant_id) &&
      cart.length >= 5
    ) {
      setError("O carrinho aceita até cinco variantes.");
      setNotice("");
      return;
    }
    setError("");
    setQuote(null);
    setCart((old) => {
      if (old.some((x) => x.variant_id === p.variant_id))
        return old.map((x) =>
          x.variant_id === p.variant_id
            ? { ...x, quantity: x.quantity + 1 }
            : x,
        );
      return [
        ...old,
        {
          variant_id: p.variant_id,
          name: p.product_name,
          variant_name: p.variant_name,
          quantity: 1,
        },
      ];
    });
    setNotice("Produto adicionado ao carrinho.");
  };
  const scoped = offers.filter(
    (o) => view !== "storefront" || o.supplier_id === supplier,
  );
  const grouped = Object.values(
    scoped.reduce((acc: Record<string, Row>, o) => {
      if (!acc[o.variant_id]) acc[o.variant_id] = { ...o, options: [] };
      acc[o.variant_id].options.push(o);
      return acc;
    }, {}),
  );
  const filtered = grouped.filter(
    (p) =>
      (category === "Todos" || p.category === category) &&
      `${p.product_name} ${p.variant_name} ${p.sku}`
        .toLowerCase()
        .includes(search.toLowerCase()),
  );
  const store = stores.find((x) => x.supplier_id === supplier);
  const totalCart = cart.reduce((n, x) => n + x.quantity, 0);
  const menu = isAdmin
    ? [
        ["catalog", "Catálogo", LayoutGrid],
        ["products", "Produtos", Layers],
        ["stock", "Estoque", Boxes],
        ["orders", "Pedidos", ClipboardList],
        ["users", "Pessoas", Users],
        ["audit", "Auditoria", ShieldCheck],
        ["lab", "Laboratório", FlaskConical],
      ]
    : isSupplier
      ? [
          ["stock", "Meu estoque", Boxes],
          ["imports", "Importar inventário", Upload],
          ["storefront", "Minha vitrine", Store],
          ["orders", "Pedidos", ClipboardList],
        ]
      : [
          ["catalog", "Explorar catálogo", LayoutGrid],
          ["storefront", "Fornecedores", Store],
          ["cart", "Meu carrinho", ShoppingBag],
          ["orders", "Meus pedidos", ClipboardList],
        ];
  return (
    <div className="app">
      <aside>
        <div className="brand">
          <Box />
          <strong>
            entreposto<span>OPERAÇÕES B2B</span>
          </strong>
        </div>
        <div className="workspace">
          <span className="avatar">{user.name.slice(0, 2).toUpperCase()}</span>
          <div>
            <b>{user.name}</b>
            <small>
              {isAdmin
                ? "Administração"
                : isSupplier
                  ? "Fornecedor"
                  : "Área do lojista"}
            </small>
          </div>
        </div>
        <span className="nav-label">ESPAÇO DE TRABALHO</span>
        <nav aria-label="Área de trabalho">
          {menu.map(([id, label, Icon]) => {
            const I = Icon as typeof Box;
            return (
              <button
                key={id as string}
                className={view === id ? "selected" : ""}
                aria-current={view === id ? "page" : undefined}
                onClick={() => {
                  nav(id as string);
                  if (id === "storefront" && isSupplier)
                    setSupplier(user.organization_id);
                }}
              >
                <I size={19} />
                {label as string}
                {id === "cart" && totalCart > 0 && (
                  <span className="count">{totalCart}</span>
                )}
              </button>
            );
          })}
        </nav>
        <div className="sidebar-bottom">
          <div className="local-status">
            <span /> Ambiente local <small>Dados de demonstração</small>
          </div>
          <button onClick={onLogout}>
            <LogOut size={17} /> Sair da conta
          </button>
        </div>
      </aside>
      <main>
        <header>
          <div>
            Área de trabalho <ChevronRight size={14} />{" "}
            <b>{menu.find((x) => x[0] === view)?.[1] as string}</b>
          </div>
          <div className="header-right">
            <span className="environment">MVP ACADÊMICO</span>
            <span className="user-dot">{user.name[0]}</span>
          </div>
        </header>
        <div className="content">
          <div className="page-heading">
            <div>
              <h1>{menu.find(([id]) => id === view)?.[1] as string}</h1>
            </div>
            {role === "RETAILER" && view !== "cart" && (
              <button className="primary" onClick={() => nav("cart")}>
                <ShoppingBag size={18} /> Carrinho{" "}
                {totalCart > 0 && <b>{totalCart}</b>}
              </button>
            )}
          </div>
          {error && (
            <div className="alert" role="alert">
              <AlertCircle size={18} />
              {error}
              <button aria-label="Fechar erro" onClick={() => setError("")}>
                <X size={16} />
              </button>
            </div>
          )}
          {notice && (
            <div className="notice" role="status">
              <Check size={16} />
              {notice}
            </div>
          )}
          {["catalog", "storefront"].includes(view) && (
            <>
              {view === "storefront" && store && (
                <section
                  className="storefront-heading"
                  style={{ borderColor: store.color }}
                >
                  <h2>{store.title}</h2>
                  <p>{store.description}</p>
                </section>
              )}
              <div className="toolbar">
                <div className="search">
                  <Search size={18} />
                  <input
                    aria-label="Buscar produtos"
                    placeholder="Busque por produto ou SKU"
                    value={search}
                    onChange={(e) => setSearch(e.target.value)}
                  />
                </div>
                {view === "storefront" && (
                  <select
                    aria-label="Fornecedor da vitrine"
                    value={supplier}
                    onChange={(e) => {
                      setSupplier(e.target.value);
                      setCart([]);
                      setQuote(null);
                    }}
                  >
                    <option value="">Escolha um fornecedor</option>
                    {stores
                      .filter(
                        (x) =>
                          !isSupplier || x.supplier_id === user.organization_id,
                      )
                      .map((x) => (
                        <option key={x.supplier_id} value={x.supplier_id}>
                          {x.title}
                        </option>
                      ))}
                  </select>
                )}
                {isSupplier && store && (
                  <button
                    className="secondary"
                    onClick={() =>
                      openForm(
                        "Personalizar minha vitrine",
                        "/api/storefronts/" + supplier,
                        [
                          { key: "title", label: "Nome da vitrine" },
                          { key: "description", label: "Descrição" },
                          { key: "color", label: "Cor", type: "color" },
                        ],
                        store,
                        "PUT",
                      )
                    }
                  >
                    Personalizar vitrine
                  </button>
                )}
                <span className="muted">{filtered.length} variantes</span>
              </div>
              <div className="categories">
                {["Todos", ...new Set(grouped.map((x) => x.category))].map(
                  (c) => (
                    <button
                      key={c}
                      className={category === c ? "active" : ""}
                      onClick={() => setCategory(c)}
                    >
                      {c}
                    </button>
                  ),
                )}
              </div>
              <div className="product-grid">
                {filtered.map((p, i) => {
                  const options = p.options as Row[];
                  const eligible = options.filter((x) => x.atp > 0);
                  const price = eligible.length
                    ? Math.min(...eligible.map((x) => x.price_cents))
                    : null;
                  const available = options.reduce((s, x) => s + x.atp, 0);
                  return (
                    <article
                      key={p.variant_id}
                      className="product-card"
                      data-testid={"product-" + p.variant_id}
                      data-source-version={Math.max(
                        ...options.map((x) => x.source_version),
                      )}
                    >
                      <button
                        className="art-button"
                        aria-label={"Detalhes de " + p.product_name}
                        onClick={() => setCompare(p)}
                      >
                        <ProductArt name={p.product_name} index={i} />
                      </button>
                      <div className="product-info">
                        <span className="eyebrow">
                          {p.category} · {p.variant_name}
                        </span>
                        <h3>{p.product_name}</h3>
                        <div className="offer-note">
                          {options.length}{" "}
                          {options.length === 1
                            ? "oferta cadastrada"
                            : "ofertas para comparar"}
                        </div>
                        <div className="price-row">
                          <div>
                            {price !== null && (
                              <>
                                <small>A partir de</small>
                                <strong>{money(price)}</strong>
                              </>
                            )}
                          </div>
                          {role === "RETAILER" ? (
                            <button
                              aria-label={"Adicionar " + p.product_name}
                              disabled={
                                !eligible.length ||
                                (view === "storefront" && !supplier)
                              }
                              onClick={() => add(p)}
                            >
                              <Plus size={22} />
                            </button>
                          ) : null}
                        </div>
                        <div
                          className={
                            "availability " + (!available ? "unavailable" : "")
                          }
                        >
                          <span />
                          {available > 0
                            ? `${available} un. disponíveis`
                            : "Sem disponibilidade atual"}
                        </div>
                      </div>
                    </article>
                  );
                })}
              </div>
              {!filtered.length && (
                <div className="empty">
                  <Search />
                  <h3>
                    {view === "storefront" && !supplier
                      ? "Selecione um fornecedor para ver as ofertas"
                      : "Nenhum produto encontrado"}
                  </h3>
                </div>
              )}
            </>
          )}
          {view === "cart" && (
            <div className="two-columns">
              <section className="panel">
                <div className="panel-title">
                  <h2>Seu carrinho</h2>
                  <span>{cart.length} variantes</span>
                </div>
                {!cart.length ? (
                  <div className="empty">
                    <ShoppingBag />
                    <h3>Seu carrinho está vazio</h3>
                    <button
                      className="secondary"
                      onClick={() => nav("catalog")}
                    >
                      Explorar catálogo
                    </button>
                  </div>
                ) : (
                  cart.map((p, i) => (
                    <div className="cart-row" key={p.variant_id}>
                      <ProductArt name={p.name} index={i} />
                      <div>
                        <h3>{p.name}</h3>
                        <small>{p.variant_name}</small>
                      </div>
                      <div className="quantity">
                        <button
                          aria-label={"Diminuir " + p.name}
                          onClick={() => {
                            setCart(
                              cart.map((x) =>
                                x.variant_id === p.variant_id
                                  ? {
                                      ...x,
                                      quantity: Math.max(1, x.quantity - 1),
                                    }
                                  : x,
                              ),
                            );
                            setQuote(null);
                          }}
                        >
                          <Minus size={14} />
                        </button>
                        <span>{p.quantity}</span>
                        <button
                          aria-label={"Aumentar " + p.name}
                          onClick={() => {
                            setCart(
                              cart.map((x) =>
                                x.variant_id === p.variant_id
                                  ? {
                                      ...x,
                                      quantity: Math.min(1000, x.quantity + 1),
                                    }
                                  : x,
                              ),
                            );
                            setQuote(null);
                          }}
                        >
                          <Plus size={14} />
                        </button>
                      </div>
                      <button
                        aria-label={"Remover " + p.name}
                        onClick={() => {
                          setCart(
                            cart.filter((x) => x.variant_id !== p.variant_id),
                          );
                          setQuote(null);
                        }}
                      >
                        <X size={16} />
                      </button>
                    </div>
                  ))
                )}
              </section>
              <section className="panel summary">
                <span className="eyebrow">CUSTO COMPLETO</span>
                <h2>Uma decisão informada.</h2>
                <p>
                  {supplier
                    ? "Compra vinculada ao fornecedor da vitrine."
                    : "Comparamos as combinações elegíveis de fornecedores."}
                </p>
                <button
                  disabled={busy || !cart.length}
                  className="secondary wide"
                  onClick={() =>
                    perform(async () => {
                      setQuote(
                        await api("/api/quotes", "POST", {
                          lines: cart.map((x) => ({
                            variant_id: x.variant_id,
                            quantity: x.quantity,
                          })),
                          ...(supplier ? { supplier_id: supplier } : {}),
                        }),
                      );
                    })
                  }
                >
                  Calcular melhor combinação <ArrowRight size={16} />
                </button>
                {quote && (
                  <>
                    <div className="quote-groups">
                      {quote.result.groups.map((g: Row) => (
                        <div key={g.supplier_id}>
                          <b>{g.supplier_name}</b>
                          <p>
                            Produtos <span>{money(g.items_cents)}</span>
                          </p>
                          <p>
                            Frete e expedição{" "}
                            <span>
                              {money(g.freight_cents + g.dispatch_cents)}
                            </span>
                          </p>
                        </div>
                      ))}
                    </div>
                    <div className="total">
                      <span>Total do pedido</span>
                      <strong>{money(quote.result.total_cents)}</strong>
                    </div>
                    <small className="muted">
                      Cotação válida até{" "}
                      {new Date(quote.expires_at).toLocaleTimeString("pt-BR")} ·{" "}
                      {quote.result.combinations_evaluated} combinações
                      avaliadas
                    </small>
                    <button
                      className="primary wide"
                      disabled={busy}
                      onClick={() =>
                        perform(async () => {
                          const o = await api(
                            "/api/orders",
                            "POST",
                            { quote_id: quote.id },
                            { "Idempotency-Key": crypto.randomUUID() },
                          );
                          setCart([]);
                          setQuote(null);
                          setView("orders");
                          setDetail(o);
                          setNotice(
                            "Pedido recebido. Acompanhe as próximas etapas.",
                          );
                        })
                      }
                    >
                      Confirmar pedido <Check size={18} />
                    </button>
                  </>
                )}
              </section>
            </div>
          )}
          {view === "stock" && (
            <>
              <div className="metrics">
                <div>
                  <span>Ofertas cadastradas</span>
                  <strong>{stock.length}</strong>
                  <Package />
                </div>
                <div>
                  <span>Unidades reservadas</span>
                  <strong>{stock.reduce((s, o) => s + o.held, 0)}</strong>
                  <Clock />
                </div>
                <div>
                  <span>Unidades confirmadas</span>
                  <strong>{stock.reduce((s, o) => s + o.committed, 0)}</strong>
                  <Check />
                </div>
                <div>
                  <span>Exigem atenção</span>
                  <strong>
                    {
                      stock.filter(
                        (o) => !o.fresh || o.deficit || !o.variant_id,
                      ).length
                    }
                  </strong>
                  <AlertCircle />
                </div>
              </div>
              <div className="panel">
                <div className="panel-title">
                  <h2>Inventário dos fornecedores</h2>
                  <div>
                    <button
                      className="secondary"
                      onClick={() => nav("imports")}
                    >
                      <Upload size={16} /> Importar CSV
                    </button>
                    <button
                      className="primary"
                      onClick={() =>
                        openForm(
                          "Cadastrar oferta",
                          "/stock/api/catalog/offers",
                          [
                            {
                              key: "supplier_id",
                              label: "Identificador do fornecedor",
                              default: user.organization_id,
                            },
                            {
                              key: "supplier_name",
                              label: "Nome do fornecedor",
                              default: user.name,
                            },
                            { key: "sku", label: "SKU" },
                            {
                              key: "variant_id",
                              label: "Identificador da variante",
                              optional: true,
                            },
                            {
                              key: "price_cents",
                              label: "Preço em centavos",
                              type: "number",
                              default: 2500,
                            },
                            {
                              key: "freight_cents",
                              label: "Frete em centavos",
                              type: "number",
                              default: 1100,
                            },
                            {
                              key: "dispatch_cents",
                              label: "Expedição em centavos",
                              type: "number",
                              default: 100,
                            },
                            {
                              key: "physical",
                              label: "Saldo informado",
                              type: "number",
                              default: 50,
                            },
                            {
                              key: "safety",
                              label: "Margem de segurança",
                              type: "number",
                              default: 2,
                            },
                          ],
                        )
                      }
                    >
                      <Plus size={16} /> Nova oferta
                    </button>
                  </div>
                </div>
                <div className="table-scroll">
                  <table>
                    <thead>
                      <tr>
                        <th>Produto / SKU</th>
                        <th>Fornecedor</th>
                        <th>Informado</th>
                        <th>Reservado</th>
                        <th>Confirmado</th>
                        <th>ATP</th>
                        <th>Situação</th>
                        <th />
                      </tr>
                    </thead>
                    <tbody>
                      {stock.map((o) => (
                        <tr key={o.id}>
                          <td>
                            <b>{o.product_name || "Associação pendente"}</b>
                            <small>
                              {o.sku} · {o.variant_name || "Sem variante"}
                            </small>
                          </td>
                          <td>{o.supplier_name}</td>
                          <td>{o.physical}</td>
                          <td>{o.held}</td>
                          <td>{o.committed}</td>
                          <td>
                            <strong>{o.atp}</strong>
                          </td>
                          <td>
                            <span
                              className={
                                "badge " +
                                (o.deficit || !o.fresh ? "red" : "green")
                              }
                            >
                              {o.deficit
                                ? "Déficit"
                                : !o.fresh
                                  ? "Vencido"
                                  : "Atualizado"}
                            </span>
                          </td>
                          <td>
                            <button
                              className="text-button"
                              onClick={() =>
                                openForm(
                                  "Atualizar inventário",
                                  "/stock/api/catalog/offers/" +
                                    o.id +
                                    "/inventory",
                                  [
                                    {
                                      key: "physical",
                                      label: "Saldo físico informado",
                                      type: "number",
                                    },
                                    {
                                      key: "source_version",
                                      label: "Versão de origem",
                                      type: "number",
                                    },
                                  ],
                                  {
                                    physical: o.physical,
                                    source_version: o.source_version + 1,
                                  },
                                  "PUT",
                                )
                              }
                            >
                              Atualizar
                            </button>
                            <button
                              className="text-button"
                              onClick={() =>
                                openForm(
                                  "Editar oferta",
                                  "/stock/api/catalog/offers/" + o.id,
                                  [
                                    {
                                      key: "price_cents",
                                      label: "Preço em centavos",
                                      type: "number",
                                    },
                                    {
                                      key: "safety",
                                      label: "Margem de segurança",
                                      type: "number",
                                    },
                                  ],
                                  o,
                                  "PUT",
                                )
                              }
                            >
                              Editar
                            </button>
                            {!o.variant_id && (
                              <button
                                className="text-button"
                                onClick={() =>
                                  openForm(
                                    "Associar variante",
                                    "/stock/api/catalog/offers/" +
                                      o.id +
                                      "/association",
                                    [
                                      {
                                        key: "variant_id",
                                        label: "Identificador da variante",
                                      },
                                    ],
                                    {},
                                    "PUT",
                                  )
                                }
                              >
                                Associar
                              </button>
                            )}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </div>
            </>
          )}
          {view === "imports" && (
            <div className="two-columns">
              <section className="panel">
                <span className="eyebrow">IMPORTAÇÃO DE INVENTÁRIO</span>
                <h2>Primeiro confira. Depois aplique.</h2>
                <p>
                  O lote será aplicado somente se todas as linhas forem válidas.
                </p>
                {isAdmin && (
                  <Field label="Fornecedor">
                    <select
                      value={supplier || "supplier-1"}
                      onChange={(e) => setSupplier(e.target.value)}
                    >
                      {stores.map((x) => (
                        <option key={x.supplier_id} value={x.supplier_id}>
                          {x.title}
                        </option>
                      ))}
                    </select>
                  </Field>
                )}
                <div className="upload-zone">
                  <Upload />
                  <b>Selecione seu arquivo CSV</b>
                  <label className="file-picker">
                    Escolher arquivo CSV
                    <input
                      aria-label="Arquivo CSV"
                      type="file"
                      accept=".csv,text/csv"
                      onChange={(e) => {
                        const f = e.target.files?.[0];
                        if (f) f.text().then(setCsv);
                        setBatch(null);
                      }}
                    />
                  </label>
                </div>
                <Field label="Conteúdo do arquivo">
                  <textarea
                    rows={8}
                    value={csv}
                    onChange={(e) => {
                      setCsv(e.target.value);
                      setBatch(null);
                    }}
                  />
                </Field>
                <button
                  className="primary"
                  disabled={busy}
                  onClick={() =>
                    perform(async () => {
                      setBatch(
                        await api(
                          "/stock/api/catalog/imports/preview",
                          "POST",
                          { csv, supplier_id: supplier || "supplier-1" },
                        ),
                      );
                    })
                  }
                >
                  Validar e visualizar <ArrowRight size={16} />
                </button>
              </section>
              <section className="panel">
                <h2>Prévia da importação</h2>
                {batch ? (
                  <>
                    <div className="import-summary">
                      <span>
                        <b>{batch.payload.length}</b> linhas válidas
                      </span>
                      <span>
                        <b>{batch.errors.length}</b> erros
                      </span>
                    </div>
                    {batch.errors.map((e: Row, i: number) => (
                      <div className="alert" key={i}>
                        Linha {e.line}: {e.message}
                      </div>
                    ))}
                    <table>
                      <thead>
                        <tr>
                          <th>SKU</th>
                          <th>Saldo</th>
                          <th>Versão</th>
                        </tr>
                      </thead>
                      <tbody>
                        {batch.payload.map((x: Row) => (
                          <tr key={x.sku}>
                            <td>{x.sku}</td>
                            <td>{x.physical}</td>
                            <td>{x.source_version}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                    <button
                      className="primary wide"
                      disabled={
                        busy || !!batch.errors.length || !!batch.applied_at
                      }
                      onClick={() =>
                        perform(async () => {
                          setBatch(
                            await api(
                              "/stock/api/catalog/imports/" +
                                batch.id +
                                "/apply",
                              "POST",
                              {},
                            ),
                          );
                          setNotice(
                            "Inventário atualizado. O lote foi aplicado integralmente.",
                          );
                        })
                      }
                    >
                      {batch.applied_at
                        ? "Lote aplicado"
                        : "Aplicar lote completo"}
                    </button>
                  </>
                ) : (
                  <div className="empty">
                    <ClipboardList />
                    <p>A prévia e os erros aparecerão aqui.</p>
                  </div>
                )}
              </section>
            </div>
          )}
          {view === "orders" &&
            (detail ? (
              <div className="order-detail">
                <button className="text-button" onClick={() => setDetail(null)}>
                  ← Voltar para pedidos
                </button>
                <div className="panel">
                  <div className="panel-title">
                    <div>
                      <span className="eyebrow">
                        PEDIDO {detail.id.slice(0, 8).toUpperCase()}
                      </span>
                      <h2>Da reserva à confirmação.</h2>
                    </div>
                    <Badge state={detail.state} />
                  </div>
                  <div className="two-columns">
                    <div>
                      <h3>Itens do pedido</h3>
                      {detail.result.lines.map((l: Row) => (
                        <div className="order-line" key={l.offer_id}>
                          <Package />
                          <div>
                            <b>{l.product_name}</b>
                            <small>
                              {l.supplier_name} · {l.quantity} unidade(s)
                            </small>
                          </div>
                          <strong>{money(l.subtotal_cents)}</strong>
                        </div>
                      ))}
                      <div className="quote-groups">
                        {detail.result.groups.map((g: Row) => (
                          <div key={g.supplier_id}>
                            <b>{g.supplier_name}</b>
                            <small>
                              Frete {money(g.freight_cents)} · Expedição{" "}
                              {money(g.dispatch_cents)}
                            </small>
                            <strong>{money(g.total_cents)}</strong>
                          </div>
                        ))}
                      </div>
                      <div className="total">
                        <span>Total</span>
                        <strong>{money(detail.result.total_cents)}</strong>
                      </div>
                      {detail.last_error && (
                        <div className="alert">{detail.last_error}</div>
                      )}
                      {role === "RETAILER" &&
                        [
                          "RECEIVED",
                          "RESERVING",
                          "RESERVED",
                          "RESERVE_UNKNOWN",
                        ].includes(detail.state) && (
                          <button
                            className="secondary"
                            onClick={() =>
                              perform(async () =>
                                setDetail(
                                  await api(
                                    "/api/orders/" + detail.id + "/cancel",
                                    "POST",
                                    {},
                                  ),
                                ),
                              )
                            }
                          >
                            Solicitar cancelamento
                          </button>
                        )}
                      {isAdmin && detail.state === "NEEDS_ATTENTION" && (
                        <button
                          className="primary"
                          onClick={() =>
                            perform(async () =>
                              setDetail(
                                await api(
                                  "/api/orders/" + detail.id + "/retry",
                                  "POST",
                                  {},
                                ),
                              ),
                            )
                          }
                        >
                          Retomar recuperação
                        </button>
                      )}
                    </div>
                    <div className="timeline">
                      <h3>Acompanhe as etapas</h3>
                      {(detail.timeline || []).map((step: Row, i: number) => (
                        <div className="timeline-step" key={i}>
                          <span
                            className={
                              i === (detail.timeline?.length || 0) - 1
                                ? "current"
                                : ""
                            }
                          >
                            <Check size={12} />
                          </span>
                          <div>
                            <b>
                              {orderStateLabels[step.to_state] || step.to_state}
                            </b>
                            <p>{step.detail}</p>
                            <small>{date(step.created_at)}</small>
                          </div>
                        </div>
                      ))}
                    </div>
                  </div>
                </div>
              </div>
            ) : (
              <section className="panel">
                <div className="panel-title">
                  <h2>
                    {isSupplier
                      ? "Pedidos com seus produtos"
                      : "Histórico de pedidos"}
                  </h2>
                  <div>
                    <span className="muted">Últimos 100 pedidos</span>
                    <select
                      aria-label="Filtrar pedidos por situação"
                      value={search}
                      onChange={(e) => setSearch(e.target.value)}
                    >
                      <option value="">Todas as situações</option>
                      {Object.entries(orderStateLabels).map(([key, label]) => (
                        <option key={key} value={key}>
                          {label}
                        </option>
                      ))}
                    </select>
                  </div>
                </div>
                {orders.length ? (
                  <table>
                    <thead>
                      <tr>
                        <th>Pedido</th>
                        <th>Recebido em</th>
                        <th>Fornecedores</th>
                        <th>Total</th>
                        <th>Situação</th>
                        <th />
                      </tr>
                    </thead>
                    <tbody>
                      {orders
                        .filter((o) => !search || o.state === search)
                        .map((o) => (
                          <tr key={o.id}>
                            <td>
                              <b>#{o.id.slice(0, 8)}</b>
                            </td>
                            <td>{date(o.created_at)}</td>
                            <td>{o.result.groups.length}</td>
                            <td>{money(o.result.total_cents)}</td>
                            <td>
                              <Badge state={o.state} />
                            </td>
                            <td>
                              <button
                                className="text-button"
                                onClick={() =>
                                  perform(async () =>
                                    setDetail(await api("/api/orders/" + o.id)),
                                  )
                                }
                              >
                                Acompanhar <ArrowUpRight size={14} />
                              </button>
                            </td>
                          </tr>
                        ))}
                    </tbody>
                  </table>
                ) : (
                  <div className="empty">
                    <ClipboardList />
                    <h3>Os próximos pedidos começam aqui.</h3>
                    <p>As compras aparecerão assim que forem recebidas.</p>
                  </div>
                )}
              </section>
            ))}
          {view === "users" && (
            <section className="panel">
              <div className="panel-title">
                <h2>Contas e organizações</h2>
                <div>
                  <button
                    className="secondary"
                    onClick={() =>
                      openForm("Nova organização", "/api/organizations", [
                        { key: "name", label: "Nome" },
                        {
                          key: "kind",
                          label: "Tipo",
                          options: ["SUPPLIER", "RETAILER"],
                        },
                      ])
                    }
                  >
                    Nova organização
                  </button>
                  <button
                    className="primary"
                    onClick={() =>
                      openForm("Cadastrar pessoa", "/api/users", [
                        { key: "name", label: "Nome" },
                        { key: "email", label: "E-mail", type: "email" },
                        {
                          key: "password",
                          label: "Senha inicial",
                          type: "password",
                        },
                        {
                          key: "role",
                          label: "Perfil",
                          options: ["ADMIN", "SUPPLIER", "RETAILER"],
                        },
                        {
                          key: "organization_id",
                          label: "Organização",
                          options: orgs.map((o) => ({
                            value: o.id,
                            label: o.name,
                          })),
                        },
                      ])
                    }
                  >
                    <Plus size={16} /> Nova conta
                  </button>
                </div>
              </div>
              <table>
                <thead>
                  <tr>
                    <th>Pessoa</th>
                    <th>E-mail</th>
                    <th>Perfil</th>
                    <th>Organização</th>
                    <th>Acesso</th>
                  </tr>
                </thead>
                <tbody>
                  {users.map((u) => (
                    <tr key={u.id}>
                      <td>
                        <b>{u.name}</b>
                      </td>
                      <td>{u.email}</td>
                      <td>{u.role}</td>
                      <td>
                        {orgs.find((o) => o.id === u.organization_id)?.name}
                      </td>
                      <td>
                        <button
                          className="text-button"
                          disabled={u.id === user.id}
                          onClick={() =>
                            perform(async () => {
                              await api(
                                "/api/users/" + u.id + "/enabled",
                                "PUT",
                                { enabled: !u.enabled },
                              );
                              await load();
                            })
                          }
                        >
                          {u.enabled ? "Desativar" : "Ativar"}
                        </button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </section>
          )}
          {view === "products" && (
            <section className="panel">
              <div className="panel-title">
                <h2>Produtos canônicos e variantes</h2>
                <button
                  className="primary"
                  onClick={() =>
                    openForm("Criar produto", "/stock/api/catalog/products", [
                      { key: "name", label: "Nome do produto" },
                      { key: "category", label: "Categoria" },
                    ])
                  }
                >
                  <Plus size={16} /> Novo produto
                </button>
              </div>
              <table>
                <thead>
                  <tr>
                    <th>Produto</th>
                    <th>Categoria</th>
                    <th>Variantes / identificadores</th>
                    <th />
                  </tr>
                </thead>
                <tbody>
                  {products.map((p) => (
                    <tr key={p.id}>
                      <td>
                        <b>{p.name}</b>
                      </td>
                      <td>{p.category}</td>
                      <td>
                        {p.variants.map((v: Row) => (
                          <small key={v.id}>
                            {v.name} · {v.id}
                          </small>
                        ))}
                      </td>
                      <td>
                        <button
                          className="text-button"
                          onClick={() =>
                            openForm(
                              "Adicionar variante",
                              "/stock/api/catalog/products/" +
                                p.id +
                                "/variants",
                              [
                                { key: "name", label: "Nome da variante" },
                                { key: "gtin", label: "GTIN", optional: true },
                                { key: "upc", label: "UPC", optional: true },
                                {
                                  key: "manufacturer",
                                  label: "Fabricante",
                                  optional: true,
                                },
                                { key: "mpn", label: "MPN", optional: true },
                              ],
                            )
                          }
                        >
                          Nova variante
                        </button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </section>
          )}
          {view === "audit" && (
            <section className="panel">
              <div className="panel-title">
                <h2>Histórico de operações</h2>
                <div className="search">
                  <Search size={16} />
                  <input
                    aria-label="Correlação da auditoria"
                    placeholder="Identificador do pedido ou operação"
                    value={auditQuery}
                    onChange={(e) => setAuditQuery(e.target.value)}
                  />
                </div>
              </div>
              <table>
                <thead>
                  <tr>
                    <th>Quando</th>
                    <th>Ator</th>
                    <th>Operação</th>
                    <th>Entidade / correlação</th>
                  </tr>
                </thead>
                <tbody>
                  {audit.map((a) => (
                    <tr key={a.id}>
                      <td>{date(a.created_at)}</td>
                      <td>{a.actor}</td>
                      <td>
                        <b>{a.action}</b>
                      </td>
                      <td>
                        <small>{a.entity_id}</small>
                        <small>{a.correlation_id}</small>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
              {!audit.length && (
                <div className="empty">Nenhum registro para este filtro.</div>
              )}
            </section>
          )}
          {view === "lab" && (
            <>
              <div className="notice">
                <FlaskConical size={17} /> Ambiente de avaliação com dados
                sintéticos. Os resultados dependem da execução de cada cenário.
              </div>
              <div className="lab-grid">
                {lab.map((l) => (
                  <section className="panel" key={l.service}>
                    <span className="eyebrow">SERVIÇO</span>
                    <h2>
                      {l.service === "commercial"
                        ? "Pedidos e catálogo"
                        : l.service === "catalog"
                          ? "Estoque e reservas"
                          : "Pagamento simulado"}
                    </h2>
                    <div className="stat-line">
                      <span>Eventos registrados</span>
                      <b>{l.outbox.total}</b>
                    </div>
                    <div className="stat-line">
                      <span>Publicações pendentes</span>
                      <b>{l.outbox.pending}</b>
                    </div>
                    <div className="stat-line">
                      <span>Eventos processados</span>
                      <b>{l.consumer.processed}</b>
                    </div>
                    <div className="stat-line">
                      <span>Entregas recebidas</span>
                      <b>{l.consumer.deliveries}</b>
                    </div>
                    <div className="stat-line">
                      <span>Mensagens com falha</span>
                      <b>{l.consumer.failed}</b>
                    </div>
                    {l.faults.map((f: Row) => (
                      <Badge
                        key={f.name}
                        state={f.name + " · " + f.remaining}
                      />
                    ))}
                    <Field label="Próxima falha controlada">
                      <select id={"fault-" + l.service}>
                        <option value="">Escolha uma operação</option>
                        {(l.service === "payment"
                          ? [
                              "payment_decline",
                              "payment_timeout",
                              "payment_after",
                              "payment_query",
                            ]
                          : l.service === "catalog"
                            ? [
                                "reserve_after",
                                "release_before",
                                "commit_before",
                                "relay_after_publish",
                              ]
                            : [
                                "consumer_after_commit",
                                "before_payment",
                                "orders_pause",
                              ]
                        ).map((x) => (
                          <option key={x}>{x}</option>
                        ))}
                      </select>
                    </Field>
                    <button
                      className="secondary wide"
                      onClick={() =>
                        perform(async () => {
                          const name = (
                            document.getElementById(
                              "fault-" + l.service,
                            ) as HTMLSelectElement
                          ).value;
                          if (!name) throw new Error("Escolha uma operação.");
                          await api(
                            (l.service === "catalog"
                              ? "/stock"
                              : l.service === "payment"
                                ? "/payment"
                                : "") + "/api/lab/faults",
                            "POST",
                            { name, remaining: 1 },
                          );
                          await load();
                          setNotice(
                            "Cenário preparado. Execute a operação correspondente.",
                          );
                        })
                      }
                    >
                      Preparar uma ocorrência
                    </button>
                    {l.faults.length > 0 && (
                      <button
                        className="text-button"
                        onClick={() =>
                          perform(async () => {
                            for (const f of l.faults)
                              await api(
                                (l.service === "catalog"
                                  ? "/stock"
                                  : l.service === "payment"
                                    ? "/payment"
                                    : "") + "/api/lab/faults",
                                "POST",
                                { name: f.name, remaining: 0 },
                              );
                            await load();
                          })
                        }
                      >
                        Remover falhas configuradas
                      </button>
                    )}
                  </section>
                ))}
              </div>
            </>
          )}
          <footer>
            <span>Entreposto · MVP B2B</span>
            <span>Projeto acadêmico · Dados sintéticos · Operação local</span>
          </footer>
        </div>
      </main>
      {compare && (
        <Modal
          label="Comparação de ofertas"
          onDismiss={() => setCompare(null)}
          dismissOnBackdrop
        >
          <button
            className="close"
            aria-label="Fechar comparação"
            onClick={() => setCompare(null)}
          >
            <X />
          </button>
          <span className="eyebrow">COMPARE SUAS OPÇÕES</span>
          <h2>{compare.product_name}</h2>
          <p>{compare.variant_name} · Preços por unidade</p>
          {compare.options.map((o: Row) => (
            <div className="compare-row" key={o.id}>
              <div>
                <b>{o.supplier_name}</b>
                <small>
                  {o.atp} un. disponíveis ·{" "}
                  {o.fresh ? "Inventário atualizado" : "Inventário vencido"}
                </small>
              </div>
              <strong>{money(o.price_cents)}</strong>
              <small>
                Frete + expedição {money(o.freight_cents + o.dispatch_cents)}
              </small>
            </div>
          ))}
          {role === "RETAILER" && (
            <button
              className="primary wide"
              disabled={
                !compare.options.some((o: Row) => o.atp > 0) ||
                (view === "storefront" && !supplier)
              }
              onClick={() => {
                add(compare);
                setCompare(null);
              }}
            >
              Adicionar ao carrinho <Plus size={18} />
            </button>
          )}
        </Modal>
      )}
      {form && (
        <Modal
          label={form.title}
          className="form-modal"
          onDismiss={() => setForm(null)}
        >
          <button
            className="close"
            aria-label="Fechar formulário"
            onClick={() => setForm(null)}
          >
            <X />
          </button>
          <h2>{form.title}</h2>
          <form
            onSubmit={(e) => {
              e.preventDefault();
              perform(async () => {
                const body: Row = {};
                for (const f of form.fields) {
                  const v =
                    formData[f.key] ??
                    f.default ??
                    (f.options
                      ? typeof f.options[0] === "string"
                        ? f.options[0]
                        : f.options[0]?.value
                      : "");
                  body[f.key] =
                    f.type === "number"
                      ? Number(v)
                      : v === "" && f.optional
                        ? null
                        : v;
                }
                await api(form.path, form.method, body);
                setForm(null);
                await load();
                setStores(await api("/api/storefronts"));
                setNotice("Alteração salva com sucesso.");
              });
            }}
          >
            {form.fields.map((f: Row) => (
              <Field key={f.key} label={f.label}>
                {f.options ? (
                  <select
                    value={formData[f.key] ?? f.default}
                    onChange={(e) =>
                      setFormData({ ...formData, [f.key]: e.target.value })
                    }
                  >
                    {f.options.map((o: any) => (
                      <option
                        key={typeof o === "string" ? o : o.value}
                        value={typeof o === "string" ? o : o.value}
                      >
                        {typeof o === "string" ? o : o.label}
                      </option>
                    ))}
                  </select>
                ) : (
                  <input
                    type={f.type || "text"}
                    required={!f.optional}
                    value={formData[f.key] ?? f.default ?? ""}
                    onChange={(e) =>
                      setFormData({ ...formData, [f.key]: e.target.value })
                    }
                  />
                )}
              </Field>
            ))}
            {error && <div className="alert">{error}</div>}
            <button className="primary wide" disabled={busy}>
              Salvar alteração <Check size={17} />
            </button>
          </form>
        </Modal>
      )}
    </div>
  );
}
createRoot(document.getElementById("root")!).render(<App />);
