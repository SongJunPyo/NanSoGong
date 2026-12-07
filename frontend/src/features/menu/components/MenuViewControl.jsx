/** 메뉴 화면 안의 보기·필터 선택. 일반 버튼으로 Tab·Enter·Space 조작을 지원한다. */
export default function MenuViewControl({ label, items, value, onChange, variant = 'segmented' }) {
  const underline = variant === 'underline'
  return (
    <div role="group" aria-label={label} className={underline ? 'flex min-w-0 gap-3 sm:gap-5' : 'segmented-control flex min-w-0 gap-1 rounded-card border border-line/60 bg-surface-muted p-1'}>
      {items.map((item) => (
        <button
          key={item.value}
          type="button"
          aria-pressed={value === item.value}
          onClick={() => onChange(item.value)}
          className={`min-h-8 min-w-0 px-1.5 text-[12px] transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue sm:text-label ${underline
            ? `border-b-2 font-bold ${value === item.value ? 'border-ink text-ink' : 'border-transparent text-ink-sub hover:text-ink'}`
            : `flex-1 rounded-input ${value === item.value ? 'bg-white font-bold text-woori-deep shadow-sm' : 'font-medium text-ink-sub hover:bg-woori-tint hover:text-woori-deep'}`}`}
        >
          {item.label}
        </button>
      ))}
    </div>
  )
}
