import { useRef, useState, useEffect } from "react";
import { Send } from "lucide-react";
import { Title, Notice } from "./ui";
import { notices } from "./api";

const fields = [
  "X-RateLimit-Limit",
  "X-RateLimit-Remaining",
  "X-RateLimit-Refill-Rate",
  "Retry-After",
];
type Result = { status: number; ms: number; headers: string[]; body: string };
export function validRequest(path: string, count: number) {
  const route = path.split("?")[0];
  return (
    Number.isInteger(count) &&
    count >= 1 &&
    count <= 20 &&
    path.length <= 2048 &&
    /^\/gateway\/(?:[\w.~-]|%20|\/)+$/.test(route) &&
    !route.includes("//") &&
    !route.split("/").some((v) => v === "." || v === "..") &&
    !/[\s#\\]/.test(path)
  );
}
async function preview(res: Response) {
  if (!res.body) return "";
  const reader = res.body.getReader(),
    decoder = new TextDecoder();
  let left = 32768,
    text = "";
  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done) return text + decoder.decode();
      text += decoder.decode(value.subarray(0, left), { stream: true });
      left -= value.length;
      if (left < 0) return text + "… [truncated]";
    }
  } finally {
    await reader.cancel();
  }
}
export async function send(
  path: string,
  key: string,
  method: string,
  body: string | undefined,
  signal: AbortSignal,
) {
  if (!validRequest(path, 1)) throw Error("Invalid gateway path");
  const start = performance.now();
  const res = await fetch(path, {
    method,
    body,
    signal: AbortSignal.any([signal, AbortSignal.timeout(15000)]),
    cache: "no-store",
    credentials: "omit",
    redirect: "error",
    headers: {
      "X-API-Key": key,
      ...(body !== undefined ? { "Content-Type": "application/json" } : {}),
    },
  });
  const text = await preview(res);
  return {
    status: res.status,
    ms: Math.round(performance.now() - start),
    headers: fields.map((h) => res.headers.get(h) ?? "—"),
    body: text,
  };
}
export function Playground() {
  const [method, choose] = useState("GET"),
    [busy, setBusy] = useState(false),
    [error, warn] = useState("");
  const [results, set] = useState<Result[]>([]);
  const ref = useRef<AbortController | null>(null);
  useEffect(() => () => ref.current?.abort(), []);
  const writes = ["POST", "PUT", "PATCH"].includes(method);
  return (
    <>
      <Title
        title="Playground"
        subtitle="Send live requests through your gateway. Each admission consumes one token."
      />
      <section>
        <form
          autoComplete="off"
          onSubmit={async (e) => {
            e.preventDefault();
            if (busy) return;
            const data = new FormData(e.currentTarget);
            const path = String(data.get("path")),
              key = String(data.get("key")),
              count = Number(data.get("count"));
            const body = writes ? String(data.get("body")) : undefined;
            warn("");
            set([]);
            if (!validRequest(path, count))
              return warn("Enter a safe /gateway/ path and 1–20 requests.");
            if (body !== undefined) {
              try {
                JSON.parse(body);
              } catch {
                return warn("Enter valid JSON.");
              }
            }
            if (
              count > 1 &&
              !["GET", "HEAD"].includes(method) &&
              !confirm("Send " + count + " live requests? Changes may repeat.")
            )
              return;
            const controller = new AbortController();
            ref.current = controller;
            setBusy(true);
            try {
              for (let i = 0; i < count && !controller.signal.aborted; i++) {
                const result = await send(
                  path,
                  key,
                  method,
                  body,
                  controller.signal,
                );
                set((prev) => [...prev, result]);
                if (result.status === 401 || result.status >= 500) break;
              }
            } catch {
              warn(
                "Request interrupted or timed out. Check upstream state before retrying.",
              );
            } finally {
              setBusy(false);
            }
          }}
        >
          <label>
            API key
            <input
              required
              name="key"
              type="password"
              autoComplete="off"
              maxLength={47}
              placeholder="rlx_…"
              disabled={busy}
            />
          </label>
          <div className="inlineForm">
            <label>
              Method
              <select
                disabled={busy}
                value={method}
                onChange={(e) => choose(e.target.value)}
              >
                {["GET", "POST", "PUT", "PATCH", "DELETE", "HEAD"].map((m) => (
                  <option key={m}>{m}</option>
                ))}
              </select>
            </label>
            <label className="grow">
              Gateway path
              <input
                name="path"
                required
                defaultValue="/gateway/products/1"
                maxLength={2048}
                disabled={busy}
              />
            </label>
            <label>
              Requests
              <input
                disabled={busy}
                name="count"
                required
                type="number"
                min={1}
                max={20}
                defaultValue={1}
              />
            </label>
          </div>
          {writes && (
            <label>
              JSON body
              <textarea
                name="body"
                required
                rows={5}
                disabled={busy}
                defaultValue="{}"
              />
            </label>
          )}
          <div className="between">
            <p>
              Up to 20 sequential requests. Stops on 401, server or network
              errors.
            </p>
            <button disabled={busy}>
              <Send />
              {busy ? "Sending…" : "Send"}
            </button>
          </div>
          <Notice error={error} />
        </form>
      </section>
      <section>
        <h2>Responses</h2>
        {!results.length && (
          <div className="empty">
            {busy
              ? "Waiting for response…"
              : "Send a request to see the result."}
          </div>
        )}
        {results.map((r, i) => (
          <details key={i} open={results.length === 1}>
            <summary>
              #{i + 1} · HTTP {r.status} · {r.ms} ms ·{" "}
              {r.status === 401 ? "Check your API key." : notices[r.status]}
            </summary>
            {fields.map((h, j) => (
              <div className="between" key={h}>
                <code>{h}</code>
                {r.headers[j]}
              </div>
            ))}
            <pre>{r.body || "(empty body)"}</pre>
          </details>
        ))}
      </section>
    </>
  );
}
