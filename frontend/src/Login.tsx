import { useState } from "react";
import {
  ArrowRight,
  Box,
  Boxes,
  FlaskConical,
  Package,
  Store,
} from "lucide-react";
import { createApi, type Session } from "./api";
import { Field } from "./ui";

const api = createApi();

export function Login({ onLogin }: { onLogin: (session: Session) => void }) {
  const [email, setEmail] = useState("lojista1@example.test");
  const [password, setPassword] = useState("DemoLocal!2026");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);

  async function signIn() {
    setError("");
    setBusy(true);
    try {
      onLogin(
        await api<Session>("/api/auth/login", "POST", { email, password }),
      );
    } catch (error) {
      setError((error as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="login">
      <section className="login-story">
        <div className="brand">
          <Box />
          <strong>
            entreposto<span>OPERAÇÕES B2B</span>
          </strong>
        </div>
        <h1>Catálogo, estoque e pedidos B2B</h1>
        <div className="login-visual">
          <div>
            <Package />
            <span>Fornecedor</span>
          </div>
          <ArrowRight />
          <div>
            <Boxes />
            <span>Entreposto</span>
          </div>
          <ArrowRight />
          <div>
            <Store />
            <span>Lojista</span>
          </div>
        </div>
        <small>Projeto acadêmico · Uni-FACEF · Dados sintéticos</small>
      </section>
      <section className="login-panel">
        <div>
          <h2>Entrar no Entreposto</h2>
          <form
            onSubmit={(e) => {
              e.preventDefault();
              void signIn();
            }}
          >
            <Field label="E-mail">
              <input
                type="email"
                autoComplete="username"
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                required
              />
            </Field>
            <Field label="Senha">
              <input
                type="password"
                autoComplete="current-password"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                required
              />
            </Field>
            {error && (
              <div role="alert" className="alert">
                {error}
              </div>
            )}
            <button className="primary wide" disabled={busy}>
              Entrar na plataforma <ArrowRight size={18} />
            </button>
          </form>
          <div className="demo-note">
            <FlaskConical size={18} />
            <div>
              <b>Ambiente de demonstração</b>
              <p>
                Contas: lojista1, fornecedor1 ou admin, todas com @example.test.
                <br />
                Senha local: DemoLocal!2026
              </p>
            </div>
          </div>
        </div>
      </section>
    </div>
  );
}
