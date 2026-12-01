import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useStoreSelection } from '@/store/useStoreSelection'
import { useAuthStore } from '@/store/useAuthStore'
import * as api from '@/api/home'
import { getStore } from '@/api/store'
import { getSalesSummary } from '@/api/sales'
import { homeQueryOptions, homeCalendarQueryOptions, homeLocalEventsKey, homeSalesPreviewQueryOptions, homeInventoryPreviewQueryOptions } from './homeQueries'

export function useHomeScope() {
  const memberId = useAuthStore((s) => s.user?.memberId)
  const sessionEpoch = useAuthStore((s) => s.sessionEpoch)
  const storeId = useStoreSelection((s) => s.storeId)
  return { memberId, sessionEpoch, storeId }
}

export const useHome = () => useQuery(homeQueryOptions(api, useHomeScope(), 'overview'))
export const useHomeBriefing = (params) => useQuery(homeQueryOptions(api, useHomeScope(), 'briefing', params))
export const useHomeCalendar = (params) => useQuery(homeCalendarQueryOptions(api, useHomeScope(), params))
export const useHomeStore = () => useQuery(homeQueryOptions({ getStore }, useHomeScope(), 'store'))

export function useLocalHomeEvents() {
  const scope = useHomeScope()
  return useQuery({ queryKey: homeLocalEventsKey(scope), queryFn: () => api.getLocalHomeEvents(scope), enabled: Boolean(scope.memberId && scope.storeId) })
}

export function useAddHomeEvent() {
  const scope = useHomeScope()
  const client = useQueryClient()
  return useMutation({
    mutationFn: async (input) => ({ scope, event: await api.addLocalHomeEvent(scope, input) }),
    onSuccess: ({ scope: savedScope }) => client.invalidateQueries({ queryKey: homeLocalEventsKey(savedScope), exact: true }),
  })
}

export const useHomeSalesPreview = (date, today) => useQuery(homeSalesPreviewQueryOptions({ getSalesSummary }, useHomeScope(), date, today))

export const useHomeInventoryPreview = (date, today, page) => useQuery(homeInventoryPreviewQueryOptions(api, useHomeScope(), date, today, page))
