'use client';

import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useEffect, useState } from 'react';
import PackShot from '@/components/PackShot';
import { IconChevron } from '@/components/Icons';
import { getProduct, getSeller } from '@/data/products';
import { IS_HANBAGUNI } from '@/mall/config';
import { fetchCheckout, useMall, useMallReady } from '@/lib/store';
import { PAYMENT_METHODS } from '@/lib/payment';
import { num } from '@/lib/format';
import { checkoutAttrs, checkoutLineAttrs } from '@/lib/facts';

function Block({ title, aside, children }) {
  return (
    <section className="pt-[60px]" aria-label={title}>
      <div className="flex items-end justify-between border-b border-ink/80 pb-4">
        <h2 className="text-[20px] font-medium">{title}</h2>
        {aside}
      </div>
      {children}
    </section>
  );
}

function InfoRow({ label, children }) {
  return (
    <div className="flex flex-col gap-1 py-3 text-[14px] sm:flex-row sm:gap-0">
      <dt className="w-[190px] shrink-0 font-medium">{label}</dt>
      <dd className="min-w-0 flex-1">{children}</dd>
    </div>
  );
}

function Notice({ title, body, action }) {
  return (
    <div className="wrap">
      <div className="mx-auto max-w-[460px] py-28 text-center">
        <h1 className="text-[22px] font-semibold">{title}</h1>
        <p className="mt-3 text-[15px] leading-relaxed text-ink-2">{body}</p>
        <div className="mt-8 flex justify-center gap-2">{action}</div>
      </div>
    </div>
  );
}

