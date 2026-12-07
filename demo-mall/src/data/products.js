import { IS_HANBAGUNI } from '@/mall/config';

// 상품 가데이터: 카페 재료 검색어 10개 × 상품 10개. (한바구니는 같은 상품을 판매자 여러 곳이 판다)
// 최저가 찾기를 일부러 헷갈리게 섞었다: 포장 단위 차이(900mL · 1L · 1L×12), 할인, 품절,
// 이름은 비슷하지만 다른 상품(딸기우유 · 딸기잼 · 땅콩버터), 단위가 다른 상품(휘핑 스프레이 g).

export const STORAGE = {
  COLD: { label: '냉장', pack: '냉장 (종이포장)' },
  FROZEN: { label: '냉동', pack: '냉동 (종이포장)' },
  AMBIENT: { label: '상온', pack: '상온 (종이포장)' },
};

export const DELIVERY = {
  DAWN: { label: '새벽배송', guide: '밤 11시 전 주문하면 내일 아침 7시 전 도착' },
  PARCEL: { label: '택배배송', guide: '오늘 주문하면 모레 도착 (제주·도서산간 제외)' },
  SELLER: { label: '판매자배송', guide: '판매자가 직접 보내요. 2~3일 걸려요' },
};

export const DELIVERY_FEE = 3000;
export const FREE_DELIVERY_MIN = 40000;
// 한 번에 담을 수 있는 기본 최대 수량. 카페 발주(예: 우유 83팩)를 한 번에 담을 수 있게 넉넉히 둔다 (#516). 묶음 상품은 maxEa 로 따로 정한다
export const DEFAULT_MAX_EA = 999;

const BRAND_TONE = {
  서울목장: '#2F6FB5', 새벽곳간: '#1F5E4B', 푸른초원: '#3C8F5A', 매일아침: '#D89A1E',
  하늘목장: '#5B97CC', 한빛로스터스: '#5A3A2A', 모카하우스: '#8C5A3C', 커피작업실: '#3D4451',
  그린빈상회: '#6B8E23', 논산농원: '#D8343F', 과일상회: '#E5603B', 달콤공방: '#C2185B',
  베리팜: '#B23A48', 베이킹하우스: '#B8901C', 시럽공방: '#7B4B94', 카페마스터: '#A0522D',
  새벽농장: '#C98204', 해밀농장: '#8A6D3B', 초록들: '#5B8C3A', 필라목장: '#3A7CA5',
  티하우스: '#D9694A', 잎차상회: '#4E7D5B',
};

