import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { createServer } from 'vite'
import react from '@vitejs/plugin-react'
import { todayDateKey } from '../../utils/format.js'

let server, Analysis, Forecast, api, authInitial, storeInitial, previousAuth, previousStore
const scope = { memberId: 996, sessionEpoch: 2, storeId: 995 }
const today = todayDateKey()
const dateAt = (index) => {
  const date = new Date(`${today}T00:00:00Z`)
  date.setUTCDate(date.getUTCDate() + index)
  return date.toISOString().slice(0, 10)
}
const response = () => ({ storeId: scope.storeId, mock: false, from: today, to: dateAt(6), status: 'COMPLETE', notices: [], days: Array.from({ length: 7 }, (_, index) => ({
  date: dateAt(index), status: 'AVAILABLE', source: index < 3 ? 'KMA_SHORT_TERM' : 'KMA_MID_TERM', regionName: index < 3 ? null : '강원 영동',
  forecast: { forecastAt: `${dateAt(index)}T12:00:00+09:00`, temperatureC: index < 3 ? -3 + index : null, sky: 'CLOUDY', precipitationType: index === 0 ? 'SNOW' : 'RAIN', precipitationProbability: 70 },
})) })
const client = () => new QueryClient({ defaultOptions: { queries: { retry: false, retryOnMount: false, gcTime: Infinity } } })
const render = (Component, cache) => renderToStaticMarkup(createElement(QueryClientProvider, { client: cache }, createElement(MemoryRouter, null, createElement(Component))))
const weeklyQuery = (cache) => cache.getQueryCache().getAll().find((query) => query.queryKey[0] === 'weather' && query.queryKey[1] === 'weekly')

before(async () => {
  const root = fileURLToPath(new URL('../../../', import.meta.url))
  server = await createServer({ configFile: false, root, plugins: [react()], resolve: { alias: { '@': `${root}/src` } }, server: { middlewareMode: true, hmr: false, ws: false }, appType: 'custom' })
  ;({ default: Analysis } = await server.ssrLoadModule('/src/features/weather/components/WeatherAnalysis.jsx'))
  ;({ default: Forecast } = await server.ssrLoadModule('/src/features/weather/components/WeeklyForecast.jsx'))
  api = await server.ssrLoadModule('/src/api/weather.js')
  const { useAuthStore } = await server.ssrLoadModule('/src/store/useAuthStore.js')
  const { useStoreSelection } = await server.ssrLoadModule('/src/store/useStoreSelection.js')
  authInitial = useAuthStore.getInitialState(); storeInitial = useStoreSelection.getInitialState()
  previousAuth = { user: authInitial.user, sessionEpoch: authInitial.sessionEpoch }; previousStore = storeInitial.storeId
  Object.assign(authInitial, { user: { memberId: scope.memberId }, sessionEpoch: scope.sessionEpoch }); storeInitial.storeId = scope.storeId
})
after(async () => {
  Object.assign(authInitial, previousAuth); storeInitial.storeId = previousStore
  await server?.close()
})

test('AI 날씨 팝업 조회 → 기존 weekly API 응답 → 실제 7일 표시, 재조회 실패 → 재시도 흐름', async () => {
  const cache = client()
  const previousFetch = globalThis.fetch
  const requests = []
  let fail = false
  globalThis.fetch = async (url) => {
    requests.push(url)
    return Response.json(fail ? { message: '기상청 예보 조회를 잠시 후 다시 시도해 주세요.' } : response(), { status: fail ? 503 : 200 })
  }
  try {
    const loading = render(Analysis, cache)
    assert.match(loading, /7일 날씨 예보를 불러오고 있어요/)
    const queryKey = weeklyQuery(cache).queryKey
    assert.deepEqual(queryKey, ['weather', 'weekly', scope.storeId, scope.memberId, scope.sessionEpoch, today])
    const fetch = () => cache.fetchQuery({ queryKey, queryFn: ({ signal }) => api.getStoreWeeklyWeather(scope.storeId, { signal }), retry: false, staleTime: 0 })
    await fetch()
    const html = render(Analysis, cache)
    assert.equal(requests.length, 1)
    assert.ok(requests[0].endsWith(`/stores/${scope.storeId}/weather/weekly`))
    assert.equal((html.match(/<li aria-label=/g) ?? []).length, 7)
    assert.match(html, /-3°/)
    assert.match(html, /lucide-cloud-snow/)
    assert.match(html, /강원 영동 · 오후 예보/)
    assert.match(html, /기온 미제공/)
    assert.match(html, /날씨별 수요·운영 제안은 시연 예시예요/)
    assert.doesNotMatch(html, /주간 예보 · 날씨별 주문은 시연 값/)
    fail = true
    await assert.rejects(fetch(), /기상청 예보 조회를 잠시 후 다시 시도해 주세요/)
    const failed = render(Forecast, cache)
    assert.match(failed, /role="alert"/)
    assert.match(failed, /날씨 다시 조회/)
    assert.doesNotMatch(failed, /-3°|lucide-cloud-snow/)
    fail = false
    await fetch()
    assert.match(render(Forecast, cache), /-3°/)
  } finally { globalThis.fetch = previousFetch; cache.clear() }
})

test('부분 예보·시연 모드·매장 전환에서 없는 날씨나 다른 매장 예보를 채우지 않는다', () => {
  const cache = client()
  try {
    render(Forecast, cache)
    const key = weeklyQuery(cache).queryKey
    const data = response()
    data.status = 'PARTIAL'
    data.days[1] = { date: dateAt(1), status: 'UNAVAILABLE' }
    cache.setQueryData(key, data)
    const partial = render(Forecast, cache)
    assert.match(partial, /일부 날짜의 예보를 아직 받지 못했어요/)
    assert.match(partial, new RegExp(`${dateAt(1)} 날씨 예보 미확보`))
    cache.setQueryData(key, { ...data, mock: true })
    const mock = render(Forecast, cache)
    assert.match(mock, /날씨 API가 시연 모드예요/)
    assert.doesNotMatch(mock, /-3°|lucide-cloud-snow/)
    cache.setQueryData(key, response())
    storeInitial.storeId = 994
    const switched = render(Forecast, cache)
    assert.match(switched, /7일 날씨 예보를 불러오고 있어요/)
    assert.doesNotMatch(switched, /-3°|lucide-cloud-snow/)
  } finally { storeInitial.storeId = scope.storeId; cache.clear() }
})
