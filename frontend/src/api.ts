import axios from "axios";
import { createContext, useContext, useEffect, useState } from "react";

export type User = {
  id: number;
  name: string;
  email: string;
  role: "USER" | "ADMIN";
  plan: string;
};
export type Plan = {
  id: number;
  name: string;
  refillRate: number;
  burstCapacity: number;
};
export type Key = {
  id: number;
  name: string;
  keyPrefix: string;
  createdAt: string;
  status: "ACTIVE" | "REVOKED";
};
export type RouteConfig = {
  id: number;
  name: string;
  pathPrefix: string;
  targetUrl: string;
  enabled: boolean;
};
export type Page = { page: number; size: number; totalElements: number };
export type Metrics = {
  totalRequests: number;
  admittedRequests: number;
  rateLimitedRequests: number;
  errorCount: number;
  rejectionRate: number;
  averageLatencyMs: number;
};
export type Bucket = { bucketStart: string; metrics: Metrics };
export const publicApi = axios.create({ baseURL: "/api/v1", timeout: 15000 });
export function management(token: string) {
  const api = axios.create({
    baseURL: "/api/v1",
    timeout: 15000,
    headers: { Authorization: "Bearer " + token },
  });
  return api;
}
export const Session = createContext<{
  user: User;
  api: ReturnType<typeof management>;
  logout: () => void;
} | null>(null);
export function useSession() {
  const session = useContext(Session);
  if (!session) throw new Error("Session required");
  return session;
}
export const notices: Record<number, string> = {
  400: "Check the supplied values and try again.",
  401: "Authentication failed. Check your credentials.",
  403: "You don’t have permission for this action.",
  404: "Resource not found.",
  409: "That email or route prefix is already in use.",
  413: "Request too large.",
  429: "Rate limit reached.",
  502: "Could not connect to the upstream service.",
  503: "Service unavailable. Try again later.",
  504: "The upstream service timed out.",
};
export function message(error: unknown) {
  if (axios.isAxiosError(error) && error.response)
    return (
      notices[error.response.status] ||
      "Request failed. Check the current state before retrying."
    );
  return "Could not confirm the result. Check your connection and refresh before retrying.";
}
export function useData<T>(path: string) {
  const { api } = useSession();
  const [version, setVersion] = useState(0);
  const [result, setResult] = useState<{
    path: string;
    version: number;
    data?: T;
    error?: string;
  }>();
  useEffect(() => {
    const ctrl = new AbortController();
    api
      .get<T>(path, { signal: ctrl.signal })
      .then((r) => {
        if (!ctrl.signal.aborted) setResult({ path, version, data: r.data });
      })
      .catch((e) => {
        if (!ctrl.signal.aborted)
          setResult({ path, version, error: message(e) });
      });
    return () => ctrl.abort();
  }, [api, path, version]);
  return {
    ...(result?.path === path && result.version === version ? result : {}),
    refresh: () => setVersion((v) => v + 1),
  };
}
export function useAction() {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [success, setSuccess] = useState("");
  async function run(work: () => Promise<void>, confirmation = "") {
    if (busy) return;
    setBusy(true);
    setError("");
    setSuccess("");
    try {
      await work();
      setSuccess(confirmation);
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }
  return {
    busy,
    error,
    success,
    run,
    clear: () => {
      setError("");
      setSuccess("");
    },
  };
}
