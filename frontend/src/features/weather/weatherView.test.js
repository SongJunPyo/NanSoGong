import test from 'node:test'
import assert from 'node:assert/strict'
import { weatherNow, weatherSummary, weatherView } from './weatherView.js'

const f = (over) => ({ forecastAt: '2026-11-30T15:00:00+09:00', temperatureC: 7.6, sky: 'CLEAR', precipitationType: 'NONE', precipitationProbability: 10, ...over })

test('맑은 하늘 · 기온 반올림 · 예보 시각', () => {
  assert.deepEqual(weatherView(f()), { kind: 'sun', label: '맑음', temp: '8°', rain: 10, at: '15시' })
})

test('비 · 눈이 오면 하늘보다 강수 형태를 먼저 보여 준다', () => {
  assert.equal(weatherView(f({ precipitationType: 'RAIN' })).label, '비')
  assert.equal(weatherView(f({ precipitationType: 'SHOWERS' })).kind, 'rain')
  assert.equal(weatherView(f({ precipitationType: 'SNOW' })).kind, 'snow')
  assert.equal(weatherView(f({ precipitationType: 'RAIN_AND_SNOW' })).label, '비/눈')
  assert.equal(weatherView(f({ sky: 'CLOUDY' })).label, '흐림')
  assert.equal(weatherView(f({ sky: 'PARTLY_CLOUDY' })).label, '구름 많음')
})

test('영하 · 값 없음', () => {
  assert.equal(weatherView(f({ temperatureC: -2.4 })).temp, '-2°')
  assert.equal(weatherView(f({ temperatureC: null })).temp, '—')
  assert.equal(weatherView(null), null)
})

test('다시 불러오기 실패면 예전 값을 보여 주지 않는다', () => {
  assert.equal(weatherNow({ mock: false, forecast: f() }, { failed: true }), null)
  assert.equal(weatherNow({ mock: false, forecast: f() }).source, '기상청')
})

test('목업 응답(mock=true)은 시연 날씨로 구분한다', () => {
  const w = weatherNow({ mock: true, forecast: f() })
  assert.equal(w.mock, true)
  assert.equal(weatherSummary(w), '시연 날씨 · 지금 맑음 8° · 강수확률 10%')
})
