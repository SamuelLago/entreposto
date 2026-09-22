export type Role = "ADMIN" | "SUPPLIER" | "RETAILER";

export type Session = {
  token: string;
  user: { id: string; name: string; role: Role; organization_id: string };
};

export function createApi(token?: string) {
  return async function api<T = any>(
    path: string,
    method = "GET",
    body?: unknown,
    headers: Record<string, string> = {},
    signal?: AbortSignal,
  ): Promise<T> {
    const response = await fetch(path, {
      method,
      signal,
      headers: {
        ...(body === undefined ? {} : { "Content-Type": "application/json" }),
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
        ...headers,
      },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    if (!response.ok) {
      const problem = await response.json().catch(() => null);
      throw new Error(
        problem?.message || `Operação indisponível (${response.status}).`,
      );
    }
    return response.json();
  };
}
