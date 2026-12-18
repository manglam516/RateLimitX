// @vitest-environment jsdom
import { afterEach, it, expect, vi } from "vitest";
import {
  act,
  cleanup,
  fireEvent,
  screen,
  render,
} from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { App } from "./App";
import { Keys } from "./resources";
import { Session, management, publicApi } from "./api";
import { send, validRequest } from "./Playground";
import Overview, { series } from "./Overview";
import axios from "axios";

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});
it("guards administrator deep links before login", async () => {
  render(
    <MemoryRouter initialEntries={["/admin/routes"]}>
      <App />
    </MemoryRouter>,
  );
  expect(await screen.findByRole("heading", { name: "Sign in" })).toBeTruthy();
  expect(screen.queryByText("Routes")).toBeNull();
});
const user = {
  id: 8,
  name: "Demo",
  email: "example@example.org",
  role: "USER" as const,
  plan: "FREE",
};
it("clears the active session when a management call returns 401", async () => {
  const api = management("fixture");
  vi.spyOn(axios, "create").mockReturnValue(api);
  vi.spyOn(publicApi, "post").mockResolvedValue({
    data: { expiresIn: 1800, accessToken: "fixture" },
  });
  api.defaults.adapter = async (config) => {
    if (config.url === "/users/me")
      return { config, status: 200, statusText: "OK", data: user, headers: {} };
    throw { response: { status: 401 } };
  };
  render(
    <MemoryRouter initialEntries={["/login"]}>
      <App />
    </MemoryRouter>,
  );
  fireEvent.submit(screen.getByLabelText("Password").closest("form")!);
  fireEvent.click(await screen.findByText("API keys"));
  expect(await screen.findByText(/Session expired/)).toBeTruthy();
  expect(screen.queryByText("Playground")).toBeNull();
});
it("displays the creation secret only until dismissal", async () => {
  const persist = vi.spyOn(Storage.prototype, "setItem");
  HTMLDialogElement.prototype.showModal = function () {
    this.open = true;
  };
  HTMLDialogElement.prototype.close = function () {
    this.open = false;
  };
  const api = management("fixture");
  vi.spyOn(api, "get").mockResolvedValue({
    data: { keys: [], page: 0, totalElements: 0, size: 10 },
  });
  vi.spyOn(api, "post").mockResolvedValue({
    data: { apiKey: "one-time-value" },
  });
  render(
    <Session.Provider value={{ api, user, logout: vi.fn() }}>
      <Keys />
    </Session.Provider>,
  );
  fireEvent.click(screen.getByText("Generate key"));
  fireEvent.submit(screen.getByLabelText("Key name").closest("form")!);
  expect(await screen.findByText("one-time-value")).toBeTruthy();
  fireEvent.click(screen.getByText("Done"));
  expect(screen.queryByText("one-time-value")).toBeNull();
  expect(persist).not.toHaveBeenCalled();
});
it.each([
  "https://example.org",
  "//example.org",
  "/api/v1/keys",
  "/gateway/../api",
  "/gateway/%2e%2e/api",
  "/gateway/a%252fb",
  "/gateway/a\\b",
  "/gateway/a#fragment",
])("blocks unsafe target %s", (path) =>
  expect(validRequest(path, 1)).toBe(false),
);
it("bounds integer batches", () => {
  expect(
    [0, 1, 2.5, 20, 21].map((n) => validRequest("/gateway/a%20b?q=1&q=2", n)),
  ).toEqual([false, true, false, true, false]);
});
it("isolates gateway credentials and preserves 429 information", async () => {
  const fetch = vi.fn(
    async () =>
      new Response("slow down", {
        status: 429,
        headers: { "Retry-After": "3", "X-RateLimit-Remaining": "0" },
      }),
  );
  vi.stubGlobal("fetch", fetch);
  const result = await send(
    "/gateway/products",
    "fixture",
    "GET",
    undefined,
    new AbortController().signal,
  );
  expect(fetch).toHaveBeenCalledWith(
    "/gateway/products",
    expect.objectContaining({
      credentials: "omit",
      redirect: "error",
      headers: { "X-API-Key": "fixture" },
    }),
  );
  expect(result).toMatchObject({
    body: "slow down",
    status: 429,
    headers: ["—", "0", "—", "3"],
  });
});
it("fills sparse UTC buckets including a partial hour and excludes the upper bound", () => {
  const hour = 3600000;
  const metrics = {
    totalRequests: 8,
    rateLimitedRequests: 3,
    admittedRequests: 5,
    errorCount: 0,
    rejectionRate: 3 / 8,
    averageLatencyMs: 1,
  };
  const data = series(
    [{ bucketStart: new Date(hour).toISOString(), metrics }],
    123,
    2 * hour,
    true,
  );
  expect(data.map((p) => [p.Requests, p.Limited])).toEqual([
    [0, 0],
    [8, 3],
  ]);
});

it("expires a short session even without a rejected request", async () => {
  vi.useFakeTimers();
  const api = management("fixture");
  vi.spyOn(axios, "create").mockReturnValue(api);
  vi.spyOn(publicApi, "post").mockResolvedValue({
    data: { expiresIn: 1800, accessToken: "fixture" },
  });
  vi.spyOn(api, "get")
    .mockResolvedValueOnce({ data: user })
    .mockImplementation(() => new Promise(() => {}));
  render(
    <MemoryRouter initialEntries={["/login"]}>
      <App />
    </MemoryRouter>,
  );
  await act(async () => {
    fireEvent.submit(screen.getByLabelText("Password").closest("form")!);
  });
  fireEvent.click(screen.getByText("Playground"));
  expect(screen.queryByText("Routes")).toBeNull();
  act(() => {
    vi.advanceTimersByTime(1800000);
  });
  expect(screen.getByText(/Session expired/)).toBeTruthy();
});
it("caps response previews instead of keeping unbounded text", async () => {
  vi.stubGlobal(
    "fetch",
    vi.fn(async () => new Response("a".repeat(40000))),
  );
  const result = await send(
    "/gateway/a",
    "fixture",
    "GET",
    undefined,
    new AbortController().signal,
  );
  expect(result.body).toBe("a".repeat(32768) + "… [truncated]");
});

it("refreshes subscription data alongside traffic after a plan change", async () => {
  const api = management("fixture");
  let plan = "FREE";
  const now = vi.spyOn(Date, "now").mockReturnValue(1800000000000);
  api.defaults.adapter = async (config) => {
    const data =
      config.url === "/users/me"
        ? { ...user, plan }
        : config.url === "/plans"
          ? [{ name: plan, refillRate: 1, burstCapacity: 10 }]
          : config.url?.includes("/usage?")
            ? { buckets: [] }
            : {
                metrics: {
                  totalRequests: 0,
                  admittedRequests: 0,
                  rateLimitedRequests: 0,
                  errorCount: 0,
                  rejectionRate: 0,
                  averageLatencyMs: 0,
                },
              };
    return { config, status: 200, statusText: "OK", headers: {}, data };
  };
  render(
    <Session.Provider value={{ api, user, logout: vi.fn() }}>
      <Overview />
    </Session.Provider>,
  );
  expect(await screen.findByText("FREE")).toBeTruthy();
  expect(await screen.findByText(/No recorded traffic/)).toBeTruthy();
  plan = "PRO";
  now.mockReturnValue(1800000001000);
  fireEvent.click(screen.getByRole("button", { name: "Refresh" }));
  expect(await screen.findByText("PRO")).toBeTruthy();
});
