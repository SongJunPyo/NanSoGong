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
