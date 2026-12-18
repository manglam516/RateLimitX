import { useState } from "react";
import {
  AreaChart,
  Area,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
  CartesianGrid,
} from "recharts";
import {
  Activity,
  CheckCheck,
  Ban,
  Timer,
  RefreshCw,
  TriangleAlert,
  Layers,
} from "lucide-react";
import {
  useData,
  type Plan,
  type User,
  type Bucket,
  type Metrics,
} from "./api";
import { State, Title } from "./ui";

function Subscription() {
  const plans = useData<Plan[]>("/plans"),
    me = useData<User>("/users/me");
  const plan = plans.data?.find((p) => p.name === me.data?.plan);
  return (
    <section className="subscription">
      {plan ? (
        <>
          <small>
            <Layers /> Current plan
          </small>
          <h2>{plan.name}</h2>
          <div className="row gap-10">
            <div>
              Refill rate<strong>{plan.refillRate} tokens/s</strong>
            </div>
            <div>
              Burst capacity<strong>{plan.burstCapacity} tokens</strong>
            </div>
          </div>
          <p>All of your keys share one bucket.</p>
        </>
      ) : (
        <State
          error={
            plans.error ||
            me.error ||
            (plans.data && me.data ? "Plan unavailable" : "")
          }
          refresh={() => {
            plans.refresh();
            me.refresh();
          }}
        />
      )}
    </section>
  );
}
export function series(
  buckets: Bucket[],
  from: number,
  to: number,
  hourly: boolean,
) {
  const step = hourly ? 3600000 : 86400000;
  const index = new Map(
    buckets.map((b) => [Date.parse(b.bucketStart), b.metrics]),
  );
  const points = [];
  for (let t = Math.floor(from / step) * step; t < to; t += step) {
    const m = index.get(t);
    points.push({
      time: new Date(t)
        .toISOString()
        .slice(5, hourly ? 16 : 10)
        .replace("T", " "),
      Requests: m?.totalRequests ?? 0,
      Limited: m?.rateLimitedRequests ?? 0,
    });
  }
  return points;
}
export default function Overview({ system = false }: { system?: boolean }) {
  const [days, period] = useState(1),
    [to, end] = useState(Date.now);
  const from = to - days * 86400000;
  const base = (system ? "/admin" : "") + "/analytics/";
  const query =
    "?" +
    new URLSearchParams({
      from: new Date(from).toISOString(),
      to: new Date(to).toISOString(),
    });
  const summary = useData<{ metrics: Metrics }>(base + "summary" + query);
  const usage = useData<{ buckets: Bucket[] }>(
    base + "usage" + query + "&interval=" + (days === 1 ? "hour" : "day"),
  );
  const m = summary.data?.metrics;
  const refresh = () => end(Date.now());
  const stats = m
    ? ([
        [Activity, "Total requests", m.totalRequests],
        [CheckCheck, "Admitted", m.admittedRequests],
        [Ban, "Rate limited", m.rateLimitedRequests],
        [TriangleAlert, "Errors", m.errorCount],
        [Timer, "Avg. latency", m.averageLatencyMs.toFixed(1) + " ms"],
      ] as const)
    : [];
  return (
    <>
      <Title
        title={system ? "System usage" : "Overview"}
        subtitle={
          system
            ? "Gateway activity across all users."
            : "Your gateway traffic and subscription."
        }
      >
        <div className="row">
          <select
            aria-label="Time range"
            value={days}
            onChange={(e) => {
              period(+e.target.value);
              refresh();
            }}
          >
            <option value="1">Last 24 hours</option>
            <option value="7">Last 7 days</option>
            <option value="30">Last 30 days</option>
          </select>
          <button className="soft" onClick={refresh} aria-label="Refresh">
            <RefreshCw />
          </button>
        </div>
      </Title>
      {m ? (
        <div className="stats">
          {stats.map(([Icon, label, value]) => (
            <section key={label}>
              <Icon />
              <p>{label}</p>
              <strong>{value.toLocaleString()}</strong>
            </section>
          ))}
        </div>
      ) : (
        <State error={summary.error} refresh={refresh} />
      )}
      <section>
        <div className="between">
          <h2>Request traffic</h2>
          <small>{days === 1 ? "Hourly" : "Daily"} · UTC</small>
        </div>
        {!usage.data ? (
          <State error={usage.error} refresh={refresh} />
        ) : !usage.data.buckets.length ? (
          <div className="empty">
            <Activity />
            No recorded traffic in this period.
          </div>
        ) : (
          <div className="mt-6">
            <div className="row mb-4">
              <span className="dot" />
              Requests
              <span className="dot orange" />
              Limited
            </div>
            <ResponsiveContainer width="100%" height={240}>
              <AreaChart
                data={series(usage.data.buckets, from, to, days === 1)}
              >
                <CartesianGrid vertical={false} stroke="#e5ebf1" />
                <XAxis
                  dataKey="time"
                  minTickGap={36}
                  tickLine={false}
                  axisLine={false}
                  tickFormatter={(s) => (days === 1 ? s.slice(6) : s)}
                />
                <YAxis
                  width={48}
                  allowDecimals={false}
                  axisLine={false}
                  tickLine={false}
                />
                <Tooltip />
                <Area
                  isAnimationActive={false}
                  dot={{ r: 2 }}
                  dataKey="Requests"
                  stroke="#078378"
                  fill="#15baa8"
                  strokeWidth={2}
                  fillOpacity={0.14}
                />
                <Area
                  isAnimationActive={false}
                  dot={{ r: 2 }}
                  dataKey="Limited"
                  stroke="#e98442"
                  fill="#ffbc82"
                  strokeWidth={2}
                />
              </AreaChart>
            </ResponsiveContainer>
          </div>
        )}
        <p>
          Best-effort logs can lag or be dropped. Missing intervals show zero
          recorded requests.
        </p>
      </section>
      <div className="grid gap-5 md:grid-cols-2">
        {!system && <Subscription key={to} />}
        {m && (
          <section>
            <h2>Rejection rate</h2>
            <strong className="figure">
              {(m.rejectionRate * 100).toFixed(2)}%
            </strong>
            <progress max="1" value={m.rejectionRate} />
            <p>
              Rate limited as a share of admission decisions. Admitted requests
              may still fail upstream.
            </p>
          </section>
        )}
      </div>
    </>
  );
}
