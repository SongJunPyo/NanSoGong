import { ExternalLink } from 'lucide-react'
import { useMenuSearchTrends } from '../queries'
import { fetchedAtText, NAVER_DATALAB_TREND_URL } from '../menuModel'
import { twoWeekTrends } from '../menuRecommendationModel'

/** 실제로 받은 날짜만 그린다. 빠진 날짜의 빈 막대는 0이 아니라 자료 없음이다. */
export default function MenuSearchTrendPanel({ keywords, menuName }) {
  const names = (keywords ?? []).map((name) => name.trim()).filter(Boolean)
  const normalize = (name) => (name ?? '').replace(/\s+/g, '').toLowerCase()
  const keyword = names.find((name) => normalize(name) === normalize(menuName)) ?? names[0]
  const query = useMenuSearchTrends(keyword ? [keyword] : [])
  const rows = twoWeekTrends(query.data, query.data?.startDate).filter((row) => row.keyword === keyword)
  return <section className="flex flex-col gap-3 rounded-card border border-line bg-white p-4">
    <h3 className="text-label font-bold text-ink">네이버 검색 트렌드 · 최근 2주</h3>
    {!keyword ? <p className="text-caption text-ink-sub">이 추천에 저장된 검색어가 없어요.</p>
      : query.isPending ? <p role="status" className="text-caption text-ink-sub">최근 검색 관심도를 불러오고 있어요…</p>
        : query.error ? <div role="alert" className="text-caption text-danger">{query.error.message}<button type="button" onClick={() => query.refetch()} className="ml-2 min-h-11 font-bold text-woori-deep underline">다시 조회</button></div>
          : <>
            {query.data.mock && <p className="rounded-lg bg-warning-bg p-2 text-caption text-warning">예시 데이터예요. 실제 검색 증가율은 표시하지 않아요.</p>}
            {rows.map((row) => <figure key={row.keyword} className="flex flex-col gap-2">
              <figcaption className="flex flex-wrap items-center justify-between gap-2 text-caption font-bold text-ink"><span>{row.keyword}</span>{row.changeRate !== null && <span className="num text-woori-deep">{row.changeRate >= 0 ? '+' : ''}{row.changeRate.toFixed(1)}%</span>}</figcaption>
              <div role="img" aria-label={`${row.keyword} 날짜별 상대 검색 관심도. ${row.points.map((point) => `${point.date}: ${point.value ?? '자료 없음'}`).join(', ')}`} className="grid h-24 grid-cols-[repeat(14,minmax(0,1fr))] items-end gap-1 border-b border-line">
                {row.points.map((point, index) => <div key={point.date} title={`${point.date} · ${point.value ?? '자료 없음'}`} className={`min-h-px rounded-t-sm ${point.value === null ? 'border-b border-dashed border-ink-mute' : index < 7 ? 'bg-[#BDDDFC]' : 'bg-woori-deep'}`} style={{ height: point.value === null ? '1px' : `${Math.max(point.value, 0.5)}%` }} />)}
              </div>
              <div className="flex justify-between gap-3 text-[11px] text-ink-sub"><span>이전 7일 평균 {row.previous === null ? '확인 불가' : row.previous.toFixed(1)}</span><span>최근 7일 평균 {row.recent === null ? '확인 불가' : row.recent.toFixed(1)}</span></div>
            </figure>)}
            {rows.length === 0 && <p className="text-caption text-ink-sub">표시할 검색 자료가 없어요.</p>}
            <p className="text-[11px] leading-relaxed text-ink-sub">{query.data.startDate} ~ {query.data.endDate} · 현재 조회한 상대 관심도(조회 구간 최댓값=100)이며 검색 횟수가 아니에요. 빈 날짜는 자료 없음이에요. {query.data.fetchedAt && fetchedAtText(query.data.fetchedAt)}</p>
            {!query.data.mock && <a href={NAVER_DATALAB_TREND_URL} target="_blank" rel="noopener noreferrer" className="inline-flex min-h-11 items-center gap-1 self-start text-caption font-bold text-woori-deep underline">네이버 데이터랩<ExternalLink size={13} aria-hidden="true" /><span className="sr-only">(새 탭)</span></a>}
          </>}
  </section>
}
