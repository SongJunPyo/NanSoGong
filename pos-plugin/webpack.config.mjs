import fs from "fs";
import path from "path";
import { createRequire } from "module";
import { fileURLToPath } from "url";
import { dirname } from "path";

import test from "@tossplace/pos-plugin-test";

const require = createRequire(import.meta.url);
const __dirname = dirname(fileURLToPath(import.meta.url));
const webpack = require("webpack");

// .env (없으면 환경 변수) 의 서버 주소를 코드에 넣는다. 플러그인 키는 빌드에 넣지 않는다 (매장마다 플러그인 설정 탭에 넣는다)
function readEnv() {
  const file = path.join(__dirname, ".env");
  const values = {};
  if (fs.existsSync(file)) {
    for (const line of fs.readFileSync(file, "utf8").split(/\r?\n/)) {
      const m = /^\s*([A-Z0-9_]+)\s*=\s*(.*?)\s*$/.exec(line);
      if (m) values[m[1]] = m[2].replace(/^(["'])(.*)\1$/, "$2");   // 감싼 따옴표는 값에 넣지 않는다
    }
  }
  const pick = (name) => (process.env[name] ?? values[name] ?? "").trim();
  return { url: pick("NSG_API_BASE_URL").replace(/\/+$/, "") };
}

const env = readEnv();
if (!/^https?:\/\/\S+$/.test(env.url)) {
  // 비어 있으면 모든 호출이 실패하는 플러그인이 만들어진다 → 빌드 · 패키징을 멈춘다
  throw new Error("[pos-plugin] NSG_API_BASE_URL 이 비었거나 http(s) 주소가 아닙니다. pos-plugin/.env 를 확인하세요 (.env.example 참고)");
}

const config = test.createWebpackConfig(require(path.join(__dirname, "package.json")));
config.plugins = [
  ...(config.plugins ?? []),
  new webpack.DefinePlugin({ __NSG_API_BASE_URL__: JSON.stringify(env.url) }),
];
// 개발 서버의 브라우저 클라이언트(실시간 새로고침)를 번들에 넣지 않는다.
// 최신 webpack 에서 테스트 도구의 파서 훅이 그 코드를 읽다가 오류가 난다 (플러그인 동작과는 무관)
config.devServer = { ...config.devServer, client: false, hot: false, liveReload: false };

export default config;
