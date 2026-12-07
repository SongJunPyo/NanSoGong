// 쇼핑몰 연결 화면 문구 (#465). 쇼핑몰 이름 받침에 맞춰 을/를 을 고른다 (한글이 아니면 을(를))

function objectParticle(word) {
  const code = word.charCodeAt(word.length - 1) - 0xac00
  if (code < 0 || code > 11171) return '을(를)'
  return code % 28 === 0 ? '를' : '을'
}

export function connectedMessage(mallName) {
  const name = mallName || '쇼핑몰'
  return `${name}${objectParticle(name)} 연결했어요.`
}

/** 설정 목록 "외부 쇼핑몰 연동" 오른쪽 값. 만료된 연결이 있으면 다시 연결이 필요하다고 덧붙인다 */
export function connectionSummary(malls) {
  if (!malls?.length) return ''
  const connected = malls.filter((mall) => mall.status === 'CONNECTED').length
  const expired = malls.some((mall) => mall.status === 'EXPIRED')
  return `${connected}/${malls.length} 연결${expired ? ' · 다시 연결 필요' : ''}`
}
