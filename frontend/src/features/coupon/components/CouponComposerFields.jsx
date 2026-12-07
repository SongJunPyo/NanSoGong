export const COUPON_INPUT = 'min-h-12 w-full min-w-0 rounded-input border border-line bg-white px-3 py-2.5 text-label text-ink outline-none focus:border-woori-blue focus:ring-2 focus:ring-woori-blue/15'

export function CouponChoices({ label, items, value, onChange }) {
  return <div role="group" aria-label={label} className="segmented-control flex gap-1 rounded-input bg-surface-muted p-1">
    {items.map((item) => <button type="button" key={item.value} aria-pressed={value === item.value} onClick={() => onChange(item.value)} className={`min-h-11 min-w-0 flex-1 cursor-pointer rounded-[10px] px-2 text-label transition focus-visible:outline-2 focus-visible:outline-woori-blue ${value === item.value ? 'bg-white font-bold text-ink shadow-sm' : 'text-ink-sub hover:text-ink'}`}>{item.label}</button>)}
  </div>
}

export function CouponField({ label, required, children, error, hint }) {
  return <div className="space-y-2.5"><div className="text-label font-bold text-ink">{label}{required && <span aria-hidden="true" className="ml-1 text-danger">•</span>}</div>{children}{hint && <p className="text-caption text-ink-sub">{hint}</p>}{error && <p role="alert" className="text-caption text-danger">{error}</p>}</div>
}
