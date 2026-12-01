/**
 * 백엔드 날씨 예보(WeatherResponse.forecast) → 화면 표시값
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
