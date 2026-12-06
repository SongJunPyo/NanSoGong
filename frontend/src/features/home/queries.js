import { useQueries, useQuery, useQueryClient, useMutation } from '@tanstack/react-query'
import { useStoreSelection } from '@/store/useStoreSelection'
import { useAuthStore } from '@/store/useAuthStore'
import * as api from '@/api/home'
import { getStore } from '@/api/store'
import { inventoryApi } from '@/api/inventory'
import { homeQueryOptions, homeCalendarQueryOptions, homeLocalEventsKey, homeSuggestionsQueryOptions, homeSuggestionTypeQueryOptions, homeShortagesQueryOptions } from './homeQueries'
import { HOME_PREVIEW_CATEGORIES } from './homeAnalysisModel'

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
export const useHomeShortages = () => useQuery(homeShortagesQueryOptions(inventoryApi, useHomeScope()))

export const useHomeSuggestions = (page) => useQuery(homeSuggestionsQueryOptions(api, useHomeScope(), page))

const HOME_SUGGESTION_TYPES = HOME_PREVIEW_CATEGORIES.filter(({ type }) => type !== 'FINANCE').map(({ type }) => type)

export function useHomeSuggestionGroups() {
  const scope = useHomeScope()
  const queries = useQueries({ queries: HOME_SUGGESTION_TYPES.map((type) => homeSuggestionTypeQueryOptions(api, scope, type)) })
  return Object.fromEntries(HOME_SUGGESTION_TYPES.map((type, index) => [type, queries[index]]))
}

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
