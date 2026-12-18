import { lazy, Suspense, useState, useEffect, useRef } from "react";
import { Link, NavLink, Navigate, Routes, Route } from "react-router-dom";
import {
  LayoutDashboard,
  KeyRound,
  Terminal,
  Users,
  Layers,
  Waypoints,
  ChartColumn,
  LogOut,
  ArrowRight,
} from "lucide-react";
import {
  management,
  publicApi,
  Session,
  useAction,
  useSession,
  type User,
} from "./api";
import { Brand, State, Notice } from "./ui";
import { Keys, Plans, Accounts, Routing } from "./resources";
import { Playground } from "./Playground";
const Overview = lazy(() => import("./Overview"));
type Login = { user: User; api: ReturnType<typeof management>; until: number };
function Auth({
  register,
  signIn,
  expired,
}: {
  register: boolean;
  signIn: (s: Login) => void;
  expired: boolean;
}) {
  const action = useAction();
  const active = useRef(true);
  useEffect(
    () => () => {
      active.current = false;
    },
    [],
  );
  return (
    <main className="auth">
      <section className="art">
        <Brand />
        <div>
          <small>DEVELOPER CONSOLE</small>
          <h1>
            One gateway.
            <br />
            <span>Every request.</span>
          </h1>
        </div>
        <svg viewBox="0 0 560 270" aria-hidden="true">
          {Array.from({ length: 17 }, (_, i) => (
            <path
              key={i}
              fill="none"
              stroke="#48ebcd"
              opacity={0.25 + i / 24}
              d={
                "M0 " +
                (15 * i + 12) +
                " C190 " +
                (i * 15 + 12) +
                " 148 135 280 135 S390 " +
                (252 - i * 15) +
                " 560 " +
                (252 - i * 15)
              }
            />
          ))}
          <g transform="translate(280,135) rotate(45)">
            {[132, 106, 80].map((n) => (
              <rect
                key={n}
                x={-n / 2}
                y={-n / 2}
                width={n}
                height={n}
                rx="16"
                fill="#102e39"
                stroke="#50e2c3"
              />
            ))}
          </g>
          <path
            fill="#50e2c3"
            d="M256 145l15-24h10l-15 24zm15 4 17-28h15l-17 28z"
          />
        </svg>
      </section>
      <section className="login">
        <Brand />
        <h1>{register ? "Create account" : "Sign in"}</h1>
        <p>
          {register
            ? "Set up your developer workspace."
            : "Access your RateLimitX workspace."}
        </p>
        <form
          onSubmit={(e) => {
            e.preventDefault();
            const fields = new FormData(e.currentTarget);
            const email = String(fields.get("email")).trim(),
              password = String(fields.get("password"));
            action.run(async () => {
              if (register)
                await publicApi.post("/auth/register", {
                  email,
                  password,
                  name: String(fields.get("name")).trim(),
                });
              if (!active.current) return;
              const start = Date.now();
              const { data } = await publicApi.post("/auth/login", {
                email,
                password,
              });
              const api = management(data.accessToken);
              const { data: user } = await api.get<User>("/users/me");
              if (active.current)
                signIn({ api, user, until: start + data.expiresIn * 1000 });
            });
          }}
        >
          {register && (
            <label>
              Name
              <input required name="name" maxLength={100} autoComplete="name" />
            </label>
          )}
          <label>
            Email address
            <input
              required
              name="email"
              type="email"
              autoComplete="email"
              placeholder="you@example.com"
            />
          </label>
          <label>
            Password
            <input
              required
              name="password"
              type="password"
              autoComplete={register ? "new-password" : "current-password"}
            />
            {register && <p>At least 8 characters, up to 72 UTF-8 bytes.</p>}
          </label>
          <Notice
            error={
              action.error || (expired ? "Session expired. Sign in again." : "")
            }
          />
          <button disabled={action.busy}>
            {action.busy
              ? "Please wait…"
              : register
                ? "Create account"
                : "Sign in"}
            <ArrowRight />
          </button>
        </form>
        <p>
          {register ? "Already registered?" : "New to RateLimitX?"}{" "}
          <Link to={register ? "/login" : "/register"}>
            {register ? "Sign in" : "Create account"}
          </Link>
        </p>
      </section>
    </main>
  );
}
const workspace = [
  ["/", "Overview", LayoutDashboard],
  ["/keys", "API keys", KeyRound],
  ["/playground", "Playground", Terminal],
] as const;
const administration = [
  ["/admin", "System usage", ChartColumn],
  ["/admin/users", "Users", Users],
  ["/admin/plans", "Plans", Layers],
  ["/admin/routes", "Routes", Waypoints],
] as const;
function Console() {
  const { user, logout } = useSession();
  const admin = user.role === "ADMIN";
  function links(items: typeof workspace | typeof administration) {
    return items.map(([to, label, Icon]) => (
      <NavLink end key={to} to={to}>
        <Icon />
        {label}
      </NavLink>
    ));
  }
  return (
    <div className="shell">
      <aside>
        <Brand />
        <nav>
          <small>Workspace</small>
          {links(workspace)}
          {admin && (
            <>
              <small>Administration</small>
              {links(administration)}
            </>
          )}
        </nav>
      </aside>
      <div className="content">
        <div className="bar">
          <span className="row">
            <span className="avatar">
              {user.name.slice(0, 1).toUpperCase()}
            </span>
            {user.name}
            <small>{user.role}</small>
          </span>
          <button className="icon" title="Sign out" onClick={logout}>
            <LogOut />
          </button>
        </div>
        <main>
          <Suspense fallback={<State />}>
            <Routes>
              <Route path="/" element={<Overview />} />
              <Route path="/keys" element={<Keys />} />
              <Route path="/playground" element={<Playground />} />
              {admin && (
                <>
                  <Route
                    path="/admin"
                    element={<Overview key="system" system />}
                  />
                  <Route path="/admin/users" element={<Accounts />} />
                  <Route path="/admin/plans" element={<Plans />} />
                  <Route path="/admin/routes" element={<Routing />} />
                </>
              )}
              <Route path="*" element={<Navigate replace to="/" />} />
            </Routes>
          </Suspense>
        </main>
      </div>
    </div>
  );
}
export function App() {
  const [session, set] = useState<Login | null>(null);
  const [expired, mark] = useState(false);
  const current = useRef<Login | null>(null);
  function logout(expired = false) {
    current.current = null;
    mark(expired);
    set(null);
  }
  function signIn(s: Login) {
    current.current = s;
    s.api.interceptors.response.use(undefined, (e) => {
      if (current.current === s && e.response?.status === 401) logout(true);
      return Promise.reject(e);
    });
    mark(false);
    set(s);
  }
  useEffect(() => {
    if (!session) return;
    const timer = setTimeout(
      () => {
        if (current.current === session) logout(true);
      },
      Math.max(0, session.until - Date.now()),
    );
    return () => clearTimeout(timer);
  }, [session]);
  return session ? (
    <Session.Provider value={{ ...session, logout: () => logout() }}>
      <Console />
    </Session.Provider>
  ) : (
    <Routes>
      <Route
        path="/register"
        element={
          <Auth key="register" register signIn={signIn} expired={false} />
        }
      />
      <Route
        path="/login"
        element={
          <Auth
            key="login"
            register={false}
            signIn={signIn}
            expired={expired}
          />
        }
      />
      <Route path="*" element={<Navigate replace to="/login" />} />
    </Routes>
  );
}
