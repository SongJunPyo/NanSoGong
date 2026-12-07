import { Link } from 'react-router-dom'
import { ChevronRight, Sparkles } from 'lucide-react'
import { useWeeklyAnalysis } from '../useWeeklyAnalysis'
import { WEEKLY_STATUS } from '../weekly-analysis-queries'

/** 주간 저장 결과만 읽는다. 화면 진입으로 유료 분석을 시작하지 않는다. */
export default function WeeklySalesAnalysisCard() {
  const query = useWeeklyAnalysis()
  const data = query.data
  const result = data?.analysis?.result
  const summary = result?.causes?.[0]?.observed ?? result?.actions?.[0]?.title
  return <div className="rounded-2xl border border-line bg-white px-4 py-3">
    <div className="flex items-center gap-2">
      <Sparkles size={18} className="shrink-0 text-woori-blue" aria-hidden="true" />
      <h3 className="flex-1 text-label font-bold text-ink">주간 AI 매출 분석</h3>
      <Link to="/sales/weekly-analysis" className="inline-flex min-h-8 items-center gap-1 text-caption font-bold text-woori-blue">{result ? '결과 보기' : '상태 보기'}<ChevronRight size={16} aria-hidden="true" /></Link>
    </div>
    <p className="mt-1 text-caption leading-6 text-ink-sub">{query.isPending ? '주간 분석을 조회하고 있어요.' : query.isError ? '주간 분석을 불러오지 못했어요.' : data?.fallbackToPreviousResult ? '이번 주 결과를 기다리는 동안 이전 분석을 보여드려요.' : summary ?? WEEKLY_STATUS[data?.status]}</p>
    {query.isError && <button type="button" onClick={() => query.refetch()} className="min-h-8 text-caption font-bold text-woori-blue">다시 조회</button>}
  </div>
}