// [브랜드, 이름, 용량 표기, 단위 양, 단위, 정가, 할인율, 보관, 배송, 추가 정보]
const GROUPS = [
  {
    keyword: '우유', category: '유제품', kind: 'carton', items: [
      ['서울목장', '1등급 우유 900mL', '900mL', 900, 'mL', 2690, 0, 'COLD', 'DAWN', { desc: '매일 아침 짜낸 원유로 만든 기본 흰 우유' }],
      ['새벽곳간', '무항생제 우유 1L', '1L', 1000, 'mL', 2980, 10, 'COLD', 'DAWN', { desc: '무항생제 인증 목장의 원유만 담았어요' }],
      ['푸른초원', '바리스타 우유 1L', '1L', 1000, 'mL', 3200, 0, 'COLD', 'DAWN', { desc: '스팀했을 때 거품이 오래가는 라떼 전용 우유', sales: 9800 }],
      ['서울목장', '1등급 우유 (1L X 12개)', '1L X 12개', 12000, 'mL', 31200, 15, 'COLD', 'PARCEL', { desc: '카페 대용량 묶음. 소비기한 7일 이상 남은 제품', maxEa: 10 }],
      ['매일아침', '저지방 우유 900mL', '900mL', 900, 'mL', 2590, 0, 'COLD', 'DAWN', { desc: '지방을 1%로 낮춘 가벼운 우유' }],
      ['하늘목장', '멸균우유 (200mL X 24개)', '200mL X 24개', 4800, 'mL', 16900, 8, 'AMBIENT', 'PARCEL', { desc: '상온 보관 가능한 멸균 팩 우유', pack: '멸균우유' }],
      ['푸른초원', '바리스타 우유 (1L X 6개)', '1L X 6개', 6000, 'mL', 18900, 5, 'COLD', 'DAWN', { desc: '라떼 전용 우유 6개 묶음', maxEa: 10 }],
      ['새벽곳간', '유기농 우유 750mL', '750mL', 750, 'mL', 4580, 0, 'COLD', 'DAWN', { desc: '유기농 인증 사료만 먹인 젖소의 우유' }],
      ['매일아침', '딸기 우유 (200mL X 6개)', '200mL X 6개', 1200, 'mL', 6480, 0, 'COLD', 'DAWN', { desc: '국산 딸기 과즙을 넣은 가공유', pack: '딸기우유' }],
      ['하늘목장', '락토프리 우유 930mL', '930mL', 930, 'mL', 3490, 0, 'COLD', 'DAWN', { desc: '유당을 분해해 속이 편한 우유', soldOut: true }],
    ],
  },
  {
    keyword: '원두', category: '커피·차', kind: 'bag', items: [
      ['한빛로스터스', '하우스 블렌드 원두 1kg', '1kg', 1000, 'g', 25000, 12, 'AMBIENT', 'PARCEL', { desc: '고소함과 단맛이 균형 잡힌 에스프레소 블렌드', options: ['홀빈', '에스프레소용 분쇄', '드립용 분쇄'], sales: 9500 }],
      ['모카하우스', '에티오피아 예가체프 200g', '200g', 200, 'g', 12800, 0, 'AMBIENT', 'PARCEL', { desc: '꽃향과 산미가 산뜻한 싱글 오리진', options: ['홀빈', '드립용 분쇄'], pack: '예가체프' }],
      ['한빛로스터스', '다크 로스트 원두 500g', '500g', 500, 'g', 14900, 0, 'AMBIENT', 'PARCEL', { desc: '진하고 쌉쌀한 맛의 강배전 원두' }],
      ['커피작업실', '콜롬비아 수프리모 1kg', '1kg', 1000, 'g', 23900, 0, 'AMBIENT', 'SELLER', { desc: '견과류 향의 부드러운 콜롬비아 원두', pack: '수프리모' }],
      ['모카하우스', '브라질 산토스 1kg', '1kg', 1000, 'g', 21500, 5, 'AMBIENT', 'PARCEL', { desc: '쌉쌀한 초콜릿 풍미의 브라질 원두', pack: '산토스' }],
      ['새벽곳간', '데일리 블렌드 원두 500g', '500g', 500, 'g', 9900, 0, 'AMBIENT', 'DAWN', { desc: '매일 마시기 좋은 미디엄 로스트 블렌드' }],
      ['커피작업실', '디카페인 원두 500g', '500g', 500, 'g', 16800, 0, 'AMBIENT', 'SELLER', { desc: '카페인을 97% 이상 뺀 원두', pack: '디카페인' }],
      ['한빛로스터스', '하우스 블렌드 원두 (1kg X 2개)', '1kg X 2개', 2000, 'g', 46000, 10, 'AMBIENT', 'PARCEL', { desc: '하우스 블렌드 2봉 묶음', options: ['홀빈', '에스프레소용 분쇄'], maxEa: 10 }],
      ['그린빈상회', '과테말라 안티구아 1kg', '1kg', 1000, 'g', 26000, 0, 'AMBIENT', 'SELLER', { desc: '스모키한 향의 과테말라 원두', soldOut: true, pack: '안티구아' }],
      ['커피작업실', '원두 커피 드립백 (10g X 20개)', '10g X 20개', 200, 'g', 9900, 0, 'AMBIENT', 'SELLER', { desc: '컵에 걸어 내려 마시는 드립백', pack: '드립백', kind: 'box' }],
    ],
  },
  {
    keyword: '딸기', category: '과일·베이킹', kind: 'punnet', items: [
      ['논산농원', '설향 딸기 500g', '500g', 500, 'g', 12900, 15, 'COLD', 'DAWN', { desc: '탄탄한 과육 속 선명한 과즙', sales: 9900 }],
      ['새벽곳간', '국산 냉동 딸기 1kg', '1kg', 1000, 'g', 11900, 0, 'FROZEN', 'DAWN', { desc: '딸기라떼·스무디용 통딸기', kind: 'pouch', pack: '냉동딸기' }],
      ['논산농원', '설향 딸기 1kg (특)', '1kg', 1000, 'g', 23900, 10, 'COLD', 'DAWN', { desc: '알이 굵은 특 등급만 골랐어요' }],
      ['과일상회', '킹스베리 딸기 500g', '500g', 500, 'g', 19800, 0, 'COLD', 'DAWN', { desc: '한 알이 주먹만 한 대과 딸기', pack: '킹스베리' }],
      ['달콤공방', '수제 딸기청 1kg', '1kg', 1000, 'g', 15000, 0, 'COLD', 'PARCEL', { desc: '딸기와 설탕만으로 숙성한 카페용 딸기청', kind: 'jar', pack: '딸기청' }],
      ['달콤공방', '수제 딸기청 500g', '500g', 500, 'g', 8900, 0, 'COLD', 'PARCEL', { desc: '딸기와 설탕만으로 숙성한 딸기청', kind: 'jar', pack: '딸기청' }],
      ['과일상회', '냉동 딸기 다이스 1kg', '1kg', 1000, 'g', 13500, 5, 'FROZEN', 'PARCEL', { desc: '작게 썰어 얼린 토핑용 딸기', kind: 'pouch', pack: '다이스' }],
      ['베리팜', '딸기 퓨레 1kg', '1kg', 1000, 'g', 14900, 0, 'FROZEN', 'SELLER', { desc: '씨를 걸러낸 딸기 과육 퓨레', kind: 'bottle', pack: '퓨레' }],
      ['매일아침', '딸기잼 500g', '500g', 500, 'g', 6900, 0, 'AMBIENT', 'DAWN', { desc: '빵에 바르는 딸기잼', kind: 'jar', pack: '딸기잼' }],
      ['논산농원', '죽향 딸기 500g', '500g', 500, 'g', 15900, 0, 'COLD', 'DAWN', { desc: '향이 진한 죽향 품종', lowStock: true, pack: '죽향' }],
    ],
  },
  {
    keyword: '휘핑크림', category: '유제품', kind: 'carton', items: [
      ['서울목장', '동물성 휘핑크림 500mL', '500mL', 500, 'mL', 6900, 0, 'COLD', 'DAWN', { desc: '유지방 38%의 진한 동물성 크림', pack: '휘핑크림' }],
      ['푸른초원', '휘핑크림 1L', '1L', 1000, 'mL', 11900, 10, 'COLD', 'DAWN', { desc: '단단하게 올라오는 휘핑용 크림', pack: '휘핑크림', sales: 9000 }],
      ['베이킹하우스', '식물성 휘핑크림 1L', '1L', 1000, 'mL', 6500, 0, 'COLD', 'PARCEL', { desc: '모양이 오래 유지되는 식물성 크림', pack: '식물성' }],
      ['서울목장', '생크림 (휘핑용) 1L', '1L', 1000, 'mL', 13500, 0, 'COLD', 'DAWN', { desc: '휘핑과 요리에 모두 쓰는 생크림', pack: '생크림' }],
      ['베이킹하우스', '휘핑크림 (1L X 12개)', '1L X 12개', 12000, 'mL', 72000, 15, 'COLD', 'PARCEL', { desc: '카페 대용량 휘핑크림 한 박스', pack: '휘핑크림', maxEa: 5 }],
      ['새벽곳간', '동물성 생크림 250mL', '250mL', 250, 'mL', 3900, 0, 'COLD', 'DAWN', { desc: '조금씩 쓰기 좋은 소용량 생크림', pack: '생크림' }],
      ['하늘목장', '휘핑크림 스프레이 250g', '250g', 250, 'g', 7900, 0, 'COLD', 'DAWN', { desc: '눌러 짜기만 하면 되는 휘핑 스프레이', kind: 'bottle', pack: '스프레이' }],
      ['푸른초원', '무가당 휘핑크림 500mL', '500mL', 500, 'mL', 6300, 5, 'COLD', 'DAWN', { desc: '설탕을 넣지 않은 휘핑크림', pack: '무가당' }],
      ['베이킹하우스', '휘핑크림 파우더 1kg', '1kg', 1000, 'g', 9900, 0, 'AMBIENT', 'PARCEL', { desc: '물이나 우유에 섞어 휘핑하는 분말', kind: 'box', pack: '파우더' }],
      ['서울목장', '동물성 휘핑크림 1L', '1L', 1000, 'mL', 12900, 0, 'COLD', 'DAWN', { desc: '유지방 38%의 진한 동물성 크림', soldOut: true, pack: '휘핑크림' }],
    ],
  },
  {
    keyword: '바닐라시럽', category: '시럽·소스', kind: 'bottle', items: [
      ['시럽공방', '바닐라 시럽 1L', '1L', 1000, 'mL', 15000, 0, 'AMBIENT', 'PARCEL', { desc: '바닐라라떼 기본 시럽', pack: '바닐라', sales: 8800 }],
      ['카페마스터', '바닐라 시럽 1L', '1L', 1000, 'mL', 13900, 8, 'AMBIENT', 'PARCEL', { desc: '부드러운 단맛의 바닐라 시럽', pack: '바닐라' }],
      ['시럽공방', '바닐라 시럽 750mL', '750mL', 750, 'mL', 11900, 0, 'AMBIENT', 'PARCEL', { desc: '바닐라라떼 기본 시럽 중용량', pack: '바닐라' }],
      ['카페마스터', '프렌치 바닐라 시럽 1L', '1L', 1000, 'mL', 14500, 0, 'AMBIENT', 'PARCEL', { desc: '캐러멜 향을 더한 프렌치 바닐라', pack: '프렌치' }],
      ['달콤공방', '무설탕 바닐라 시럽 750mL', '750mL', 750, 'mL', 13900, 0, 'AMBIENT', 'SELLER', { desc: '설탕 대신 알룰로스로 단맛을 냈어요', pack: '무설탕' }],
      ['시럽공방', '바닐라 시럽 (1L X 6개)', '1L X 6개', 6000, 'mL', 79000, 10, 'AMBIENT', 'PARCEL', { desc: '바닐라 시럽 6병 한 박스', pack: '바닐라', maxEa: 5 }],
      ['새벽곳간', '바닐라빈 시럽 500mL', '500mL', 500, 'mL', 9900, 0, 'AMBIENT', 'DAWN', { desc: '바닐라빈 씨앗이 보이는 시럽', pack: '바닐라빈' }],
      ['카페마스터', '헤이즐넛 시럽 1L', '1L', 1000, 'mL', 13900, 0, 'AMBIENT', 'PARCEL', { desc: '고소한 헤이즐넛 향 시럽', pack: '헤이즐넛' }],
      ['베이킹하우스', '바닐라 익스트랙 100mL', '100mL', 100, 'mL', 12900, 0, 'AMBIENT', 'PARCEL', { desc: '베이킹용 천연 바닐라 추출액', pack: '익스트랙' }],
      ['시럽공방', '바닐라 파우더 500g', '500g', 500, 'g', 8900, 0, 'AMBIENT', 'PARCEL', { desc: '음료에 섞는 바닐라 분말', kind: 'box', pack: '파우더' }],
    ],
  },
  {
    keyword: '버터', category: '유제품', kind: 'block', items: [
      ['서울목장', '무염 버터 450g', '450g', 450, 'g', 9900, 0, 'COLD', 'DAWN', { desc: '베이킹에 두루 쓰는 무염 버터', sales: 8200 }],
      ['푸른초원', '가염 버터 450g', '450g', 450, 'g', 9500, 0, 'COLD', 'DAWN', { desc: '토스트에 바로 바르는 가염 버터', pack: '가염' }],
      ['베이킹하우스', '프랑스 무염 버터 250g', '250g', 250, 'g', 7900, 0, 'COLD', 'PARCEL', { desc: '풍미가 진한 프랑스산 버터' }],
      ['하늘목장', '발효 버터 200g', '200g', 200, 'g', 6900, 0, 'COLD', 'DAWN', { desc: '유산균으로 발효해 향이 깊은 버터', pack: '발효' }],
      ['베이킹하우스', '무염 버터 (450g X 4개)', '450g X 4개', 1800, 'g', 35900, 10, 'COLD', 'PARCEL', { desc: '무염 버터 4개 묶음', maxEa: 10 }],
      ['새벽곳간', '고메 버터 250g', '250g', 250, 'g', 8900, 5, 'COLD', 'DAWN', { desc: '유지방 82%의 고메 버터', pack: '고메' }],
      ['푸른초원', '버터 시트 1kg', '1kg', 1000, 'g', 19800, 0, 'FROZEN', 'PARCEL', { desc: '크루아상·크로플 반죽용 버터 시트', pack: '버터시트' }],
      ['서울목장', '버터 스프레드 300g', '300g', 300, 'g', 5900, 0, 'COLD', 'DAWN', { desc: '부드럽게 발리는 스프레드', kind: 'tub', pack: '스프레드' }],
      ['매일아침', '땅콩버터 340g', '340g', 340, 'g', 6900, 0, 'AMBIENT', 'DAWN', { desc: '볶은 땅콩을 곱게 간 스프레드', kind: 'jar', pack: '땅콩버터' }],
      ['하늘목장', '무염 버터 1kg', '1kg', 1000, 'g', 21900, 0, 'COLD', 'DAWN', { desc: '업소용 무염 버터', soldOut: true }],
    ],
  },
  {
    keyword: '계란', category: '계란', kind: 'tray', items: [
      ['새벽농장', '무항생제 특란 30구', '30구', 30, '개', 11900, 0, 'COLD', 'DAWN', { desc: '무항생제 인증 농장의 특란', pack: '특란', sales: 9700 }],
      ['해밀농장', '1등급 대란 30구', '30구', 30, '개', 9900, 0, 'COLD', 'DAWN', { desc: '1등급 판정을 받은 대란', pack: '대란' }],
      ['새벽농장', '동물복지 유정란 15구', '15구', 15, '개', 8900, 0, 'COLD', 'DAWN', { desc: '넓은 축사에서 자란 닭의 유정란', pack: '유정란' }],
      ['해밀농장', '1등급 왕란 30구', '30구', 30, '개', 12900, 8, 'COLD', 'DAWN', { desc: '알이 큰 왕란', pack: '왕란' }],
      ['새벽곳간', '목초 먹은 유정란 10구', '10구', 10, '개', 5900, 0, 'COLD', 'DAWN', { desc: '목초를 먹여 키운 닭의 유정란', pack: '유정란' }],
      ['해밀농장', '대란 (30구 X 3판)', '30구 X 3판', 90, '개', 27900, 10, 'COLD', 'PARCEL', { desc: '대란 3판 묶음', pack: '대란', maxEa: 10 }],
      ['새벽농장', '맥반석 구운란 30구', '30구', 30, '개', 13900, 0, 'AMBIENT', 'DAWN', { desc: '껍질째 구운 반숙 구운란', pack: '구운란' }],
      ['초록들', '무항생제 대란 20구', '20구', 20, '개', 7900, 0, 'COLD', 'DAWN', { desc: '무항생제 대란 20구', pack: '대란' }],
      ['해밀농장', '메추리알 50구', '50구', 50, '개', 4900, 0, 'COLD', 'DAWN', { desc: '조림용 메추리알', pack: '메추리알' }],
      ['새벽농장', '동물복지 특란 30구', '30구', 30, '개', 14900, 0, 'COLD', 'DAWN', { desc: '동물복지 인증 특란', soldOut: true, pack: '특란' }],
    ],
  },
  {
    keyword: '크림치즈', category: '유제품', kind: 'tub', items: [
      ['필라목장', '크림치즈 1.36kg', '1.36kg', 1360, 'g', 21900, 0, 'COLD', 'PARCEL', { desc: '치즈케이크·베이글용 업소 크림치즈', sales: 8600 }],
      ['서울목장', '크림치즈 200g', '200g', 200, 'g', 4900, 0, 'COLD', 'DAWN', { desc: '부드럽게 발리는 플레인 크림치즈' }],
      ['필라목장', '크림치즈 226g', '226g', 226, 'g', 4500, 0, 'COLD', 'DAWN', { desc: '진하고 꾸덕한 크림치즈' }],
      ['하늘목장', '라이트 크림치즈 200g', '200g', 200, 'g', 4700, 0, 'COLD', 'DAWN', { desc: '지방을 줄인 가벼운 크림치즈', pack: '라이트' }],
      ['베이킹하우스', '크림치즈 1kg (블록)', '1kg', 1000, 'g', 15900, 10, 'COLD', 'PARCEL', { desc: '베이킹용 블록형 크림치즈', kind: 'block' }],
      ['필라목장', '딸기 크림치즈 200g', '200g', 200, 'g', 5200, 0, 'COLD', 'DAWN', { desc: '딸기 과육을 섞은 크림치즈', pack: '딸기' }],
      ['서울목장', '크림치즈 (200g X 6개)', '200g X 6개', 1200, 'g', 26900, 12, 'COLD', 'PARCEL', { desc: '플레인 크림치즈 6개 묶음', maxEa: 10 }],
      ['새벽곳간', '리코타 치즈 300g', '300g', 300, 'g', 6900, 0, 'COLD', 'DAWN', { desc: '우유와 생크림으로 만든 리코타', pack: '리코타' }],
      ['베이킹하우스', '마스카포네 치즈 500g', '500g', 500, 'g', 9900, 0, 'COLD', 'PARCEL', { desc: '티라미수용 마스카포네', pack: '마스카포네' }],
      ['하늘목장', '크림치즈 1kg', '1kg', 1000, 'g', 17900, 0, 'COLD', 'DAWN', { desc: '업소용 플레인 크림치즈', soldOut: true }],
    ],
  },
  {
    keyword: '콜드브루', category: '커피·차', kind: 'bottle', items: [
      ['한빛로스터스', '콜드브루 원액 1L', '1L', 1000, 'mL', 18900, 0, 'COLD', 'PARCEL', { desc: '12시간 찬물로 내린 커피 원액', pack: '콜드브루', sales: 9100 }],
      ['커피작업실', '콜드브루 원액 500mL', '500mL', 500, 'mL', 10900, 0, 'COLD', 'SELLER', { desc: '물이나 우유에 1:4로 섞어 마셔요', pack: '콜드브루' }],
      ['모카하우스', '디카페인 콜드브루 원액 1L', '1L', 1000, 'mL', 21900, 0, 'COLD', 'PARCEL', { desc: '디카페인 원두로 내린 원액', pack: '디카페인' }],
      ['한빛로스터스', '콜드브루 원액 (1L X 3개)', '1L X 3개', 3000, 'mL', 51900, 10, 'COLD', 'PARCEL', { desc: '콜드브루 원액 3병 묶음', pack: '콜드브루', maxEa: 10 }],
      ['새벽곳간', '콜드브루 라떼 (300mL X 6개)', '300mL X 6개', 1800, 'mL', 14900, 0, 'COLD', 'DAWN', { desc: '우유를 섞어 바로 마시는 병 음료', pack: '라떼' }],
      ['커피작업실', '콜드브루 원액 1L', '1L', 1000, 'mL', 17500, 5, 'COLD', 'SELLER', { desc: '산미가 적고 고소한 원액', pack: '콜드브루' }],
      ['모카하우스', '콜드브루 커피백 (35g X 10개)', '35g X 10개', 350, 'g', 13900, 0, 'AMBIENT', 'PARCEL', { desc: '물에 담가 두면 완성되는 커피백', kind: 'pouch', pack: '커피백' }],
      ['카페마스터', '콜드브루 블랙 (500mL X 12개)', '500mL X 12개', 6000, 'mL', 23900, 0, 'AMBIENT', 'PARCEL', { desc: '희석 없이 마시는 완제품 커피', pack: '블랙' }],
      ['커피작업실', '콜드브루 원액 2L', '2L', 2000, 'mL', 33900, 0, 'COLD', 'SELLER', { desc: '업소용 대용량 원액', pack: '콜드브루' }],
      ['한빛로스터스', '콜드브루 원액 500mL', '500mL', 500, 'mL', 10500, 0, 'COLD', 'PARCEL', { desc: '12시간 찬물로 내린 커피 원액', soldOut: true, pack: '콜드브루' }],
    ],
  },
  {
    keyword: '아이스티', category: '커피·차', kind: 'box', items: [
      ['티하우스', '복숭아 아이스티 파우더 1kg', '1kg', 1000, 'g', 9900, 0, 'AMBIENT', 'PARCEL', { desc: '찬물에 바로 녹는 복숭아맛 분말', pack: '아이스티', sales: 8900 }],
      ['카페마스터', '아이스티 믹스 레몬맛 1kg', '1kg', 1000, 'g', 8900, 0, 'AMBIENT', 'PARCEL', { desc: '상큼한 레몬맛 아이스티 분말', pack: '레몬' }],
      ['티하우스', '복숭아 아이스티 파우더 (1kg X 6개)', '1kg X 6개', 6000, 'g', 54000, 10, 'AMBIENT', 'PARCEL', { desc: '복숭아 아이스티 6봉 한 박스', pack: '아이스티', maxEa: 5 }],
      ['새벽곳간', '아이스티 파우더 500g', '500g', 500, 'g', 5500, 0, 'AMBIENT', 'DAWN', { desc: '소용량 복숭아 아이스티 분말', pack: '아이스티' }],
      ['카페마스터', '복숭아 아이스티 파우더 1kg', '1kg', 1000, 'g', 9500, 5, 'AMBIENT', 'PARCEL', { desc: '진한 복숭아 향 아이스티 분말', pack: '아이스티' }],
      ['티하우스', '제로 복숭아 아이스티 파우더 500g', '500g', 500, 'g', 7900, 0, 'AMBIENT', 'PARCEL', { desc: '당류 0g 아이스티 분말', pack: '제로' }],
      ['잎차상회', '아이스티 베이스 액상 1L', '1L', 1000, 'mL', 11900, 0, 'AMBIENT', 'SELLER', { desc: '물에 타기만 하면 되는 액상 베이스', kind: 'bottle', pack: '베이스' }],
      ['티하우스', '홍차 티백 100개', '100개', 100, '개', 12900, 0, 'AMBIENT', 'PARCEL', { desc: '직접 우려 만드는 아이스티용 홍차', pack: '홍차' }],
      ['카페마스터', '아이스티 스틱 (14g X 50개)', '14g X 50개', 700, 'g', 12900, 0, 'AMBIENT', 'PARCEL', { desc: '한 잔씩 나눠 담은 스틱형', pack: '스틱' }],
      ['잎차상회', '복숭아 아이스티 파우더 1kg', '1kg', 1000, 'g', 10500, 0, 'AMBIENT', 'SELLER', { desc: '국산 복숭아 농축액을 넣은 분말', soldOut: true, pack: '아이스티' }],
    ],
  },
];

