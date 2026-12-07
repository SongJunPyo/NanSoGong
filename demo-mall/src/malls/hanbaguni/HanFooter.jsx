import HanLogo from './HanLogo';

export default function HanFooter() {
  return (
    <footer className="mt-24 border-t border-line bg-white">
      <div className="wrap flex flex-wrap gap-x-5 gap-y-2 border-b border-line-soft py-4 text-[12px] text-ink-2">
        <span>회사소개</span>
        <span>이용약관</span>
        <b className="font-semibold text-ink">개인정보처리방침</b>
        <span>판매자센터</span>
        <span>고객센터 0000-0000</span>
      </div>
      <div className="wrap py-8 text-[12px] leading-[1.9] text-ink-3">
        <HanLogo size="sm" />
        <p className="mt-3 max-w-[760px]">
          한바구니는 소상공인 매장 운영 에이전트 <b className="font-semibold text-ink-2">난소공</b>의 발주 기능을 시연하기 위해 만든 가상 오픈마켓입니다.
          판매자 · 상품 · 가격 · 브랜드는 모두 가상이며, 실제 주문 · 결제 · 배송이 이루어지지 않습니다.
        </p>
        <p className="mt-2">© 2026 NanSoGong Demo</p>
      </div>
    </footer>
  );
}
