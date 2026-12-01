import { useQuery } from '@tanstack/react-query'
import { useStoreSelection } from '@/store/useStoreSelection'
import { useAuthStore } from '@/store/useAuthStore'
import * as api from '@/api/home'
import { getStore } from '@/api/store'
import { homeQueryOptions } from './homeQueries'

export function useHomeScope() {
  const memberId = useAuthStore((s) => s.user?.memberId)
  const sessionEpoch = useAuthStore((s) => s.sessionEpoch)
  const storeId = useStoreSelection((s) => s.storeId)
  return { memberId, sessionEpoch, storeId }
}

export const useHome = () => useQuery(homeQueryOptions(api, useHomeScope(), 'overview'))
export const useHomeBriefing = (params) => useQuery(homeQueryOptions(api, useHomeScope(), 'briefing', params))
export const useHomeCalendar = (params) => useQuery(homeQueryOptions(api, useHomeScope(), 'calendar', params))
export const useHomeStore = () => useQuery(homeQueryOptions({ getStore }, useHomeScope(), 'store'))
