import { defineConfig, loadEnv } from "vite";
import react from "@vitejs/plugin-react";
import tailwindcss from "@tailwindcss/vite";

export default defineConfig(({ mode }) => {
  const target =
    loadEnv(mode, process.cwd(), "BACKEND_").BACKEND_URL ||
    "http://127.0.0.1:8080";
  if (new URL(target).origin !== target || !/^https?:/.test(target))
    throw new Error(
      "BACKEND_URL must be an HTTP(S) origin without a trailing slash",
    );
  return {
    plugins: [react(), tailwindcss()],
    server: {
      host: "127.0.0.1",
      cors: false,
      proxy: {
        "/api/v1/": { target, changeOrigin: true },
        "/gateway/": {
          target,
          changeOrigin: true,
          configure(proxy) {
            proxy.on("proxyRes", (res) => {
              res.headers["content-security-policy"] =
                "sandbox; default-src 'none'";
              res.headers["x-content-type-options"] = "nosniff";
            });
          },
        },
      },
    },
  };
});
