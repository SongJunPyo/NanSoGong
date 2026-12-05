import { Link } from 'react-router-dom'
import { ChevronRight } from 'lucide-react'
import { homePreviewTasks, suggestionLink } from '@/features/home/homeAnalysisModel'

/** 별도 분석 요청 없이 서버에 저장된 운영 제안만 한 줄씩 표시한다. */
export default function HomeAiPreview({ suggestions, pending, error, onRetry }) {
  const tasks = homePreviewTasks(suggestions)
  return <>
    {tasks.length > 0 && <ul aria-label="먼저 처리할 일" className="flex min-w-0 flex-col gap-2">{tasks.map((task) => <li key={task.suggestionId} className="min-w-0">
      <Link to={suggestionLink(task.type, task.suggestionId) ?? '/suggestions'} title={task.title} className="flex min-h-12 min-w-0 items-center gap-2 rounded-input border border-line px-3 py-2 text-label hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue">
        <span aria-hidden="true" className={`size-1.5 shrink-0 rounded-full ${task.urgency === 'URGENT' ? 'bg-danger' : 'bg-woori-blue'}`} />
        {task.urgency === 'URGENT' && <span className="sr-only">긴급: </span>}
        <span className="min-w-0 flex-1 truncate font-medium text-ink">{task.title}</span>
        <ChevronRight size={16} aria-hidden="true" className="shrink-0 text-woori-deep" />
      </Link>
    </li>)}</ul>}
    {error && <p role="alert" className="text-caption text-danger">{error}<button type="button" onClick={onRetry} className="ml-2 min-h-11 font-bold underline">제안 다시 조회</button></p>}
    {!tasks.length && pending && <p role="status" className="text-label text-ink-sub">운영 제안을 불러오고 있습니다.</p>}
    {!tasks.length && !pending && !error && <p className="text-label text-ink-sub">아직 등록된 운영 제안이 없습니다.</p>}
  </>
}
