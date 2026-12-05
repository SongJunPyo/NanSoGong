const chip = (selected) => `min-h-11 rounded-chip px-3 py-2 text-caption ${selected ? 'bg-woori-deep font-bold text-white' : 'bg-surface-muted text-ink-sub hover:bg-woori-tint'} focus-visible:outline-2 focus-visible:outline-woori-blue disabled:cursor-not-allowed disabled:opacity-50`

/**
 * 요즘 카페 트렌드 키워드 버튼 (#442). 신메뉴 추천의 트렌드 방향을 고른다. 추가 요청 입력은 단계 화면에서 처리한다.
 * view = trendKeywordsView 결과, picked = 고른 키워드(null 이면 선택 안 함). 버튼은 고르기만 하고 추천을 시작하지 않는다.
 * 고른 키워드의 이유 한 문장만 보이고 근거 글 링크는 보이지 않는다.
 */
export default function MenuTrendKeywords({ view, picked, onPick, disabled = false }) {
  const entry = view.keywords.find((keyword) => keyword.keyword === picked)
  return (
    <div className="flex flex-col gap-2">
      <p id="menu-trend-keywords" className="text-caption font-medium text-ink-sub">요즘 카페 키워드{view.baseText ? ` · ${view.baseText}` : ''}</p>
      <div role="group" aria-labelledby="menu-trend-keywords" className="flex flex-wrap gap-2">
        {view.keywords.map(({ keyword }) => <button key={keyword} type="button" disabled={disabled} aria-pressed={picked === keyword} onClick={() => onPick(keyword)} className={chip(picked === keyword)}>{keyword}</button>)}
        <button type="button" disabled={disabled} aria-pressed={picked === null} onClick={() => onPick(null)} className={chip(picked === null)}>선택 안 함</button>
      </div>
      {entry?.reason && <p className="rounded-input bg-surface-muted p-3 text-caption text-ink-sub">{entry.reason}</p>}
    </div>
  )
}
