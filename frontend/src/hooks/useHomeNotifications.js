import { useMemo, useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { notificationApi } from '@/api/notification'
import { useWeeklyAnalysis } from '@/features/sales/useWeeklyAnalysis'
import { toast } from '@/components/ui/toast'
import { useStockSummaries } from '@/features/inventory/queries'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { isSetSuggestion } from '@/utils/suggestion'
import {
  isWeeklyCount, loadNotificationState, notificationStateKey, pruneNotificationState, saveNotificationState, toNotification,
} from '@/utils/notifications'

// 알림 목록은 1분마다 다시 읽는다 (재고 부족 알림은 서버가 10분마다, 주간 정비 알림은 월요일 09:00 에 만든다)
const REFRESH_MS = 60_000

function browserStorage() {
  try {
    return window.localStorage
  } catch {
    return null
  }
}

/**
 * 헤더 알림: 결정 전 운영 제안 · 알림을 서버에서 읽고, 읽음 · 지움은 이 브라우저에 회원 · 매장별로 남긴다.
 * 주간 정비 알림이 있으면 재고 현황을 함께 읽어 몇 개를 셌는지 보여 준다 (재고 화면과 같은 캐시라 실사를 등록하면 바로 바뀐다).
 */
export function useHomeNotifications() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  const ready = Boolean(memberId && storeId)
  const query = useQuery({
    queryKey: ['notifications', memberId, epoch, storeId],
    queryFn: ({ signal }) => notificationApi.getAllOpenSuggestions(storeId, { signal }),
    enabled: ready,
    refetchInterval: REFRESH_MS,
  })
  const suggestions = useMemo(() => (query.data?.content ?? []).filter((suggestion) => !isSetSuggestion(suggestion)), [query.data])
  const weekly = useWeeklyAnalysis()
  const weeklyNotification = weekly.isSuccess ? weekly.data?.notification : null
  const hasWeekly = suggestions.some(isWeeklyCount)
  const stocks = useStockSummaries({ enabled: hasWeekly })

  // 읽음 · 지움: 회원 · 매장이 바뀌면 그 저장 값을 다시 읽는다
  const key = ready ? notificationStateKey(memberId, storeId) : null
  const [saved, setSaved] = useState(() => ({ key, ...loadNotificationState(browserStorage(), key) }))
  const state = saved.key === key ? saved : { key, ...loadNotificationState(browserStorage(), key) }
  // 바꿀 때 지금 목록에 없는 번호(닫힌 · 새 버전으로 바뀐 알림)는 버린다 (저장 값이 계속 쌓이지 않게).
  // 목록을 끝까지 읽었을 때만 (최대 쪽 수에서 멈췄으면 뒤쪽 알림의 읽음 · 지움을 지우지 않게)
  // 되돌리기는 토스트가 늦게 부르므로 그때의 목록을 모른다 → 버리지 않는다
  const currentIds = query.isSuccess && query.data.complete && weekly.isSuccess
    ? [...suggestions.map((s) => s.suggestionId), ...(weeklyNotification ? [weeklyNotification.id] : [])] : null
  const update = (change, { prune = true } = {}) => setSaved((prev) => {
    const base = prev.key === key ? prev : { key, ...loadNotificationState(browserStorage(), key) }
    const next = pruneNotificationState(change(base), prune ? currentIds : null)
    if (key) saveNotificationState(browserStorage(), key, { read: next.read, hidden: next.hidden })
    return { key, read: next.read, hidden: next.hidden }
  })

  const notifications = suggestions
    .filter((s) => !state.hidden.includes(s.suggestionId))
    .map((s) => toNotification(s, { readIds: state.read, stocks: stocks.isSuccess ? (stocks.data?.content ?? []) : null, stocksError: stocks.isError }))
  if (weeklyNotification && !state.hidden.includes(weeklyNotification.id)) notifications.push({
    ...weeklyNotification, severity: 'normal', read: state.read.includes(weeklyNotification.id),
  })
  const unreadCount = notifications.filter((notification) => !notification.read).length

  const markRead = (ids) => update((current) => ({ ...current, read: [...new Set([...current.read, ...ids])] }))
  const hide = (ids) => {
    if (!ids.length) return
    update((current) => ({ ...current, hidden: [...new Set([...current.hidden, ...ids])] }))
    toast(ids.length > 1 ? `알림 ${ids.length}개를 지웠어요` : '알림을 지웠어요', {
      undo: () => update((current) => ({ ...current, hidden: current.hidden.filter((id) => !ids.includes(id)) }), { prune: false }),
    })
  }

  return {
    notifications,
    unreadCount,
    isPending: ready && (query.isPending || weekly.isPending),
    isSaving: false,
    error: query.error ?? weekly.error,
    markRead: (id) => markRead([id]),
    markAllRead: () => markRead(notifications.filter((item) => !item.read).map((item) => item.id)),
    remove: (id) => hide([id]),
    removeRead: () => hide(notifications.filter((item) => item.read).map((item) => item.id)),
  }
}
