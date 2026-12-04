/** 기간·문장은 저장 결과를 그대로 사용하고, 확인된 변화와 추정 요인만 구분한다. */
export default function SalesAnalysisCauses({ causes = [], limit = Infinity, showBasis = false }) {
  const items = causes.slice(0, limit)
  const observed = items.filter((cause) => cause.kind === 'OBSERVED')
  const possible = items.filter((cause) => cause.kind !== 'OBSERVED')
  const [summary, ...additional] = observed
  return <div className="flex min-w-0 flex-col gap-4">
    {!items.length && <p className="text-caption leading-relaxed text-ink-sub">원인을 설명할 자료가 부족해요.</p>}
    {summary && <div className="min-w-0">
      <p title={summary.basis} className="break-words text-[15px] font-bold leading-7 text-ink sm:text-body sm:leading-8">{summary.observed}</p>
      {showBasis && <p className="mt-1 text-caption leading-relaxed text-ink-sub">{summary.basis}</p>}
    </div>}
    {possible.length > 0 && <section aria-label="가능한 요인" className="min-w-0 rounded-2xl border border-woori-blue/10 bg-woori-tint/60 p-3 sm:p-4">
      <span className="inline-flex rounded-md bg-white px-2 py-1 text-[11px] font-semibold text-woori-deep">가능한 요인</span>
      <ul className="mt-2 flex flex-col gap-3">{possible.map((cause, index) => <li key={`${index}:${cause.observed}`} className="min-w-0">
        <p title={cause.basis} className="break-words text-label leading-7 text-ink">{cause.observed}</p>
        {showBasis && <p className="mt-1 text-caption leading-relaxed text-ink-sub">{cause.basis}</p>}
      </li>)}</ul>
    </section>}
    {additional.length > 0 && <section aria-label="함께 확인한 변화" className="min-w-0 rounded-xl bg-surface-muted p-3 sm:p-4">
      <p className="mb-2 text-[11px] font-semibold text-ink-sub">함께 확인한 변화</p>
      <ul className="flex flex-col gap-2">{additional.map((cause, index) => <li key={`${index}:${cause.observed}`} className="min-w-0">
        <p title={cause.basis} className="break-words text-caption font-medium leading-6 text-ink">{cause.observed}</p>
        {showBasis && <p className="mt-1 text-caption leading-relaxed text-ink-sub">{cause.basis}</p>}
      </li>)}</ul>
    </section>}
    {items.length > 0 && <p className="text-[11px] leading-relaxed text-ink-sub">함께 나타난 변화이며 확정된 원인은 아니에요.</p>}
  </div>
}
