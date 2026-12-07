// 결제 후 돌려보낼 주소 검증 (#457 결정 11: "연결 때 등록한 주소").
// 등록한 주소와 출처(scheme · host · port)가 같고 경로가 그 아래일 때만 쓴다.
// https 만 허용한다. http 는 로컬 개발 주소(localhost · 127.0.0.1)만 허용한다.
// 맞지 않으면 null 을 돌려주고, 화면은 돌려보내기 버튼을 그리지 않는다.

const LOCAL_HOSTS = new Set(['localhost', '127.0.0.1']);

function parse(value) {
  try {
    return new URL(value);
  } catch {
    return null;
  }
}

function allowedProtocol(u) {
  return u.protocol === 'https:' || (u.protocol === 'http:' && LOCAL_HOSTS.has(u.hostname));
}

export function safeReturnUrl(url, registered) {
  if (!url || !registered) return null;
  const u = parse(url);
  const r = parse(registered);
  if (!u || !r || !allowedProtocol(u) || !allowedProtocol(r)) return null;
  if (u.origin !== r.origin) return null;
  if (u.username || u.password) return null;
  const base = r.pathname.endsWith('/') ? r.pathname : `${r.pathname}/`;
  if (u.pathname !== r.pathname && !u.pathname.startsWith(base)) return null;
  return u.toString();
}
