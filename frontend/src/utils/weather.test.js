import test from 'node:test'
import assert from 'node:assert/strict'
import { weatherLocality, weatherNow, weatherSummary, weatherView, weeklyWeatherDays } from './weather.js'

test('주소에 있는 동만 표시하고 도로명·동호수·모호한 동은 추측하지 않는다', () => {
  assert.equal(weatherLocality('서울특별시 강남구 테헤란로 1 (역삼동)'), '역삼동')
  assert.equal(weatherLocality('서울특별시 강남구 역삼1동 123-45'), '역삼1동')
  assert.equal(weatherLocality('서울특별시 강남구 테헤란로 1 101동 201호'), null)
  assert.equal(weatherLocality('서울특별시 강동구 강동대로 1'), null)
  assert.equal(weatherLocality('역삼동, 삼성동'), null)
  assert.equal(weatherLocality(null), null)
})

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

test('주간 예보는 연말에도 오늘부터 7일을 정렬하고 미확보·중기 기온 누락을 보존한다', () => {
  const response = { mock: false, from: '2026-12-30', days: [
    { date: '2027-01-01', status: 'AVAILABLE', source: 'KMA_MID_TERM', regionName: '강원 영동', forecast: f({ temperatureC: null, precipitationType: 'SNOW' }) },
    { date: '2026-12-30', status: 'AVAILABLE', source: 'KMA_SHORT_TERM', forecast: f({ temperatureC: 0 }) },
    { date: '2026-12-31', status: 'UNAVAILABLE', forecast: f(), message: '해당 날짜의 예보가 없어요' },
  ] }
  const days = weeklyWeatherDays(response, response.from)
  assert.deepEqual(days.map((day) => day.date), ['2026-12-30', '2026-12-31', '2027-01-01', '2027-01-02', '2027-01-03', '2027-01-04', '2027-01-05'])
  assert.deepEqual(days.map((day) => day.weekday), ['오늘', '목', '금', '토', '일', '월', '화'])
  assert.equal(days[0].forecast.temp, '0°')
  assert.equal(days[1].forecast, null)
  assert.equal(days[1].description, '해당 날짜의 예보가 없어요')
  assert.equal(days[2].forecast.kind, 'snow')
  assert.equal(days[2].forecast.temp, '—')
  assert.match(days[2].description, /강원 영동 · 오후 예보.*기온 미제공/)
  assert.doesNotMatch(days[2].description, /15시|12시/)
})

test('실패·시연 모드·이전 날짜 캐시는 7일 실제 예보로 재사용하지 않는다', () => {
  const response = { mock: false, from: '2026-12-05', days: [{ date: '2026-12-05', status: 'AVAILABLE', forecast: f() }] }
  for (const days of [weeklyWeatherDays(response, response.from, { failed: true }), weeklyWeatherDays({ ...response, mock: true }, response.from), weeklyWeatherDays(response, '2026-12-06'), weeklyWeatherDays(null, response.from)]) {
    assert.equal(days.length, 7)
    assert.ok(days.every((day) => day.forecast === null))
  }
})