export default function CheckoutView({ checkoutId }) {
  const hydrated = useMallReady();
  const router = useRouter();
  const session = useMall((s) => s.session);
  const placeOrder = useMall((s) => s.placeOrder);
  const logout = useMall((s) => s.logout);

  // 서버에서 읽은 주문서: { status, data: { checkout, member, address, savedPayment } } (#482)
  const [loaded, setLoaded] = useState(null);
  const [itemsOpen, setItemsOpen] = useState(false);
  const [method, setMethod] = useState(null);
  const [agreed, setAgreed] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const loginUrl = `/member/login?internalUrl=${encodeURIComponent(`/order/checkout/${checkoutId}`)}`;

  // 다른 기기에서 링크를 연 경우: 로그인부터
  useEffect(() => {
    if (hydrated && !session) router.replace(loginUrl);
  }, [hydrated, session, router, loginUrl]);

  useEffect(() => {
    if (!hydrated || !session) return undefined;
    let alive = true;
    fetchCheckout(checkoutId).then((r) => {
      if (!alive) return;
      if (r.status === 401) router.replace(loginUrl);
      else setLoaded({ ...r, session });
    });
    return () => {
      alive = false;
    };
  }, [hydrated, session, checkoutId, router, loginUrl]);

  if (!hydrated || !session || !loaded || loaded.session !== session) return <div className="wrap"><h1 className="page-title">주문서</h1></div>;
  const checkout = loaded.status === 200 ? loaded.data.checkout : null;
  const member = loaded.data.member;
  const address = loaded.data.address;
  const savedPayment = loaded.data.savedPayment;
  const chosen = method ?? savedPayment ?? null;

  if (loaded.status === 0 || loaded.status >= 500) {
    return (
      <Notice
        title="주문서를 불러오지 못했어요"
        body="잠시 후 다시 시도해주세요."
        action={<button type="button" className="btn btn-primary h-12 px-8 text-[15px]" onClick={() => window.location.reload()}>다시 시도</button>}
      />
    );
  }

  if (loaded.status === 403) {
    return (
      <Notice
        title="다른 계정의 주문서예요"
        body="이 주문서를 만든 계정으로 다시 로그인해야 결제할 수 있어요."
        action={
          <button
            type="button"
            className="btn btn-primary h-12 px-8 text-[15px]"
            onClick={() => {
              logout().then(() => router.replace(loginUrl));
            }}
          >
            다른 계정으로 로그인
          </button>
        }
      />
    );
  }

  if (!checkout) {
    return (
      <Notice
        title="주문서를 찾을 수 없어요"
        body="주소가 정확한지 확인해주세요. 장바구니에서 주문을 다시 진행할 수 있어요."
        action={<Link href="/cart" className="btn btn-primary h-12 px-8 text-[15px]">장바구니로 가기</Link>}
      />
    );
  }

  if (checkout.status === 'PLACED') {
    return (
      <Notice
        title="이미 결제를 진행한 주문서예요"
        body={`주문번호 ${checkout.orderNo}의 진행 상태는 주문 내역에서 확인할 수 있어요.`}
        action={<Link href="/mypage/order" className="btn btn-primary h-12 px-8 text-[15px]">주문 내역 보기</Link>}
      />
    );
  }

  // 같은 계정으로 새 주문서를 만들면 결제하지 않은 이 주문서는 닫힌다 (lib/checkout.js)
  if (checkout.status === 'EXPIRED') {
    return (
      <Notice
        title="만료된 주문서예요"
        body="같은 계정으로 새 주문서를 만들어서 이 주문서는 더 이상 결제할 수 없어요. 가장 최근에 받은 주문서 링크로 결제해주세요."
        action={<Link href="/mypage/order" className="btn btn-primary h-12 px-8 text-[15px]">주문 내역 보기</Link>}
      />
    );
  }

  if (new Date(checkout.expiresAt) < new Date()) {
    return (
      <Notice
        title="주문 시간이 초과됐어요"
        body="주문서는 만든 뒤 30분 동안만 결제할 수 있어요. 장바구니에서 주문을 다시 시도해주세요."
        action={<Link href="/cart" className="btn btn-primary h-12 px-8 text-[15px]">장바구니로 가기</Link>}
      />
    );
  }

  const { items, amounts } = checkout;
  const first = items[0];

  const pay = async () => {
    if (!chosen) return setError('결제수단을 선택해주세요.');
    if (!agreed) return setError('결제 전 동의를 확인해 주세요.');
    setBusy(true);
    const res = await placeOrder(checkoutId, chosen);
    setBusy(false);
    if (!res.ok) return setError(res.code === 'EXPIRED' ? '주문 시간이 초과되었어요. 장바구니에서 다시 주문해주세요.' : res.message);
    const path = PAYMENT_METHODS.find((m) => m.code === chosen)?.path;
    router.push(`/order/checkout/process/${path}?orderNo=${res.orderNo}`);
    return undefined;
  };

  return (
    <div className="wrap">
      {/* 실행기(#462)가 승인 범위와 대조할 값 (#516). 주문 상품을 접어 두어도 읽을 수 있게 따로 둔다 */}
      <div hidden data-checkout {...checkoutAttrs(checkout)}>
        {items.map((it) => <span key={it.dealNo} data-checkout-line {...checkoutLineAttrs(it, it.sellerName ?? getSeller(it.sellerId).name)} />)}
      </div>
      <h1 className="page-title !pb-0">주문서</h1>

      <div className="flex flex-col gap-10 lg:flex-row lg:items-start lg:gap-[60px]">
        <div className="min-w-0 flex-1">
          <Block
            title="주문 상품"
            aside={
              <button type="button" aria-expanded={itemsOpen} aria-label={itemsOpen ? '주문 상품 접기' : '주문 상품 펼치기'} onClick={() => setItemsOpen((v) => !v)}>
                <IconChevron dir={itemsOpen ? 'up' : 'down'} />
              </button>
            }
          >
            {itemsOpen ? (
              <ul className="divide-y divide-line-soft">
                {items.map((it) => {
                  const p = getProduct(it.productNo);
                  return (
                    <li key={it.dealNo} className="flex items-center gap-4 py-4">
                      <div className="w-[46px] shrink-0 overflow-hidden rounded-[3px]">{p && <PackShot product={p} />}</div>
                      <div className="min-w-0 flex-1">
                        <p className="text-[15px]">{it.name}</p>
                        {it.optionName && <p className="text-[13px] text-ink-3">{it.optionName}</p>}
                        {IS_HANBAGUNI && it.sellerId && <p className="text-[12px] text-ink-3">판매자 {getSeller(it.sellerId).name}</p>}
                      </div>
                      <span className="w-[60px] text-center text-[14px]">{it.quantity}개</span>
                      <div className="w-[110px] text-right">
                        <p className="text-[15px] font-semibold">{num(it.salesPrice * it.quantity)}원</p>
                        {it.basePrice !== it.salesPrice && <p className="text-[13px] text-ink-3 line-through">{num(it.basePrice * it.quantity)}원</p>}
                      </div>
                    </li>
                  );
                })}
              </ul>
            ) : (
              <p className="py-7 text-center text-[16px]">
                <b className="font-medium">{first.name}</b>
                {items.length > 1 && <> 외 <b className="font-medium">{items.length - 1}개</b></>} 상품을 주문합니다.
              </p>
            )}
          </Block>

          <Block title="주문자 정보">
            <dl className="py-3">
              <InfoRow label="보내는 분">{member?.name}</InfoRow>
              <InfoRow label="휴대폰">{member?.phone}</InfoRow>
              <InfoRow label="이메일">
                {member?.email}
                <p className="mt-1 text-[12px] text-ink-3">이메일을 통해 주문처리과정을 보내드립니다.</p>
              </InfoRow>
            </dl>
          </Block>

          <Block title="배송 정보" aside={<span className="text-[12px] text-ink-3">장바구니 · 마이페이지에서 배송지를 바꿀 수 있어요</span>}>
            <dl className="py-3">
              <InfoRow label="배송지">
                {address?.isDefault && <span className="mb-1.5 inline-block rounded-full bg-wash px-2.5 py-0.5 text-[12px] font-medium text-ink-2">기본배송지</span>}
                <p>{address ? `${address.address1} ${address.address2}` : '배송지를 찾을 수 없어요'}</p>
              </InfoRow>
              <InfoRow label="배송 요청사항">
                <p>{address?.receiverName}, {address?.receiverPhone}</p>
                <p className="mt-0.5 text-ink-2">{address?.pickupPlace} · {address?.entrance}</p>
                <Link href="/mypage/address" className="mt-3 inline-flex h-9 items-center rounded-[4px] border border-line px-4 text-[13px] hover:border-ink">수정</Link>
              </InfoRow>
            </dl>
          </Block>

          <Block title="결제 수단">
            <div className="py-6">
              <fieldset>
                <legend className="sr-only">결제수단 선택</legend>
                <div className="grid grid-cols-2 gap-2 sm:grid-cols-3">
                  {PAYMENT_METHODS.map((m) => {
                    const active = chosen === m.code;
                    return (
                      <label
                        key={m.code}
                        className={`flex h-[52px] cursor-pointer items-center justify-center rounded-[4px] border text-[14px] transition-colors ${active ? 'border-brand bg-brand-tint font-semibold text-brand' : 'border-line hover:border-ink-3'}`}
                      >
                        <input
                          type="radio"
                          name="payment"
                          value={m.code}
                          className="sr-only"
                          checked={active}
                          onChange={() => {
                            setMethod(m.code);
                            setError('');
                          }}
                        />
                        {m.label}
                      </label>
                    );
                  })}
                </div>
              </fieldset>
              {savedPayment && !method && <p className="mt-3 text-[13px] text-brand">지난번에 쓴 결제수단을 선택해 두었어요.</p>}
              <p className="mt-3 text-[12px] leading-relaxed text-ink-3">시연용 쇼핑몰이라 실제 결제는 일어나지 않아요. 결제 단계에서 승인 버튼만 누르면 주문이 완료돼요.</p>
            </div>
          </Block>

          <Block title="개인정보 및 결제 동의">
            <div className="py-6 text-[14px]">
              <ul className="space-y-1.5 text-ink-2">
                <li>개인정보 수집 · 이용 및 처리 동의</li>
                <li>전자지급 결제대행 서비스 이용약관 동의</li>
              </ul>
              <label className="mt-5 flex cursor-pointer items-center gap-2.5 font-medium">
                <input type="checkbox" className="h-5 w-5" checked={agreed} onChange={(e) => { setAgreed(e.target.checked); setError(''); }} />
                위 내용을 확인 하였으며 결제에 동의합니다.
              </label>
            </div>
          </Block>
        </div>

        <aside aria-label="결제금액" className="lg:sticky lg:top-[76px] lg:mt-[60px] lg:w-[284px] lg:shrink-0">
          <h2 className="pb-4 text-[20px] font-medium">결제금액</h2>
          <dl className="rounded-[6px] bg-wash p-6 text-[15px]">
            <div className="flex justify-between py-1.5"><dt>주문금액</dt><dd>{num(amounts.salesTotal)}원</dd></div>
            <div className="flex justify-between py-1 text-[13px] text-ink-3"><dt>ㄴ 상품금액</dt><dd>{num(amounts.productTotal)}원</dd></div>
            <div className="flex justify-between py-1 text-[13px] text-ink-3"><dt>ㄴ 상품할인금액</dt><dd>{amounts.discount ? '-' : ''}{num(amounts.discount)}원</dd></div>
            <div className="flex justify-between py-1.5">
              <dt>배송비{IS_HANBAGUNI && amounts.sellerCount > 1 && <span className="text-[12px] text-ink-3"> (판매자 {amounts.sellerCount}곳)</span>}</dt>
              <dd>{amounts.deliveryFee ? '+' : ''}{num(amounts.deliveryFee)}원</dd>
            </div>
            <div className="mt-4 flex items-baseline justify-between border-t border-line pt-5">
              <dt>최종결제금액</dt>
              <dd><b className="text-[24px] font-bold">{num(amounts.total)}</b> 원</dd>
            </div>
          </dl>
        </aside>
      </div>

      <div className="pt-12 text-center">
        {error && <p role="alert" className="mb-4 text-[14px] text-sale">{error}</p>}
        <button type="button" onClick={pay} disabled={busy} className="btn btn-primary h-14 w-full max-w-[240px]">
          {num(amounts.total)}원 결제하기
        </button>
        <p className="mt-6 text-[12px] leading-relaxed text-ink-3">
          [주문완료] 상태일 경우에만 주문 취소가 가능해요. 주문서는 만든 뒤 30분 동안 유효해요.
        </p>
      </div>
    </div>
  );
}
