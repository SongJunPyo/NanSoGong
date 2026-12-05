'use client';

import { useState } from 'react';
import Modal from '@/components/Modal';
import { useMall } from '@/lib/store';

const EMPTY = { label: '', receiverName: '', receiverPhone: '', address1: '', address2: '', pickupPlace: '문 앞', entrance: '공동현관 없음', isDefault: false };
const PICKUP = ['문 앞', '경비실', '택배함', '매장 안'];

function AddressForm({ initial, onDone }) {
  const saveAddress = useMall((s) => s.saveAddress);
  const [error, setError] = useState('');
  const submit = (e) => {
    e.preventDefault();
    const f = Object.fromEntries(new FormData(e.currentTarget).entries());
    if (!f.address1?.trim() || !f.receiverName?.trim() || !f.receiverPhone?.trim()) {
      setError('주소 · 받으실 분 · 연락처를 입력해주세요.');
      return;
    }
    saveAddress({ ...initial, ...f, isDefault: f.isDefault === 'on' || initial.isDefault });
    onDone();
  };
  const input = (name, label, placeholder) => (
    <div>
      <label htmlFor={`ad-${name}`} className="mb-1.5 block text-[13px] font-medium">{label}</label>
      <input id={`ad-${name}`} name={name} defaultValue={initial[name]} placeholder={placeholder} className="field" />
    </div>
  );
  return (
    <form onSubmit={submit} className="space-y-4 p-6" noValidate>
      <h2 id="address-form-title" className="text-[18px] font-semibold">{initial.id ? '배송지 수정' : '새 배송지 추가'}</h2>
      {input('label', '배송지 이름', '예: 매장, 창고')}
      {input('address1', '주소', '도로명 주소')}
      {input('address2', '상세주소', '층 · 호수 · 매장명')}
      <div className="grid grid-cols-2 gap-3">
        {input('receiverName', '받으실 분', '이름')}
        {input('receiverPhone', '연락처', '010-0000-0000')}
      </div>
      <fieldset>
        <legend className="mb-1.5 text-[13px] font-medium">받으실 장소</legend>
        <div className="flex flex-wrap gap-2">
          {PICKUP.map((p) => (
            <label key={p} className="cursor-pointer">
              <input type="radio" name="pickupPlace" value={p} defaultChecked={initial.pickupPlace === p} className="peer sr-only" />
              <span className="inline-block rounded-full border border-line px-4 py-2 text-[13px] peer-checked:border-brand peer-checked:bg-brand-tint peer-checked:font-semibold peer-checked:text-brand">{p}</span>
            </label>
          ))}
        </div>
      </fieldset>
      {input('entrance', '공동현관 출입방법', '예: 공동현관 없음, 비밀번호 #1234')}
      {!initial.isDefault && (
        <label className="flex items-center gap-2 text-[14px]">
          <input type="checkbox" name="isDefault" className="h-5 w-5" /> 기본 배송지로 저장
        </label>
      )}
      {error && <p role="alert" className="text-[13px] text-sale">{error}</p>}
      <div className="grid grid-cols-2 gap-2 pt-2">
        <button type="button" className="btn btn-line h-12 text-[15px]" onClick={onDone}>취소</button>
        <button type="submit" className="btn btn-primary h-12 text-[15px]">저장</button>
      </div>
    </form>
  );
}

export default function AddressPage() {
  const list = useMall((s) => s.addresses[s.session]) ?? [];
  const setDefaultAddress = useMall((s) => s.setDefaultAddress);
  const removeAddress = useMall((s) => s.removeAddress);
  const [editing, setEditing] = useState(null);

  return (
    <>
      <div className="flex items-end justify-between border-b border-ink/80 pb-4">
        <div>
          <h1 className="text-[22px] font-semibold">배송지 관리</h1>
          <p className="mt-1 text-[13px] text-ink-3">기본 배송지가 장바구니와 주문서에 자동으로 들어가요.</p>
        </div>
        <button type="button" onClick={() => setEditing(EMPTY)} className="text-[14px] font-medium text-brand">+ 새 배송지 추가</button>
      </div>

      {list.length === 0 ? (
        <p className="py-24 text-center text-[15px] text-ink-2">등록된 배송지가 없어요. 새 배송지를 추가해 주세요.</p>
      ) : (
        <ul className="divide-y divide-line-soft">
          {list.map((a) => (
            <li key={a.id} className="flex flex-col gap-3 py-5 sm:flex-row sm:items-center">
              <div className="min-w-0 flex-1">
                <p className="flex items-center gap-2 text-[15px] font-medium">
                  {a.label || '배송지'}
                  {a.isDefault && <span className="rounded-full bg-brand-tint px-2.5 py-0.5 text-[11px] font-semibold text-brand">기본배송지</span>}
                </p>
                <p className="mt-1 text-[14px]">{a.address1} {a.address2}</p>
                <p className="mt-1 text-[13px] text-ink-3">{a.receiverName} · {a.receiverPhone} · {a.pickupPlace} · {a.entrance}</p>
              </div>
              <div className="flex shrink-0 gap-1.5">
                {!a.isDefault && (
                  <button type="button" onClick={() => setDefaultAddress(a.id)} className="h-9 rounded-[4px] border border-line px-3 text-[13px] hover:border-ink">기본으로</button>
                )}
                <button type="button" onClick={() => setEditing(a)} className="h-9 rounded-[4px] border border-line px-3 text-[13px] hover:border-ink">수정</button>
                {!a.isDefault && (
                  <button type="button" onClick={() => removeAddress(a.id)} className="h-9 rounded-[4px] border border-line px-3 text-[13px] text-ink-2 hover:border-ink">삭제</button>
                )}
              </div>
            </li>
          ))}
        </ul>
      )}

      <Modal open={Boolean(editing)} onClose={() => setEditing(null)} labelledBy="address-form-title" width="w-[480px]">
        {editing && <AddressForm initial={editing} onDone={() => setEditing(null)} />}
      </Modal>
    </>
  );
}