const UNIT_BASE = { mL: 100, g: 100, 개: 1 };

function salePrice(price, rate) {
  return rate > 0 ? Math.round((price * (1 - rate / 100)) / 10) * 10 : price;
}

function unitPriceText(price, amount, unit) {
  const base = UNIT_BASE[unit];
  const per = Math.round((price / amount) * base);
  return `${base}${unit} 당 ${per.toLocaleString('ko-KR')}원`;
}

// 결정적인 의사 난수 (빌드마다 같은 값)
function seeded(n) {
  const x = Math.sin(n * 9301 + 49297) * 233280;
  return x - Math.floor(x);
}

// 판매자와 배송비 규칙. fee: 기본 배송비, freeMin: 이 금액 이상이면 무료 (0 = 항상 무료, null = 무료 조건 없음)
// arrivalDays: 지금 주문하면 며칠 뒤 도착하는지 (화면 문장 arrival 과 같은 뜻, 실행기가 읽는 도착 예정일에 쓴다. 범위면 늦은 쪽)
const SAEBYEOK_SELLER = { id: 'SB', name: '새벽곳간', fee: DELIVERY_FEE, freeMin: FREE_DELIVERY_MIN, arrival: null };

const HB_SELLERS = [
  { id: 'HB01', name: '한바구니직영', fee: 3000, freeMin: 19800, arrival: '내일 도착 보장', arrivalDays: 1, fast: true, official: true, satisfaction: 98.7, suffix: '' },
  { id: 'HB02', name: '한빛식자재', fee: 0, freeMin: 0, arrival: '모레 도착 예정', arrivalDays: 2, satisfaction: 96.2, suffix: ' 업소용' },
  { id: 'HB03', name: '카페재료창고', fee: 3000, freeMin: 30000, arrival: '내일 도착 보장', arrivalDays: 1, fast: true, satisfaction: 94.8, suffix: ' 카페용' },
  { id: 'HB04', name: '골목마트', fee: 2500, freeMin: null, arrival: '모레 도착 예정', arrivalDays: 2, satisfaction: 91.5, suffix: ' 당일발송' },
  { id: 'HB05', name: '바리스타마켓', fee: 0, freeMin: 0, arrival: '3일 이내 도착', arrivalDays: 3, satisfaction: 97.1, suffix: ' 바리스타 추천' },
  { id: 'HB06', name: '산지직송농장', fee: 4000, freeMin: 50000, arrival: '3일 이내 도착', arrivalDays: 3, satisfaction: 93.4, suffix: ' 산지직송' },
];

