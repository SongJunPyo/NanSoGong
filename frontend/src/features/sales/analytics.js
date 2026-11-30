/** 판매일은 서버의 한국 영업일(YYYY-MM-DD)을 그대로 비교한다. */
export const formatSalesDate = (date, year = false) => {
  const [y, m, d] = date.split('-').map(Number)
  return `${year ? `${y}.` : ''}${m}.${d}`
}

export const salesDateRangeLabel = ({ from, to }) => `${formatSalesDate(from)} – ${formatSalesDate(to)}`

export function previousMonth(date) {
  const [year, month, day] = date.split('-').map(Number)
  const last = new Date(Date.UTC(year, month - 1, 0)).getUTCDate()
  const shifted = new Date(Date.UTC(year, month - 2, Math.min(day, last)))
  return shifted.toISOString().slice(0, 10)
}

export function aggregateSales(records, range) {
  const days = records.filter((record) => record.date >= range.from && record.date <= range.to).toSorted((a, b) => a.date.localeCompare(b.date))
  const amount = days.reduce((total, record) => total + record.amount, 0)
  const orders = days.reduce((total, record) => total + record.orders, 0)
  const hours = Array.from({ length: 14 }, (_, index) => {
    const hour = index + 8
    const entries = days.flatMap((day) => day.hours.filter((entry) => entry.hour === hour))
    return {
      hour,
      // 미수신일은 0원으로 채우지 않고 실제 자료가 있는 날짜만 평균의 분모로 쓴다.
      amount: entries.length ? Math.round(entries.reduce((sum, entry) => sum + entry.amount, 0) / entries.length) : 0,
      orders: entries.length ? Math.round(entries.reduce((sum, entry) => sum + entry.orders, 0) / entries.length * 10) / 10 : 0,
    }
  })
  return { days, amount, orders, average: orders ? Math.round(amount / orders) : 0, hours }
}

/** 꺾은선 경로 — 날짜 사이를 곧은 선으로 잇는다 (곡선은 실제 없던 값을 그리는 것처럼 보여서 쓰지 않는다) */
export function lineSalesPath(points) {
  return points.map((point, index) => `${index === 0 ? 'M' : 'L'} ${point.x} ${point.y}`).join(' ')
}

const DOW = ['일', '월', '화', '수', '목', '금', '토']
const dowOf = (date) => new Date(date + 'T12:00:00Z').getUTCDay()
const addDays = (date, n) => new Date(Date.parse(date + 'T12:00:00Z') + n * 86400000).toISOString().slice(0, 10)

/**
 * 월말까지 예상 매출 (시연 모델) — 요일별 최근 4주 평균 매출로 남은 날을 채운다
 *   하한 · 상한 = 같은 요일 매출의 최솟값 · 최댓값 (같은 요일 표본이 하나면 ±10%)
 *   TODO 실제 서비스: 수요 예측 모델(ml/) 결과를 받아 그린다
 * @param days 실제 일별 매출 [{ date, amount }] (날짜 오름차순)
 * @param monthEnd 'YYYY-MM-DD' 예측할 마지막 날
 * @returns { actual, forecast: [{ date, amount, lower, upper }], actualTotal, forecastTotal, total }
 */
export function forecastMonthEnd(days, monthEnd) {
  const sorted = days.toSorted((a, b) => a.date.localeCompare(b.date))
  const last = sorted.at(-1).date
  const recent = sorted.filter((d) => d.date > addDays(last, -28))
  const byDow = Array.from({ length: 7 }, (_, dow) => recent.filter((d) => dowOf(d.date) === dow).map((d) => d.amount))
  const all = recent.map((d) => d.amount)
  const forecast = []
  for (let date = addDays(last, 1); date <= monthEnd; date = addDays(date, 1)) {
    const same = byDow[dowOf(date)].length ? byDow[dowOf(date)] : all
    const amount = Math.round(same.reduce((s, v) => s + v, 0) / same.length / 100) * 100
    const lower = same.length > 1 ? Math.min(...same) : Math.round(amount * 0.9)
    const upper = same.length > 1 ? Math.max(...same) : Math.round(amount * 1.1)
    forecast.push({ date, amount, lower: Math.min(lower, amount), upper: Math.max(upper, amount) })
  }
  const actualTotal = sorted.reduce((s, d) => s + d.amount, 0)
  const forecastTotal = forecast.reduce((s, d) => s + d.amount, 0)
  return { actual: sorted, forecast, actualTotal, forecastTotal, total: actualTotal + forecastTotal }
}

