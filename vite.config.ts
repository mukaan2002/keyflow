import { defineConfig } from "vite";
import { resolve } from "node:path";

// Two windows, two entry points: the floating toolbar and the settings dashboard.
export default defineConfig({
  clearScreen: false,
  server: { port: 1420, strictPort: true },
  envPrefix: ["VITE_", "TAURI_ENV_"],
  build: {
    target: "es2022",
    outDir: "dist",
    emptyOutDir: true,
    rollupOptions: {
      input: {
        toolbar: resolve(import.meta.dirname, "toolbar.html"),
        settings: resolve(import.meta.dirname, "settings.html"),
      },
    },
  },
});