const ALL_SELLERS = new Map([SAEBYEOK_SELLER, ...HB_SELLERS].map((s) => [s.id, s]));

export function getSeller(id) {
  return ALL_SELLERS.get(id) ?? SAEBYEOK_SELLER;
}

export const SELLERS = IS_HANBAGUNI ? HB_SELLERS : [SAEBYEOK_SELLER];

// 판매자 한 곳에서 산 금액(subtotal)에 붙는 배송비
export function shippingFee(seller, subtotal) {
  if (subtotal <= 0 || seller.fee === 0 || seller.freeMin === 0) return 0;
  if (seller.freeMin !== null && subtotal >= seller.freeMin) return 0;
  return seller.fee;
}

export function shippingText(seller) {
  if (seller.fee === 0 || seller.freeMin === 0) return '무료배송';
  if (seller.freeMin === null) return `배송비 ${seller.fee.toLocaleString('ko-KR')}원`;
  return `배송비 ${seller.fee.toLocaleString('ko-KR')}원 (${seller.freeMin.toLocaleString('ko-KR')}원 이상 무료)`;
}

function makeProduct({ no, group, row, seq, seller, priceFactor = 1, rateOverride, nameSuffix = '', groupKey, isAd = false }) {
  const [brand, name, volume, amount, unit, rawPrice, rawRate, storage, delivery, extra = {}] = row;
  const price = Math.round((rawPrice * priceFactor) / 10) * 10;
  const rate = rateOverride ?? rawRate;
  const sales = salePrice(price, rate);
  const options = extra.options ?? [null];
  return {
    no: String(no),
    groupKey,
    keyword: group.keyword,
    category: group.category,
    brand,
    name: `[${brand}] ${name}${nameSuffix}`,
    shortDescription: extra.desc ?? '',
    kind: extra.kind ?? group.kind,
    tone: BRAND_TONE[brand] ?? '#1F5E4B',
    pack: extra.pack ?? group.keyword,
    volume,
    salesUnit: '1개',
    unit: { amount, label: unit },
    basePrice: price,
    discountRate: rate,
    salesPrice: sales,
    unitPriceText: unitPriceText(sales, amount, unit),
    storage,
    delivery,
    seller,
    isAd,
    isSoldOut: Boolean(extra.soldOut),
    isLowStock: Boolean(extra.lowStock),
    minEa: 1,
    maxEa: extra.maxEa ?? DEFAULT_MAX_EA,
    rating: Math.round((4 + seeded(seq + 300) * 0.9) * 10) / 10,
    reviewCount: Math.floor(seeded(seq) * 9000) + 30,
    sales: extra.sales ?? Math.floor(seeded(seq + 500) * 7000) + 100,
    newRank: Math.floor(seeded(seq + 900) * 1000),
    dealProducts: options.map((opt, oi) => ({
      no: `${no}${oi + 1}`,
      name: opt ? `${name} · ${opt}` : name,
      optionName: opt,
      basePrice: price,
      salesPrice: sales,
      isSoldOut: Boolean(extra.soldOut),
    })),
  };
}

