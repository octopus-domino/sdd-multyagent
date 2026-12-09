import { defineConfig } from "vite";

/** Только локальная разработка; API и сборка поставляются с одной origin. */
export default defineConfig({
  base: "./",
  server: { host: "127.0.0.1", port: 5173, strictPort: true, proxy: { "/v1": "http://127.0.0.1:8086" } },
  build: { outDir: "dist", sourcemap: false, target: "es2022" },
});
