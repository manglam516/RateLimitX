import { useState } from "react";
import { Copy, Plus } from "lucide-react";
import {
  useData,
  useAction,
  useSession,
  type User,
  type Page,
  type Plan,
  type Key,
  type RouteConfig,
} from "./api";
import { Modal, Notice, Pager, State, Title } from "./ui";

function Status({ active, labels }: { active: boolean; labels: string[] }) {
  return (
    <span className={active ? "badge on" : "badge"}>
      {labels[active ? 0 : 1]}
    </span>
  );
}
export function Keys() {
  const { api } = useSession();
  const [page, go] = useState(0),
    [creating, create] = useState(false),
    [secret, reveal] = useState(""),
    [copy, label] = useState("");
  const keys = useData<Page & { keys: Key[] }>("/keys?size=10&page=" + page);
  const action = useAction();
  function dismiss() {
    if (!action.busy) {
      create(false);
      reveal("");
      label("");
      action.clear();
    }
  }
  return (
    <>
      <Title
        title="API keys"
        subtitle="Manage credentials for your gateway requests."
      >
        <button
          onClick={() => {
            action.clear();
            create(true);
          }}
        >
          <Plus />
          Generate key
        </button>
      </Title>
      {!creating && <Notice {...action} />}
      <section>
        {!keys.data ? (
          <State {...keys} />
        ) : (
          <>
            {!keys.data.keys.length && (
              <div className="empty">
                Generate your first key to access the gateway.
              </div>
            )}
            {keys.data.keys.map((k) => (
              <div className="item" key={k.id}>
                <div>
                  <h3>{k.name}</h3>
                  <code>{k.keyPrefix}…</code>
                  <p>Created {new Date(k.createdAt).toLocaleString()}</p>
                </div>
                <Status
                  active={k.status === "ACTIVE"}
                  labels={["Active", "Revoked"]}
                />
                {k.status === "ACTIVE" && (
                  <button
                    className="soft danger"
                    disabled={action.busy}
                    onClick={() => {
                      if (confirm("Permanently revoke " + k.name + "?"))
                        action.run(async () => {
                          await api.delete("/keys/" + k.id);
                          keys.refresh();
                        }, "Key revoked.");
                    }}
                  >
                    Revoke
                  </button>
                )}
              </div>
            ))}
            <Pager data={keys.data} go={go} />
          </>
        )}
      </section>
      {creating && (
        <Modal
          title={secret ? "Save your API key" : "Generate key"}
          close={dismiss}
        >
          {secret ? (
            <>
              <p>
                This is the only time you can view this key. Save it in a
                password manager.
              </p>
              <code className="secret">{secret}</code>
              <div className="between">
                <button
                  className="soft"
                  onClick={async () => {
                    try {
                      await navigator.clipboard.writeText(secret);
                      label("Copied");
                    } catch {
                      label("Select and copy manually");
                    }
                  }}
                >
                  <Copy />
                  {copy || "Copy key"}
                </button>
                <button onClick={dismiss}>Done</button>
              </div>
            </>
          ) : (
            <form
              onSubmit={(e) => {
                e.preventDefault();
                const name = String(
                  new FormData(e.currentTarget).get("name"),
                ).trim();
                action.run(async () => {
                  const r = await api.post("/keys", { name });
                  reveal(r.data.apiKey);
                  go(0);
                  keys.refresh();
                });
              }}
            >
              <label>
                Key name
                <input
                  name="name"
                  required
                  maxLength={100}
                  pattern=".*\S.*"
                  placeholder="Local development"
                />
              </label>
              <Notice {...action} />
              <button disabled={action.busy}>Generate key</button>
            </form>
          )}
        </Modal>
      )}
    </>
  );
}

export function Accounts() {
  const { api } = useSession();
  const [page, go] = useState(0);
  const users = useData<Page & { users: User[] }>(
    "/admin/users?size=10&page=" + page,
  );
  const plans = useData<Plan[]>("/plans");
  const action = useAction();
  return (
    <>
      <Title title="Users" subtitle="Assign a subscription to each account." />
      <Notice {...action} />
      <section>
        {!users.data ? (
          <State {...users} />
        ) : !plans.data ? (
          <State {...plans} />
        ) : (
          <>
            {!users.data.users.length && <p>No accounts found.</p>}
            {users.data.users.map((u) => (
              <div key={u.id} className="item">
                <div>
                  <h3>{u.name}</h3>
                  <p>
                    {u.email} · {u.role}
                  </p>
                </div>
                <select
                  aria-label={"Plan for " + u.email}
                  disabled={action.busy}
                  value={u.plan}
                  onChange={(e) => {
                    const plan = plans.data!.find(
                      (p) => p.name === e.target.value,
                    )!;
                    if (confirm("Assign " + plan.name + " to " + u.email + "?"))
                      action.run(async () => {
                        await api.patch("/admin/users/" + u.id + "/plan", {
                          planId: plan.id,
                        });
                        users.refresh();
                      }, "Subscription updated.");
                  }}
                >
                  {plans.data!.map((p) => (
                    <option key={p.id}>{p.name}</option>
                  ))}
                </select>
              </div>
            ))}
            <Pager data={users.data} go={go} />
          </>
        )}
      </section>
    </>
  );
}
export function Plans() {
  const { api } = useSession();
  const plans = useData<Plan[]>("/plans");
  const action = useAction();
  return (
    <>
      <Title
        title="Plans"
        subtitle="Updates affect every user on the selected plan."
      />
      <Notice {...action} />
      {!plans.data ? (
        <State {...plans} />
      ) : !plans.data.length ? (
        <p>No subscriptions found.</p>
      ) : (
        plans.data.map((p) => (
          <section key={p.id}>
            <h2>{p.name}</h2>
            <form
              className="inlineForm"
              onSubmit={(e) => {
                e.preventDefault();
                const data = new FormData(e.currentTarget);
                const changes = Object.fromEntries(
                  Object.entries({
                    refillRate: Number(data.get("rate")),
                    burstCapacity: Number(data.get("burst")),
                  }).filter(([field, n]) => p[field as keyof Plan] !== n),
                );
                if (
                  Object.keys(changes).length &&
                  confirm("Update " + p.name + " for all subscribers?")
                )
                  action.run(async () => {
                    await api.patch("/admin/plans/" + p.id, changes);
                    plans.refresh();
                  }, "Plan updated.");
              }}
            >
              <label>
                Refill rate (tokens/s)
                <input
                  type="number"
                  name="rate"
                  min="1"
                  max="1000000"
                  required
                  defaultValue={p.refillRate}
                />
              </label>
              <label>
                Burst capacity
                <input
                  type="number"
                  name="burst"
                  min="1"
                  max="1000000"
                  required
                  defaultValue={p.burstCapacity}
                />
              </label>
              <button disabled={action.busy}>Save changes</button>
            </form>
          </section>
        ))
      )}
    </>
  );
}

