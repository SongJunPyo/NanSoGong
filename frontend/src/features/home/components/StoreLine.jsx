import { useHomeStore } from '@/features/home/queries'
import { homeOpenState } from '@/features/home/homeModel'
import { useAuthStore } from '@/store/useAuthStore'
import { useProfileAvatar } from '@/hooks/useProfileAvatar'

/** 인사와 영업 상태는 실제 회원·매장 시간표를 사용한다. */
export default function StoreLine() {
  const query = useHomeStore()
  const name = useAuthStore((s) => s.user?.name)
  const memberId = useAuthStore((s) => s.user?.memberId)
  const { avatar } = useProfileAvatar(memberId)
  const state = homeOpenState(query.isError ? null : query.data)
  return <div className="flex min-w-0 items-start gap-3">
    <img src={avatar.src} alt={`${avatar.label} 프로필`} width={44} height={44} draggable={false} className="size-11 shrink-0 rounded-full object-cover" />
    <div className="min-w-0 flex-1 space-y-1">
      <p className="break-words text-h2 font-bold leading-snug tracking-tight text-ink">{name ? `${name} 사장님, 안녕하세요` : '사장님, 안녕하세요'}</p>
      <div className="flex flex-wrap items-center gap-x-2 gap-y-1">
        <span className={`rounded-full px-2 py-0.5 text-caption font-semibold ${state.open ? 'bg-success-bg text-success' : 'bg-surface-muted text-ink-sub'}`}>{query.isError ? '영업시간 확인 불가' : state.label}</span>
        {state.hours && <span className="text-caption text-ink-sub">{state.hours}</span>}
      </div>
      {query.isError && <p role="alert" className="text-caption text-danger">{query.error.message} <button type="button" onClick={() => query.refetch()} className="min-h-11 px-2 underline">다시 시도</button></p>}
    </div>
  </div>
}