function buildSaebyeok() {
  return GROUPS.flatMap((group, gi) =>
    group.items.map((row, i) =>
      makeProduct({ no: 5100000 + (gi + 1) * 100 + (i + 1), group, row, seq: gi * 10 + i, seller: SAEBYEOK_SELLER, groupKey: `${gi}-${i}` }),
    ),
  );
}

// 한바구니: 상품마다 판매자 1곳 + 앞쪽 3개 상품은 판매자 2곳이 더 판다 (가격 · 배송비가 다름)
function buildHanbaguni() {
  const RATES = [0, 0, 5, 8, 10, 13, 15, 20];
  return GROUPS.flatMap((group, gi) =>
    group.items.flatMap((row, i) => {
      const seq = gi * 10 + i;
      const base = (gi * 3 + i) % HB_SELLERS.length;
      const sellers = i < 3 ? [base, (base + 2) % 6, (base + 4) % 6] : [base];
      return sellers.map((si, k) => {
        const seller = HB_SELLERS[si];
        const s = seq * 7 + k * 13;
        return makeProduct({
          no: k === 0 ? 6100000 + (gi + 1) * 100 + (i + 1) : 6100000 + (gi + 1) * 100 + 50 + i * 2 + k,
          group,
          row,
          seq: s,
          seller,
          priceFactor: 0.94 + seeded(s + 40) * 0.16,
          rateOverride: k === 0 ? undefined : RATES[Math.floor(seeded(s + 70) * RATES.length)],
          nameSuffix: seller.suffix,
          groupKey: `${gi}-${i}`,
          isAd: k === 0 && (i === 4 || i === 7),
        });
      });
    }),
  );
}