export function Routing() {
  const path = "/admin/routes";
  const { api } = useSession();
  const [page, go] = useState(0);
  const routes = useData<Page & { items: RouteConfig[] }>(
    path + "?size=10&page=" + page,
  );
  const [editing, edit] = useState<RouteConfig | null | undefined>();
  const action = useAction();
  function open(route: RouteConfig | null) {
    action.clear();
    edit(route);
  }
  return (
    <>
      <Title
        title="Routes"
        subtitle="Map gateway prefixes to approved upstream origins."
      >
        <button onClick={() => open(null)}>
          <Plus />
          Create route
        </button>
      </Title>
      {editing === undefined && <Notice {...action} />}
      <section>
        {!routes.data ? (
          <State {...routes} />
        ) : (
          <>
            {!routes.data.items.length && (
              <div className="empty">No routes configured.</div>
            )}
            {routes.data.items.map((r) => (
              <div key={r.id} className="item">
                <div>
                  <h3>{r.name}</h3>
                  <code>{r.pathPrefix}</code>
                  <p>{r.targetUrl}</p>
                </div>
                <Status active={r.enabled} labels={["Enabled", "Disabled"]} />
                <div className="row">
                  <button
                    className="soft"
                    disabled={action.busy}
                    onClick={() => open(r)}
                  >
                    Edit
                  </button>
                  <button
                    className="soft"
                    disabled={action.busy}
                    onClick={() => {
                      if (r.enabled && !confirm("Disable " + r.name + "?"))
                        return;
                      action.run(async () => {
                        const url = path + "/" + r.id;
                        if (r.enabled) await api.delete(url);
                        else await api.patch(url, { enabled: true });
                        routes.refresh();
                      }, "Route updated.");
                    }}
                  >
                    {r.enabled ? "Disable" : "Enable"}
                  </button>
                </div>
              </div>
            ))}
            <Pager data={routes.data} go={go} />
          </>
        )}
      </section>
      {editing !== undefined && (
        <Modal
          title={editing ? "Edit route" : "Create route"}
          close={() => {
            if (!action.busy) {
              edit(undefined);
              action.clear();
            }
          }}
        >
          <form
            onSubmit={(e) => {
              e.preventDefault();
              const data = new FormData(e.currentTarget);
              const body = {
                name: String(data.get("name")).trim(),
                pathPrefix: String(data.get("prefix")).trim(),
                targetUrl: String(data.get("url")).trim(),
              };
              action.run(async () => {
                if (editing) {
                  const changes = Object.fromEntries(
                    Object.entries(body).filter(
                      ([k, v]) => editing[k as keyof RouteConfig] !== v,
                    ),
                  );
                  if (Object.keys(changes).length)
                    await api.patch(path + "/" + editing.id, changes);
                } else {
                  await api.post(path, {
                    ...body,
                    enabled: data.has("enabled"),
                  });
                  go(0);
                }
                edit(undefined);
                routes.refresh();
              }, "Route saved.");
            }}
          >
            <label>
              Name
              <input
                required
                maxLength={100}
                name="name"
                defaultValue={editing?.name}
              />
            </label>
            <label>
              Path prefix
              <input
                required
                maxLength={255}
                name="prefix"
                pattern="/gateway/.+"
                placeholder="/gateway/products"
                defaultValue={editing?.pathPrefix}
              />
            </label>
            <label>
              Approved origin
              <input
                type="url"
                required
                maxLength={512}
                name="url"
                placeholder="http://127.0.0.1:18081"
                defaultValue={editing?.targetUrl}
              />
            </label>
            {!editing && (
              <label className="row">
                <input type="checkbox" name="enabled" />
                Enable immediately
              </label>
            )}
            <Notice {...action} />
            <button disabled={action.busy}>Save route</button>
          </form>
        </Modal>
      )}
    </>
  );
}
