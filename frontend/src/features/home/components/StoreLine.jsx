import { useHomeStore } from '@/features/home/queries'
import { homeOpenState } from '@/features/home/homeModel'
import { useAuthStore } from '@/store/useAuthStore'

/** 인사와 영업 상태는 실제 회원·매장 시간표를 사용한다. */
export default function StoreLine() {
  const query = useHomeStore()
  const name = useAuthStore((s) => s.user?.name)
  const state = homeOpenState(query.isError ? null : query.data)
  return <div className="flex min-w-0 flex-wrap items-center gap-x-2.5 gap-y-1.5">
    <p className="min-w-0 break-words text-[20px] font-bold text-ink lg:text-[24px]">{name ? `${name} 사장님, 안녕하세요` : '사장님, 안녕하세요'}</p>
    <span className={`rounded-full px-3 py-1 text-label font-bold ${state.open ? 'bg-success-bg text-success' : 'bg-surface-muted text-ink-sub'}`}>{query.isError ? '영업시간 확인 불가' : state.label}</span>
    {state.hours && <span className="text-label text-ink-sub">{state.hours}</span>}
    {query.isError && <p role="alert" className="w-full text-caption text-danger">{query.error.message} <button type="button" onClick={() => query.refetch()} className="min-h-11 px-2 underline">다시 시도</button></p>}
  </div>
}
