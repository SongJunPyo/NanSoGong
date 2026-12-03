// 빌드할 때 webpack.config.mjs 가 .env 값으로 바꿔 넣는다 (.env.example 참고)
declare const __NSG_API_BASE_URL__: string;
declare const __NSG_PLUGIN_KEY__: string;

/** 난소공 백엔드 주소 (끝의 / 없이). POS 기기에서 닿아야 하고, 토스 개발자센터 플러그인 ACL 에도 넣는다 */
export const API_BASE_URL = __NSG_API_BASE_URL__;
/** 서버 POS_PLUGIN_KEY 와 같은 값 */
export const PLUGIN_KEY = __NSG_PLUGIN_KEY__;
/** 서버 응답 대기 (ms) */
export const HTTP_TIMEOUT_MS = 5000;
