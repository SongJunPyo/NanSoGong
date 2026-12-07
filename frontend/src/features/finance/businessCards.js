// 공식 상품 설명을 확인한 목록이다. 개인·매장별 추천이나 실시간 카드 조회 결과가 아니다.
export const BUSINESS_CARDS = [
  {
    id: 'shinhan-biz-plan',
    name: '신한카드 Biz Plan',
    issuer: '신한카드',
    type: '신용카드',
    annualFees: [{ label: '국내전용', amount: 30000 }, { label: '해외겸용', amount: 33000 }],
    benefits: ['국내 이용금액 1% 포인트 기본적립', '4대 보험·전기·도시가스·통신·대상 할인점·온라인 쇼핑에서 4% 포인트 추가적립'],
    highlights: [{ category: 'UTILITY', label: '전기·도시가스·통신', value: '4% 추가적립' }, { category: 'GROCERY', label: '대상 대형마트·온라인 쇼핑', value: '4% 추가적립' }],
    categories: ['UTILITY', 'GROCERY', 'ONLINE'],
    spending: '기본적립은 전월 실적 조건이 없어요. 사업성 경비 추가적립은 전월 50만원 이상부터 제공돼요.',
    limit: '추가적립 한도: 전월 50만원 이상 월 1만, 100만원 이상 월 2만, 150만원 이상 월 3만 포인트',
    exclusions: [
      { label: '기본적립 제외', detail: '국세·지방세, 무이자할부, 상품권·선불카드 구매·충전, 연회비·수수료 등은 기본 포인트 적립에서 제외돼요.' },
      { label: '추가적립·실적 유의', detail: '사업성 경비 업종에서 결제한 전체 금액은 전월 실적에서 제외돼요. 관리비에 포함된 전기·가스요금, 알뜰폰 통신요금 등은 추가적립에서 제외돼요.' },
    ],
    application: '공식 상품 페이지에서 온라인 신청을 진행할 수 있어요. 발급 가능 여부는 카드사가 확인해요.',
    linkLabel: '공식 상품·온라인 신청',
    sourceUrl: 'https://www.shinhancard.com/pconts/html/card/apply/credit/1230483_2207.html',
    checkedOn: '2026-12-03',
  },
  {
    id: 'kakaobank-soho-check',
    name: '카카오뱅크 개인사업자 체크카드',
    issuer: '카카오뱅크',
    type: '체크카드',
    annualFees: [{ label: '국내전용·해외겸용', amount: 0 }],
    benefits: ['음식점·카페 등 생활업종과 대상 온라인 간편결제 0.3% 캐시백', '대상 대형마트·사업용품·주유·통신·렌탈/위생·해외 결제 3% 캐시백'],
    highlights: [{ category: 'GROCERY', label: '대상 대형마트·사업용품', value: '3% 캐시백' }, { category: 'LIVING', label: '음식점·카페·온라인 간편결제', value: '0.3% 캐시백' }],
    categories: ['GROCERY', 'ONLINE', 'LIVING'],
    spending: '전월 실적이 없어도 혜택을 받을 수 있고, 실적에 따라 월 통합 캐시백 한도가 달라져요.',
    limit: '월 통합 한도: 실적 조건 없이 1만원, 전월 50만원 이상 2만원, 100만원 이상 5만원',
    exclusions: [{ label: '캐시백·실적 유의', detail: '세금·사회보험료·전기·가스 등 공과금은 캐시백과 전월 실적에서 제외돼요. 통신·렌탈 혜택은 대상 업체의 자동결제 조건을 확인해 주세요.' }],
    application: '만 17세 이상 내국인 본인회원으로 카카오뱅크 개인사업자 계좌가 필요해요. 공식 안내를 확인한 뒤 카카오뱅크 앱에서 신청해요.',
    linkLabel: '공식 안내·앱 신청 방법',
    sourceUrl: 'https://www.kakaobank.com/products/sohoCheckCard',
    checkedOn: '2026-12-03',
  },
  {
    // 우리카드 공식 사이트의 상품 데이터(상품 코드 101655)로 확인했다 (#567). 상세 화면은 스크립트로 그려져 링크만 건다
    id: 'woori-nu-biz',
    name: '우리카드 NU Biz',
    issuer: '우리카드',
    type: '신용카드',
    annualFees: [{ label: '국내전용(BC)·해외겸용', amount: 20000 }],
    benefits: ['국내외 가맹점 0.5% 기본 포인트 적립', 'OWNER 가맹점(배달앱·온라인 쇼핑·대형마트·해외) 5% 적립', 'OPERATION 가맹점(렌탈, 4대보험료·전기·가스요금 정기결제) 5% 적립'],
    highlights: [{ category: 'UTILITY', label: '4대보험·전기·가스 정기결제', value: '5% 적립' }, { category: 'GROCERY', label: '대형마트·온라인 쇼핑', value: '5% 적립' }],
    categories: ['UTILITY', 'GROCERY', 'ONLINE'],
    spending: '기본 0.5% 적립은 전월 실적 조건과 한도가 없어요. OWNER·OPERATION 5% 적립은 전월 국내 가맹점 이용실적 50만원 이상부터 제공돼요.',
    limit: '5% 적립 통합 월 한도: 전월 50만원 이상 3만, 100만원 이상 6만, 200만원 이상 9만 포인트 (1포인트 = 1원)',
    exclusions: [
      { label: '포인트 적립 제외', detail: '국세·지방세, 공공요금(공과금), 아파트관리비(임대료), 상품권·선불카드 구입·충전, 무이자할부, 각종 수수료·이자·연회비 등은 포인트 적립에서 제외돼요.' },
      { label: '5% 적립 유의', detail: 'OWNER·OPERATION 5% 적립은 기본 0.5% 적립과 중복되지 않아요. 렌탈·정기결제는 이 카드로 자동납부를 신청해 결제한 건만 적립돼요.' },
    ],
    application: '개인사업자 고객만 발급할 수 있고 가족카드는 발급되지 않아요. 우리카드 홈페이지·앱의 개인사업자 신규발급 신청에서 신청하고, 발급 가능 여부는 카드사가 확인해요.',
    linkLabel: '공식 상품 안내·신청',
    sourceUrl: 'https://pc.wooricard.com/dcpc/yh1/crd/crd01/H1CRD101S02.do?cdPrdCd=101655',
    checkedOn: '2026-12-07',
  },
]

/** 30일 이상 지났거나 확인일이 유효하지 않으면 최신 조건 재확인을 안내한다. */
export function businessCardNeedsReview(checkedOn, today) {
  const checked = Date.parse(`${checkedOn}T00:00:00Z`)
  const now = Date.parse(`${today}T00:00:00Z`)
  if (!Number.isFinite(checked) || !Number.isFinite(now)) return true
  if (new Date(checked).toISOString().slice(0, 10) !== checkedOn) return true
  return checked > now || now - checked >= 30 * 86400000
}
