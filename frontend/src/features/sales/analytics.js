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

const DOW = ['일', '월', '화', '수', '목', '금', '토']
const dowOf = (date) => new Date(date + 'T12:00:00Z').getUTCDay()

/** '2,000,000원' 같은 금액 글자 → 숫자 */
export const amountOf = (text) => (typeof text === 'number' ? text : Number(String(text).replace(/[^\d-]/g, '')) || 0)

/**
 * AI 원인 분석 · 운영 제안의 근거 숫자 (시연) — 화면 문장은 이 숫자로 만든다
 *   change: 지난달 같은 기간 대비 증감률 · weakest: 하루 평균 매출이 가장 낮은 요일
 *   laborRatio · fixedRatio: 인건비 · 고정비(임대료 + 인건비)가 시연 기간 매출에서 차지하는 비율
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