/** '2,000,000원' 같은 금액 글자 → 숫자 */
export const amountOf = (text) => (typeof text === 'number' ? text : Number(String(text).replace(/[^\d-]/g, '')) || 0)

/**
 * AI 원인 분석 · 운영 제안의 근거 숫자 (시연) — 화면 문장은 이 숫자로 만든다
 *   change: 지난달 같은 기간 대비 증감률 · weakest: 하루 평균 매출이 가장 낮은 요일
 *   laborRatio · fixedRatio: 인건비 · 고정비(임대료 + 인건비)가 예상 매출에서 차지하는 비율
 */
export function salesInsights({ days, comparisonDays, costs, revenue }) {
  const n = Math.min(days.length, comparisonDays.length)
  const now = days.slice(0, n).reduce((s, d) => s + d.amount, 0)
  const before = comparisonDays.slice(0, n).reduce((s, d) => s + d.amount, 0)
  const change = before ? (now - before) / before * 100 : null
  const avgByDow = Array.from({ length: 7 }, (_, dow) => {
    const list = days.filter((d) => dowOf(d.date) === dow)
    return list.length ? { dow, label: DOW[dow], average: Math.round(list.reduce((s, d) => s + d.amount, 0) / list.length) } : null
  }).filter(Boolean)
  const weakest = avgByDow.toSorted((a, b) => a.average - b.average)[0]
  const strongest = avgByDow.toSorted((a, b) => b.average - a.average)[0]
  const cost = (title) => amountOf(costs.find((c) => c.title === title)?.value ?? 0)
  const labor = cost('인건비')
  const rent = cost('임대료')
  return {
    change, weakest, strongest,
    labor, rent,
    laborRatio: revenue ? labor / revenue * 100 : null,
    fixedRatio: revenue ? (labor + rent) / revenue * 100 : null,
  }
}

/**
 * 부드러운 곡선 경로 (monotone cubic) — 점과 점 사이를 곡선으로 잇되, 이웃한 두 값보다 위 · 아래로 튀어나가지 않는다
 *   (단순 곡선은 실제로 없던 최고 · 최저점을 그려서 매출을 잘못 읽게 만든다)
 *   x 가 한 방향(늘거나 줄거나)으로만 움직이는 점 목록이면 된다 → 예상 범위 띠의 아래쪽을 거꾸로 그릴 때도 쓴다
 */
export function curveSalesPath(points, move = true) {
  const n = points.length
  if (n === 0) return ''
  const head = `${move ? 'M' : 'L'} ${points[0].x} ${points[0].y}`
  if (n === 1) return head
  const dx = [], slope = []
  for (let i = 0; i < n - 1; i += 1) {
    dx.push(points[i + 1].x - points[i].x)
    slope.push(dx[i] ? (points[i + 1].y - points[i].y) / dx[i] : 0)
  }
  // 각 점의 기울기: 양옆 기울기의 부호가 다르면(꼭짓점) 0 → 그 점에서 평평해져 값을 넘지 않는다
  const tangent = points.map((_, i) => {
    if (i === 0) return slope[0]
    if (i === n - 1) return slope[n - 2]
    if (slope[i - 1] * slope[i] <= 0) return 0
    return (3 * (dx[i - 1] + dx[i])) / ((2 * dx[i] + dx[i - 1]) / slope[i - 1] + (dx[i] + 2 * dx[i - 1]) / slope[i])
  })
  let d = head
  for (let i = 0; i < n - 1; i += 1) {
    const h = dx[i] / 3
    const a = points[i], b = points[i + 1]
    d += ` C ${a.x + h} ${a.y + tangent[i] * h}, ${b.x - h} ${b.y - tangent[i + 1] * h}, ${b.x} ${b.y}`
  }
  return d
}

/**
 * 그래프에서 누른 위치(px) → 가장 가까운 날짜 칸 번호. 그래프를 그릴 때와 같은 기준(start · step)을 쓴다
 *   start: 첫 점의 x (왼쪽 여백 포함), step: 점 사이 간격
 */
export function indexAtX(px, { start, step, count }) {
  if (count <= 1 || !step) return 0
  return Math.max(0, Math.min(count - 1, Math.round((px - start) / step)))
}
