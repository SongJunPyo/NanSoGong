import Logo from './Logo';

export default function Footer() {
  return (
    <footer className="mt-24 border-t border-line-soft bg-white">
      <div className="wrap flex flex-col gap-10 py-12 md:flex-row md:justify-between">
        <div>
          <h2 className="text-[20px] font-semibold">고객센터</h2>
          <p className="mt-4 text-[28px] font-bold tracking-tight">0000-0000</p>
          <p className="mt-1 text-[14px] text-ink-2">월~토요일 오전 7시 - 오후 6시 (시연용 번호)</p>
        </div>
        <div className="max-w-[520px] text-[12px] leading-[1.9] text-ink-3">
          <Logo size="sm" />
          <p className="mt-4">
            새벽곳간은 소상공인 매장 운영 에이전트 <b className="font-semibold text-ink-2">난소공</b>의 발주 기능을 시연하기 위해 만든
            가상 쇼핑몰입니다. 상품 · 가격 · 브랜드는 모두 가상이며, 실제 주문 · 결제 · 배송이 이루어지지 않습니다.
          </p>
          <p className="mt-3">© 2026 NanSoGong Demo</p>
        </div>
      </div>
    </footer>
  );
}