export const PRODUCTS = IS_HANBAGUNI ? buildHanbaguni() : buildSaebyeok();

// 같은 상품을 파는 다른 판매자 (상품 상세의 "다른 판매자" 목록)
export function getOtherSellers(product) {
  return PRODUCTS.filter((p) => p.groupKey === product.groupKey && p.no !== product.no);
}

export const KEYWORDS = GROUPS.map((g) => ({ keyword: g.keyword, kind: g.kind, category: g.category }));

export const CATEGORIES = ['유제품', '커피·차', '과일·베이킹', '시럽·소스', '계란'];

const BY_NO = new Map(PRODUCTS.map((p) => [p.no, p]));
const BY_DEAL = new Map(PRODUCTS.flatMap((p) => p.dealProducts.map((d) => [d.no, { product: p, deal: d }])));

export function getProduct(no) {
  return BY_NO.get(String(no)) ?? null;
}

export function getDeal(dealNo) {
  return BY_DEAL.get(String(dealNo)) ?? null;
}

export const SORTS = IS_HANBAGUNI
  ? [
      { value: 'recommend', label: '랭킹순' },
      { value: 'price_asc', label: '낮은가격순' },
      { value: 'price_desc', label: '높은가격순' },
      { value: 'review', label: '리뷰많은순' },
      { value: 'new', label: '최신순' },
    ]
  : [
      { value: 'recommend', label: '추천순' },
      { value: 'new', label: '신상품순' },
      { value: 'sales', label: '판매량순' },
      { value: 'benefit', label: '혜택순' },
      { value: 'price_asc', label: '낮은 가격순' },
      { value: 'price_desc', label: '높은 가격순' },
    ];

