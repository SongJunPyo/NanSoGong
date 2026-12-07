import { defineConfig, loadEnv } from "vite";

// 웹앱 주소를 셸 환경 변수 NSG_WEB_URL (없으면 .env) 에서 읽어 코드에 넣는다. 비어 있으면 아무것도 안 뜨는 탭이 만들어지므로 빌드를 멈춘다
export default defineConfig(({ mode }) => {
  const url = (loadEnv(mode, ".", "NSG_").NSG_WEB_URL ?? "").trim().replace(/\/+$/, "");
  if (!/^https:\/\/\S+$/.test(url)) {
    throw new Error("[pos-tab] NSG_WEB_URL 이 비었거나 https 주소가 아닙니다. pos-tab/.env 를 확인하세요 (.env.example 참고)");
  }
  return {
    base: "./", // POS 가 플러그인을 어떤 경로에 풀어도 스크립트를 찾게 상대 경로로 만든다
    define: { __NSG_WEB_URL__: JSON.stringify(url) },
  };
});
