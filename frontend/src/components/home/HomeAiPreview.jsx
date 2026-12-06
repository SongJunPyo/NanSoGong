import { Link } from 'react-router-dom'
import { ChevronRight } from 'lucide-react'
import { homePreviewTasks, statusText } from '@/features/home/homeAnalysisModel'
import { parkingNotice } from '@/features/finance/fundsPlanModel'
import SuggestionUrgencyBadge from './SuggestionUrgencyBadge'

/** 유형별 제안 세 줄과 실제 자금 자료의 확인 안내 한 줄을 고정한다. */
export default function HomeAiPreview({ queries, finance, shortages }) {
  const tasks = homePreviewTasks({ content: Object.values(queries).flatMap((query) => query.data?.content ?? []) }, shortages.isError ? null : shortages.data)
  const stockUnavailable = shortages.isPending || shortages.isError
  const queryForTask = (task) => task.type === 'FINANCE' ? finance
    : task.type === 'PURCHASE' && (task.isShortage || stockUnavailable) ? shortages : queries[task.type]
  const errors = tasks.map((task) => ({ task, query: queryForTask(task) })).filter(({ query }) => query.isError)
  return <>
    <ul aria-label="발주·메뉴·쿠폰·금융 운영 제안" className="flex min-w-0 flex-col gap-2">{tasks.map((task) => {
      const query = queryForTask(task)
      const checkingStock = task.type === 'PURCHASE' && stockUnavailable
      const hasSuggestion = !checkingStock && Boolean(task.suggestionId)
      const pending = !hasSuggestion && query.isPending
      const title = checkingStock ? (pending ? '부족 재고 확인 중' : '부족 재고 확인 필요')
        : task.type === 'FINANCE' ? financeTitle(finance)
        : task.title || (pending ? '제안 불러오는 중' : query.isError || query.data?.last === false ? '제안을 확인해 주세요' : '등록된 제안 없음')
      const badge = pending ? '조회 중' : query.isError ? '확인 필요' : task.type === 'FINANCE' ? '안내' : query.data?.last === false ? '확인' : '제안 없음'
      return <li key={task.type} className="min-w-0">
        <Link to={checkingStock ? '/inventory?status=SHORTAGE' : task.to} title={title} className="flex min-h-12 min-w-0 items-center gap-2 rounded-input bg-surface-muted px-3 py-3 text-caption hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue">
          <SuggestionUrgencyBadge urgency={task.isShortage || hasSuggestion ? task.urgency : undefined} label={hasSuggestion ? undefined : badge} />
          <span className="shrink-0 font-bold text-woori-deep">{task.label}</span>
          <span className="min-w-0 flex-1 truncate font-medium text-ink">{title}</span>
          {hasSuggestion && task.suggestionStatus && <span className="sr-only">{statusText(task.suggestionStatus)}</span>}
          <ChevronRight size={16} aria-hidden="true" className="shrink-0 text-woori-deep" />
        </Link>
      </li>
    })}</ul>
    {errors.map(({ task, query }) => <p key={task.type} role="alert" className="text-caption text-danger">{task.label}: {query.error.message}<button type="button" onClick={() => query.refetch()} className="ml-2 min-h-11 font-bold underline">다시 조회</button></p>)}
  </>
}

function financeTitle(query) {
  if (query.isPending) return '자금 자료 불러오는 중'
  if (query.isError || !query.data) return '자금 현황 확인'
  const data = query.data
  if (data.settlements.overdueCount > 0) return `${data.settlements.overdueCount}건, 입금 확인해 주세요`
  if (data.includedAccounts === 0) return '자금 조회에 사용할 계좌 선택'
  return parkingNotice(data)
}