export function searchProducts({ keyword = '', sort = 'recommend', category = '', delivery = '', benefit = '', seller = '' }) {
  const q = keyword.replace(/\s+/g, '').toLowerCase();
  let list = PRODUCTS.filter((p) => {
    if (!q) return true;
    const hay = `${p.name}${p.category}${p.keyword}`.replace(/\s+/g, '').toLowerCase();
    return hay.includes(q);
  });
  if (category) list = list.filter((p) => p.category === category);
  if (delivery) list = list.filter((p) => p.delivery === delivery);
  if (benefit === 'free') list = list.filter((p) => p.seller.fee === 0 || p.seller.freeMin === 0);
  if (benefit === 'fast') list = list.filter((p) => p.seller.fast);
  if (seller) list = list.filter((p) => p.seller.id === seller);
  const sorted = [...list];
  const soldOutLast = (a, b) => Number(a.isSoldOut) - Number(b.isSoldOut);
  switch (sort) {
    case 'new': sorted.sort((a, b) => soldOutLast(a, b) || a.newRank - b.newRank); break;
    case 'sales': sorted.sort((a, b) => soldOutLast(a, b) || b.sales - a.sales); break;
    case 'benefit': sorted.sort((a, b) => soldOutLast(a, b) || b.discountRate - a.discountRate); break;
    case 'price_asc': sorted.sort((a, b) => soldOutLast(a, b) || a.salesPrice - b.salesPrice); break;
    case 'price_desc': sorted.sort((a, b) => soldOutLast(a, b) || b.salesPrice - a.salesPrice); break;
    case 'review': sorted.sort((a, b) => soldOutLast(a, b) || b.reviewCount - a.reviewCount); break;
    // 추천순(랭킹순): 검색어와 같은 재료 묶음을 먼저 (딸기 → 딸기 상품, 그다음 딸기우유 · 딸기 크림치즈)
    default: {
      const exact = (p) => Number(p.keyword === keyword.trim());
      sorted.sort((a, b) => soldOutLast(a, b) || exact(b) - exact(a) || (IS_HANBAGUNI ? b.sales - a.sales : 0));
    }
  }
  return sorted;
}
