// 결제수단은 "선택"만 한다. 실제 결제 연동은 없다.
export const PAYMENT_METHODS = [
  { code: 'TOSS_PAY', label: '토스페이', path: 'toss' },
  { code: 'KAKAO_PAY', label: '카카오페이', path: 'kakao-pay' },
  { code: 'NAVER_PAY', label: '네이버페이', path: 'naver-pay' },
  { code: 'CARD', label: '신용카드', path: 'creditcard' },
  { code: 'PHONE', label: '휴대폰 결제', path: 'phonebill' },
  { code: 'WOORI_CARD', label: '우리카드', path: 'wooricard' },
];

export function paymentLabel(code) {
  return PAYMENT_METHODS.find((m) => m.code === code)?.label ?? '';
}

export function paymentByPath(path) {
  return PAYMENT_METHODS.find((m) => m.path === path) ?? null;
}
