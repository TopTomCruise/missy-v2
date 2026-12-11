import { bindings, defineConfig, exports } from "cf/config";

const workerName = "missy-cloud-staging";

export default defineConfig(({ mode }) => ({
  worker: {
    name: workerName,
    entrypoint: "src/index.ts",
    compatibilityDate: "2026-12-01",
    compatibilityFlags: ["nodejs_compat"],
    workersDev: true,
    previewUrls: false,
    env: {
      ENV: mode === "staging" ? bindings.text("staging") : undefined,
      WORKSPACE: bindings.durableObject({ worker: workerName, exportName: "WorkspaceDO" }),
      DIRECTORY: bindings.durableObject({ worker: workerName, exportName: "DirectoryDO" }),
    },
    // cf 依此宣告建立或遷移 Durable Object 的 SQLite namespaces。
    exports: {
      WorkspaceDO: exports.durableObject({ storage: "sqlite" }),
      DirectoryDO: exports.durableObject({ storage: "sqlite" }),
    },
  },
}));
