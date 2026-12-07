import { Delete } from 'lucide-react'
import { cn } from '@/lib/utils'

/** 잠금 비밀번호 6자리 입력 (점 + 숫자 패드). 값은 부모가 들고, 6자리가 되면 부모가 확인한다 */
export default function PinPad({ value, onChange, disabled = false }) {
  const press = (key) => {
    if (disabled) return
    if (key === 'del') return onChange(value.slice(0, -1))
    if (value.length < 6) onChange(value + key)
  }
  return (
    <>
      <div className="flex justify-center gap-3.5" role="status" aria-label={`${value.length}자리 입력`}>
        {Array.from({ length: 6 }, (_, i) => (
          <span key={i} className={cn('size-3.5 rounded-full', i < value.length ? 'bg-woori-deep' : 'bg-line')} />
        ))}
      </div>
      <div className="grid w-full grid-cols-3 gap-2">
        {['1', '2', '3', '4', '5', '6', '7', '8', '9', '', '0', 'del'].map((k, i) =>
          k === '' ? (
            <span key={i} />
          ) : (
            <button
              key={i}
              type="button"
              disabled={disabled}
              aria-label={k === 'del' ? '지우기' : k}
              onClick={() => press(k)}
              className="flex h-14 items-center justify-center rounded-[14px] bg-surface-muted text-[22px] font-medium text-ink disabled:opacity-60"
            >
              {k === 'del' ? <Delete size={22} /> : k}
            </button>
          ),
        )}
      </div>
    </>
  )
}
