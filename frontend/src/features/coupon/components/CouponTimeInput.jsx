import { useId } from 'react'

/** 오전/오후 휠 대신 24시간 직접 입력과 한 번에 고르는 시간 후보를 제공한다. */
export default function CouponTimeInput({ value, onChange, label, className }) {
  const id = useId()
  const format = (text) => /^\d{1,2}$/.test(text) ? `${text.padStart(2, '0')}:00` : /^\d{3,4}$/.test(text) ? `${text.slice(0, -2).padStart(2, '0')}:${text.slice(-2)}` : text
  return <><input type="text" inputMode="numeric" list={id} autoComplete="off" maxLength={5} aria-label={label} placeholder="15:00" className={className} value={value} onChange={(event) => onChange(event.target.value)} onBlur={(event) => onChange(format(event.target.value))} /><datalist id={id}>{Array.from({ length: 48 }, (_, index) => { const time = `${String(Math.floor(index / 2)).padStart(2, '0')}:${index % 2 ? '30' : '00'}`; return <option key={time} value={time} /> })}</datalist></>
}
