import { useEffect, useState } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { ArrowDown } from 'lucide-react'
import { Spinner } from '@/components/ui/loading'
import { toast } from '@/components/ui/toast'

const TRIGGER = 64
const MAX_PULL = 88

function hasNestedScroll(target, screen) {
  for (let node = target; node && node !== screen; node = node.parentElement) {
    if (node.scrollHeight > node.clientHeight + 1 && /auto|scroll/.test(getComputedStyle(node).overflowY)) return true
  }
  return false
}

/** 본문 맨 위의 세로 당김만 처리한다. 현재 활성 조회만 갱신하며 입력·AI 시작·승인은 실행하지 않는다. */
export default function ScreenPullToRefresh({ scrollRef, enabled }) {
  const client = useQueryClient()
  const [view, setView] = useState({ pull: 0, refreshing: false })

  useEffect(() => {
    const screen = scrollRef.current
    if (!enabled || !screen) return
    let alive = true
    let start = null
    let pull = 0
    let running = false

    const cancel = () => {
      start = null
      pull = 0
      if (!running) setView({ pull: 0, refreshing: false })
    }
    const begin = (event) => {
      start = null
      if (running || screen.scrollTop > 0 || event.touches.length !== 1) return
      const target = event.target
      if (!(target instanceof Element) || target.closest('form, input, textarea, select, [contenteditable="true"], [role="slider"], [data-no-pull-refresh]') || hasNestedScroll(target, screen)) return
      const touch = event.touches[0]
      start = { x: touch.clientX, y: touch.clientY, id: touch.identifier }
    }
    const move = (event) => {
      if (!start || running) return
      if (event.touches.length !== 1 || screen.scrollTop > 0) { cancel(); return }
      const touch = event.touches[0]
      if (touch.identifier !== start.id) { cancel(); return }
      const dx = touch.clientX - start.x
      const dy = touch.clientY - start.y
      if (dy < -8 || (Math.abs(dx) > 8 && Math.abs(dx) > Math.abs(dy))) { cancel(); return }
      if (dy <= 8) {
        pull = 0
        setView({ pull: 0, refreshing: false })
        return
      }
      if (event.cancelable) event.preventDefault()
      pull = Math.min(MAX_PULL, dy * 0.5)
      setView({ pull, refreshing: false })
    }
    const finish = async () => {
      if (!start || running) return
      start = null
      if (pull < TRIGGER) { cancel(); return }
      if (!navigator.onLine) {
        cancel()
        toast('인터넷 연결을 확인한 뒤 다시 당겨 주세요.', { tone: 'error' })
        return
      }
      running = true
      setView({ pull: 48, refreshing: true })
      try {
        // 진행 중인 조회는 재사용하고, 한 조회가 실패해도 나머지가 끝날 때까지 기다린다.
        const queries = client.getQueryCache().findAll({ type: 'active' })
        const results = await Promise.allSettled(queries.map((query) => client.refetchQueries(
          { queryKey: query.queryKey, exact: true, type: 'active' },
          { cancelRefetch: false, throwOnError: true },
        )))
        const failed = results.find((result) => result.status === 'rejected')
        if (alive && failed) toast(failed.reason?.message || '새로 불러오지 못했어요. 다시 당겨 주세요.', { tone: 'error' })
      } finally {
        running = false
        pull = 0
        if (alive) setView({ pull: 0, refreshing: false })
      }
    }

    screen.addEventListener('touchstart', begin, { passive: true })
    screen.addEventListener('touchmove', move, { passive: false })
    screen.addEventListener('touchend', finish)
    screen.addEventListener('touchcancel', cancel)
    return () => {
      alive = false
      screen.removeEventListener('touchstart', begin)
      screen.removeEventListener('touchmove', move)
      screen.removeEventListener('touchend', finish)
      screen.removeEventListener('touchcancel', cancel)
    }
  }, [client, enabled, scrollRef])

  if (!enabled || view.pull === 0) return null
  return <div className="pointer-events-none absolute inset-x-0 top-2 z-20 flex justify-center" style={{ transform: `translateY(${Math.min(view.pull, 48) - 48}px)` }}>
    <span className="grid size-9 place-items-center rounded-full border border-line bg-white shadow-sm">
      {view.refreshing ? <Spinner size={18} label="화면을 새로 불러오고 있어요" /> : <>
        <ArrowDown size={18} aria-hidden="true" className={`text-woori-blue transition-transform motion-reduce:transition-none ${view.pull >= TRIGGER ? 'rotate-180' : ''}`} />
        <span role="status" className="sr-only">{view.pull >= TRIGGER ? '놓으면 새로고침해요' : '당겨서 새로고침'}</span>
      </>}
    </span>
  </div>
}
