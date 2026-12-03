import fs from "fs";
import path from "path";
import { createRequire } from "module";
import { fileURLToPath } from "url";
import { dirname } from "path";

import test from "@tossplace/pos-plugin-test";

const require = createRequire(import.meta.url);
const __dirname = dirname(fileURLToPath(import.meta.url));
const webpack = require("webpack");

// .env (없으면 환경 변수) 의 서버 주소 · 플러그인 키를 코드에 넣는다. 키는 커밋하지 않는다
function readEnv() {
  const file = path.join(__dirname, ".env");
  const values = {};
  if (fs.existsSync(file)) {
    for (const line of fs.readFileSync(file, "utf8").split(/\r?\n/)) {
      const m = /^\s*([A-Z0-9_]+)\s*=\s*(.*)\s*$/.exec(line);
      if (m) values[m[1]] = m[2];
    }
  }
  const pick = (name) => process.env[name] ?? values[name] ?? "";
  return { url: pick("NSG_API_BASE_URL").replace(/\/+$/, ""), key: pick("NSG_PLUGIN_KEY") };
}

const env = readEnv();
if (!env.url || !env.key) {
  console.warn("[pos-plugin] NSG_API_BASE_URL · NSG_PLUGIN_KEY 가 비어 있습니다 (.env.example 참고). 쿠폰 서버를 부를 수 없습니다");
}

const config = test.createWebpackConfig(require(path.join(__dirname, "package.json")));
config.plugins = [
  ...(config.plugins ?? []),
  new webpack.DefinePlugin({ __NSG_API_BASE_URL__: JSON.stringify(env.url), __NSG_PLUGIN_KEY__: JSON.stringify(env.key) }),
];
// 개발 서버의 브라우저 클라이언트(실시간 새로고침)를 번들에 넣지 않는다.
// 최신 webpack 에서 테스트 도구의 파서 훅이 그 코드를 읽다가 오류가 난다 (플러그인 동작과는 무관)
config.devServer = { ...config.devServer, client: false, hot: false, liveReload: false };

export default config;
