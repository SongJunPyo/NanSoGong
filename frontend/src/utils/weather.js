/** 주소에 명시된 동만 표시한다. 도로명·좌표에서 행정동을 추측하거나 동·호수를 동 이름으로 쓰지 않는다. */
export function weatherLocality(address) {
  if (typeof address !== 'string') return null
  const matches = [...address.matchAll(/(?:^|[\s(,])([가-힣][가-힣\d·]*동)(?=[\s),]|$)/g)]
  const names = [...new Set(matches.map((match) => match[1]))]
  return names.length === 1 ? names[0] : null
}

/**
 * 공통 날씨 예보 표시: WeatherResponse.forecast → 화면 표시값
 *   하늘(sky): CLEAR 맑음 · PARTLY_CLOUDY 구름 많음 · CLOUDY 흐림
 *   강수 형태(precipitationType): NONE 없음 · RAIN 비 · RAIN_AND_SNOW 비/눈 · SNOW 눈 · SHOWERS 소나기 — 비 · 눈이 오면 하늘보다 먼저 쓴다
 * @returns { kind: 'sun' | 'cloud' | 'rain' | 'snow', label, temp: '8°', rain: 강수확률(%), at: 'HH시' } 또는 null
 */
export function weatherView(forecast) {
  if (!forecast) return null
  const pty = forecast.precipitationType
  const sky = forecast.sky
  let kind = 'cloud'
  let label = '흐림'
  if (pty === 'RAIN' || pty === 'SHOWERS') { kind = 'rain'; label = pty === 'SHOWERS' ? '소나기' : '비' }
  else if (pty === 'SNOW') { kind = 'snow'; label = '눈' }
  else if (pty === 'RAIN_AND_SNOW') { kind = 'snow'; label = '비/눈' }
  else if (sky === 'CLEAR') { kind = 'sun'; label = '맑음' }
  else if (sky === 'PARTLY_CLOUDY') { kind = 'cloud'; label = '구름 많음' }
  const t = forecast.temperatureC === null || forecast.temperatureC === undefined ? NaN : Number(forecast.temperatureC)
  const hour = forecast.forecastAt ? Number(String(forecast.forecastAt).slice(11, 13)) : null
  return {
    kind,
    label,
    temp: Number.isFinite(t) ? `${Math.round(t)}°` : '—',
    rain: Number.isFinite(forecast.precipitationProbability) ? forecast.precipitationProbability : null,
    at: Number.isFinite(hour) ? `${hour}시` : null,
  }
}

/**
 * 화면에 '지금 날씨'로 보여 줄 값 — weatherView + 출처
 *   failed: 다시 불러오기에 실패했으면 예전 값이 남아 있어도 보여 주지 않는다 (지난 예보를 지금 날씨로 오해하지 않게)
 *   응답의 mock=true(개발용 목업 · 고정값)는 source '시연 날씨'로 표시한다. 실제 기상청 값과 구분한다
 */
export function weatherNow(response, { failed = false } = {}) {
  if (failed) return null
  const w = weatherView(response?.forecast)
  if (!w) return null
  const mock = response.mock === true
  return { ...w, mock, source: mock ? '시연 날씨' : '기상청' }
}

/** '기상청 · 지금 비 8° · 강수확률 70%' — 분석 단계 · 근거 문구 */
export const weatherSummary = (w) => `${w.source} · 지금 ${w.label} ${w.temp}${w.rain !== null ? ` · 강수확률 ${w.rain}%` : ''}`

/** 한국 오늘부터 7일. 실패·시연·이전 날짜의 응답으로 실제 예보를 만들지 않는다. */
export function weeklyWeatherDays(response, today, { failed = false } = {}) {
  const valid = !failed && response?.mock === false && response.from === today
  const forecasts = new Map(valid ? (response.days ?? []).map((day) => [day.date, day]) : [])
  return Array.from({ length: 7 }, (_, index) => {
    const day = new Date(`${today}T00:00:00Z`)
    day.setUTCDate(day.getUTCDate() + index)
    const date = day.toISOString().slice(0, 10)
    const entry = forecasts.get(date)
    const forecast = entry?.status === 'AVAILABLE' ? weatherView(entry.forecast) : null
    const midterm = entry?.source === 'KMA_MID_TERM'
    const period = midterm ? `${entry.regionName || '광역 구역'} · 오후 예보` : `${forecast?.at ?? ''} 예보`.trim()
    const description = forecast
      ? `기상청 ${period} · ${forecast.label} · ${forecast.temp === '—' ? '기온 미제공' : forecast.temp}${forecast.rain !== null ? ` · 강수확률 ${forecast.rain}%` : ''}`
      : entry?.message || '날씨 예보 미확보'
    return { date, weekday: index === 0 ? '오늘' : ['일', '월', '화', '수', '목', '금', '토'][day.getUTCDay()], forecast, midterm, description }
  })
}
