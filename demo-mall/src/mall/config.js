// 어떤 쇼핑몰로 빌드할지 정한다. 코드는 하나, 배포는 쇼핑몰마다 따로.
//   saebyeok  : 새벽곳간 (컬리풍, 직매입 · 새벽배송)
//   hanbaguni : 한바구니 (11번가풍, 오픈마켓 · 판매자별 배송비)
export const MALL_ID = process.env.NEXT_PUBLIC_MALL === 'hanbaguni' ? 'hanbaguni' : 'saebyeok';

const MALLS = {
  saebyeok: {
    id: 'saebyeok',
    name: '새벽곳간',
    tagline: '내일 아침 문 앞에서 만나는 장보기',
    storageKey: 'saebyeok-mall',
    defaultPayment: 'TOSS_PAY',
    showDawn: true,
  },
  hanbaguni: {
    id: 'hanbaguni',
    name: '한바구니',
    tagline: '여러 가게 상품을 한 바구니에',
    storageKey: 'hanbaguni-mall',
    defaultPayment: 'KAKAO_PAY',
    showDawn: false,
  },
};

export const MALL = MALLS[MALL_ID];
export const IS_HANBAGUNI = MALL_ID === 'hanbaguni';
