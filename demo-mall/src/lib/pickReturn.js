// 서버 전용: 고르기 화면(/search?pick=1&return_url=…)의 돌아갈 주소를 확인한다.
// 허용 콜백 주소(NANSOGONG_REDIRECT_URIS)와 출처가 같을 때만 쓴다. 아니면 null → 보통 검색 화면.
import { allowedReturnUrl, connectConfig } from './connectToken.js';

export function pickReturnUrl(sp, env = process.env) {
  if (sp?.pick !== '1' || typeof sp.return_url !== 'string') return null;
  const config = connectConfig(env);
  return config && allowedReturnUrl(sp.return_url, config.redirectUris) ? sp.return_url : null;
}
