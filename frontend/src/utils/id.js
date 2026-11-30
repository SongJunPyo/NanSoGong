// 요청 id (중복 요청 방지용 UUID v4)
//   crypto.randomUUID() 는 https · localhost 에서만 있다. dev 서버처럼 http://IP 로 열면 함수가 없어 화면이 깨진다
//   → 있으면 그대로 쓰고, 없으면 crypto.getRandomValues(http 에서도 됨)로 같은 모양을 만든다
export function newId() {
  const c = globalThis.crypto
  if (typeof c?.randomUUID === 'function') return c.randomUUID()
  const b = new Uint8Array(16)
  if (typeof c?.getRandomValues === 'function') c.getRandomValues(b)
  else for (let i = 0; i < 16; i += 1) b[i] = Math.floor(Math.random() * 256)
  b[6] = (b[6] & 0x0f) | 0x40 // 버전 4
  b[8] = (b[8] & 0x3f) | 0x80 // 변형 비트
  const h = [...b].map((x) => x.toString(16).padStart(2, '0')).join('')
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`
}
