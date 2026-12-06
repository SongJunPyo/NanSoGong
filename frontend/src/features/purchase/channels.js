// 🛒 발주 채널 — 공급처마다 주문을 "어디로, 어떻게" 보내는지 정한다 (UF-13)
//
//   api  : 앱(서버)이 공급처 시스템에 바로 전송한다 (UF-13 2A)
//          로컬에서는 외부 연동 목업 서버(8089)가 공급처 역할을 한다
//   link : 앱이 대신 주문할 수 없는 곳 (쿠팡 · 네이버 쇼핑 등)
//          → 검색 화면을 열어 사장님이 직접 결제하고, 돌아와서 주문 내역만 등록한다 (UF-13 2B · 3B)
//
// 🚨 쿠팡 · 네이버는 "구매자 대신 주문" API 를 열어 주지 않는다 (쿠팡 Open API 는 판매자용)
//    그래서 link 채널은 자동 주문 · 결제를 하지 않는다. 결제는 항상 사장님이 그 서비스에서 직접 한다
// TODO 검색 주소 형식은 서비스가 바꿀 수 있으니 출시 전에 한 번 더 확인한다

export const CHANNELS = {
  partner: { kind: 'api', label: '앱에서 바로 전송', source: '등록 거래처', pill: 'blue' },
  coupang: {
    kind: 'link',
    label: '쿠팡',
    source: '쿠팡',
    pill: 'amber',
    // 쿠팡 파트너스 링크를 보여줄 때 꼭 함께 넣어야 하는 고지 문구
    disclosure: '쿠팡 링크는 쿠팡 파트너스 활동의 일환으로, 이에 따른 일정액의 수수료를 받을 수 있어요.',
    searchUrl: (q) => `https://www.coupang.com/np/search?q=${encodeURIComponent(q)}`,
  },
  naver: {
    kind: 'link',
    label: '네이버 쇼핑',
    source: '네이버',
    pill: 'ok',
    searchUrl: (q) => `https://search.shopping.naver.com/search/all?query=${encodeURIComponent(q)}`,
  },
}

export const channelOf = (item) => CHANNELS[item.channel] ?? CHANNELS.partner

/** 받침에 맞는 '을/를' — eulReul('우유') → '우유를', eulReul('원두컵') → '원두컵을' */
export const eulReul = (word) => {
  const code = word.charCodeAt(word.length - 1) - 0xac00
  const hasBatchim = code >= 0 && code <= 11171 && code % 28 !== 0
  return `${word}${hasBatchim ? '을' : '를'}`
}
