import { useState } from 'react'
import { Link } from 'react-router-dom'
import { CalendarDays, ChevronLeft, ChevronRight } from 'lucide-react'
import { Card, H2, Pill } from '@/components/common/ui'
import { InlineError } from '@/components/ui/inline-error'
import { WeekHeader } from '@/features/sales/components/CalendarParts'
import { WEEK } from '@/features/sales/constants'
import { formatSalesDate } from '@/features/sales/analytics'
import { useSalesCalendar, useSalesCalendarExpenses, useSalesDay } from '@/features/sales/queries'
import { EXPENSE_CATEGORIES } from '@/features/sales/expenseModel'
import {
  formatSalesChangeAmount, formatSalesCompact, formatSalesCount, formatSalesExpenseCompact, formatSalesRate, formatSalesWon,
  salesChangeDirection, salesConnectionNotice, salesDayLabel, salesExpenseNotice, salesReceivedLabel, trimSalesHours,
} from '@/features/sales/salesModel'
import { cashflowMonthCells, shiftCashflowMonth } from '@/utils/cashflow'
import { formatCalendarMonth, todayDateKey } from '@/utils/format'

const weekdayOf = (date) => WEEK[new Date(`${date}T12:00:00Z`).getUTCDay()]

function Compare({ label, comparison }) {
  const direction = salesChangeDirection(comparison?.salesAmount)
  return (
    <span>
      {label}{comparison && <span className="text-ink-mute"> ({formatSalesDate(comparison.from)})</span>}
      <strong className={`ml-1 ${direction < 0 ? 'text-danger' : 'text-woori-deep'}`}>{formatSalesRate(comparison?.salesAmount)}</strong>
      {formatSalesChangeAmount(comparison?.salesAmount) && <span className="num ml-1">{formatSalesChangeAmount(comparison.salesAmount)}</span>}
    </span>
  )
}

/** 고른 날의 운영 비용 (비용 적용일 기준, 건마다 그날 몫). 매출과 더하지 않는다 */
function SalesDayExpenses({ day, unconfirmed }) {
  if (!day) return null
  return (
    <div className="mt-4 border-t border-woori-deep/10 pt-3">
      <p className="mb-2 flex flex-wrap items-baseline justify-between gap-2 text-caption font-bold text-ink">
        <span>운영 비용 <span className="font-medium text-ink-sub">(비용 적용일 기준)</span></span>
        <span className="num">{day.items.length || !unconfirmed ? formatSalesWon(day.amount) : '확인 전'}</span>
      </p>
      {day.items.length === 0
        ? <p className="text-caption text-ink-sub">{unconfirmed ? '아직 확인하지 않은 비용 분류가 있어 0원인지 알 수 없어요.' : '이 날 반영된 운영 비용이 없어요.'}</p>
        : (
          <ul aria-label="이 날 운영 비용" className="flex flex-col gap-1.5">
            {day.items.map((item) => (
              <li key={item.expenseId} className="grid grid-cols-[1fr_auto] gap-x-2 text-caption">
                <span className="min-w-0 text-ink">{EXPENSE_CATEGORIES[item.category] ?? item.category}{item.memo && <span className="text-ink-sub"> · {item.memo}</span>}</span>
                <span className="num text-right text-ink">{formatSalesWon(item.appliedAmount)}</span>
                <span className="col-span-2 text-ink-mute">
                  {item.allocation === 'EVEN'
                    ? `${formatSalesWon(item.amount)}을 ${formatSalesDate(item.periodStart)}~${formatSalesDate(item.periodEnd)}에 나눈 하루 몫`
                    : `${formatSalesWon(item.amount)} 발생일 전액`}
                </span>
              </li>
            ))}
          </ul>
        )}
    </div>
  )
}

/** 고른 날의 상세 (GET …/sales/days/{date}) */
function SalesDayDetail({ date, expenseDay, unconfirmed }) {
  const query = useSalesDay(date)
  const data = query.data
  const hours = data ? trimSalesHours(data.hours) : []
  const peak = Math.max(1, ...hours.map((hour) => Number(hour.salesAmount ?? 0)))
  return (
    <div aria-live="polite" className="rounded-input bg-woori-tint p-4">
      <p className="mb-3 text-label font-bold text-woori-deep">{formatSalesDate(date)} ({weekdayOf(date)}) 상세 매출</p>
      {query.isLoading ? <p role="status" className="text-caption text-ink-sub">상세 매출을 불러오고 있어요.</p>
        : query.isError ? <InlineError>{query.error.message}</InlineError>
          : data && (data.totals.salesAmount == null ? <p className="text-caption text-ink-sub">{salesDayLabel(date, data)} · 이 날 매출을 확인할 수 없어요.</p> : <>
            <dl className="grid grid-cols-3 gap-2 sm:gap-5">
              {[['매출액', formatSalesWon(data.totals.salesAmount)], ['주문 수', formatSalesCount(data.totals.orderCount)], ['객단가', formatSalesWon(data.totals.averageOrderValue)]].map(([label, value]) => (
                <div key={label}><dt className="mb-1 text-caption text-ink-sub">{label}</dt><dd className="num text-[13px] font-bold text-ink sm:text-lg">{value}</dd></div>
              ))}
            </dl>
            <div className="mt-4 flex flex-col gap-1 border-t border-woori-deep/10 pt-3 text-caption text-ink-sub sm:flex-row sm:flex-wrap sm:gap-x-5">
              <Compare label="전일 대비" comparison={data.previousDay} />
              <Compare label="지난주 같은 요일 대비" comparison={data.sameWeekdayLastWeek} />
            </div>
            {hours.length > 0 && (
              <ol aria-label="시간대별 매출" className="mt-4 flex flex-col gap-1.5 border-t border-woori-deep/10 pt-3">
                {hours.map((hour) => (
                  <li key={hour.hour} className="grid grid-cols-[2.5rem_1fr_5.5rem] items-center gap-2 text-caption">
                    <span className="text-ink-sub">{hour.hour}시</span>
                    <div className="h-3 overflow-hidden rounded bg-white" aria-hidden="true"><div className="h-full rounded bg-[#93c6e7]" style={{ width: `${Number(hour.salesAmount ?? 0) / peak * 100}%` }} /></div>
                    <span className="num text-right text-ink">{formatSalesWon(hour.salesAmount)}</span>
                  </li>
                ))}
              </ol>
            )}
          </>)}
      <SalesDayExpenses day={expenseDay} unconfirmed={unconfirmed} />
    </div>
  )
}

/** 받은 범위 · POS 마지막 수집 시각과 연동 문제 안내 (연동 관리로 이동) */
function SalesStatus({ data }) {
  const notice = salesConnectionNotice(data.connections)
  return (
    <div className="flex flex-col gap-2">
      {notice && <div role="status" className="flex flex-col gap-1 rounded-input bg-warning-bg p-3 text-caption text-ink"><p>{notice}</p><Link to="/settings/integrations" className="min-h-11 content-center font-bold text-woori-deep underline">연동 관리</Link></div>}
      <p className="text-caption text-ink-sub">{salesReceivedLabel(data)}</p>
    </div>
  )
}

/** 매출 캘린더 (UF-17 4단계). 0원인 날과 받지 못한 날('—')을 구분한다. */
export default function SalesCalendar({ initialMonth, showStatus = true }) {
  const [month, setMonth] = useState(() => initialMonth ?? todayDateKey().slice(0, 7))
  const [selected, setSelected] = useState(null)
  const query = useSalesCalendar(month)
  const data = query.data
  const days = new Map((data?.days ?? []).map((day) => [day.date, day]))
  // 운영 비용은 따로 조회한다. 실패해도 매출 캘린더는 그대로 보여 준다
  const expenseQuery = useSalesCalendarExpenses(month)
  const expenses = expenseQuery.data
  const expenseDays = new Map((expenses?.days ?? []).map((day) => [day.date, day]))
  const expenseNotice = expenses ? salesExpenseNotice(expenses) : ''
  const today = todayDateKey()
  const currentMonth = today.slice(0, 7)
  const changeMonth = (offset) => {
    setMonth(shiftCashflowMonth(month, offset))
    setSelected(null)
  }

  return (
    <Card tone="line" gap="gap-4" pad="p-4 sm:p-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <H2><span className="flex items-center gap-2"><CalendarDays size={19} className="text-woori-blue" aria-hidden="true" />매출 캘린더</span></H2>
        <div className="flex flex-wrap gap-2">
          {data && <Pill>월 누적 {formatSalesWon(data.salesAmount)}</Pill>}
          {expenses && <Pill>운영 비용 {formatSalesWon(expenses.total)}</Pill>}
        </div>
      </div>
      <div className="flex items-center justify-between gap-2">
        <button type="button" onClick={() => changeMonth(-1)} aria-label="이전 달" className="grid size-11 place-items-center rounded-input border border-line bg-white text-ink hover:bg-surface-muted focus-visible:outline-2 focus-visible:outline-woori-blue"><ChevronLeft size={18} aria-hidden="true" /></button>
        <p className="text-label font-bold text-ink" aria-live="polite">{formatCalendarMonth(`${month}-01`)}{data && <span className="ml-2 font-medium text-ink-sub">주문 {formatSalesCount(data.orderCount)}</span>}</p>
        <button type="button" onClick={() => changeMonth(1)} disabled={month >= currentMonth} aria-label="다음 달" className="grid size-11 place-items-center rounded-input border border-line bg-white text-ink hover:bg-surface-muted focus-visible:outline-2 focus-visible:outline-woori-blue disabled:opacity-40"><ChevronRight size={18} aria-hidden="true" /></button>
      </div>
      {query.isLoading ? <p role="status" className="py-16 text-center text-label text-ink-sub">매출 캘린더를 불러오고 있어요.</p>
        : query.isError ? <div className="flex flex-col items-start gap-2"><InlineError>{query.error.message}</InlineError><button type="button" onClick={() => query.refetch()} className="min-h-11 rounded-input border border-line bg-white px-3 text-label font-bold text-woori-deep">다시 조회</button></div>
          : data && <>
            {/* 매출 현황 안에서는 위 요약이 같은 안내를 보여 주므로, 캘린더만 따로 열었을 때만 보여 준다 */}
            {showStatus && <SalesStatus data={data} />}
            <WeekHeader />
            <div className="grid grid-cols-7 gap-1">
              {cashflowMonthCells(month).map((date, index) => {
                if (!date) return <div key={`blank-${index}`} aria-hidden="true" />
                const day = days.get(date)
                const received = day?.salesAmount != null
                const active = date === selected
                const number = Number(date.slice(-2))
                const expense = formatSalesExpenseCompact(expenseDays.get(date)?.amount)
                return (
                  <button key={date} type="button" aria-pressed={active} disabled={date > today}
                    aria-label={`${Number(month.slice(5))}월 ${number}일 ${received ? `매출 ${formatSalesWon(day.salesAmount)} 주문 ${formatSalesCount(day.orderCount)}` : salesDayLabel(date, data)}${expense ? ` 운영 비용 ${formatSalesWon(expenseDays.get(date).amount)}` : ''}`}
                    onClick={() => setSelected(date)}
                    className={`flex min-h-16 min-w-0 flex-col items-center justify-center gap-1.5 rounded-input py-2 outline-none transition-colors focus-visible:ring-2 focus-visible:ring-woori-blue sm:min-h-20 ${active ? 'bg-woori-deep text-white' : received ? 'bg-surface-muted text-ink hover:bg-woori-tint' : 'text-ink-mute enabled:hover:bg-surface-muted'} disabled:opacity-50`}>
                    <span className="text-caption font-bold sm:text-label">{number}</span>
                    <span className={`num text-[11px] tracking-tight sm:text-caption ${active ? 'text-white' : received ? 'text-woori-deep' : ''}`}>{formatSalesCompact(day?.salesAmount)}</span>
                    {expense && <span aria-hidden="true" className={`num max-w-full truncate text-[10px] tracking-tight sm:text-[11px] ${active ? 'text-white/80' : 'text-ink-sub'}`}>{expense}</span>}
                  </button>
                )
              })}
            </div>
            <p className="text-caption leading-relaxed text-ink-sub">달력 금액은 만원 단위예요. 0은 판매가 없던 날, — 는 아직 받은 판매 자료가 없는 날이에요.</p>
            {expenses && <p className="text-caption leading-relaxed text-ink-sub">아래 회색 금액은 운영 비용이에요. 출금일이 아니라 비용이 적용되는 날 기준이고, 매출과 더하지 않아요. 날짜별 금액은 원 단위로 반올림해서 더하면 월 합계와 몇 원 다를 수 있어요.</p>}
            {expenseNotice && <div role="status" className="flex flex-col gap-1 rounded-input bg-warning-bg p-3 text-caption text-ink"><p>{expenseNotice}</p><Link to="/sales/costs/manage" className="min-h-11 content-center font-bold text-woori-deep underline">비용 확인하기</Link></div>}
            {expenseQuery.isError && <div className="flex flex-col items-start gap-2"><InlineError>운영 비용: {expenseQuery.error.message}</InlineError><button type="button" onClick={() => expenseQuery.refetch()} className="min-h-11 rounded-input border border-line bg-white px-3 text-label font-bold text-woori-deep">운영 비용 다시 조회</button></div>}
            {selected && <SalesDayDetail date={selected} expenseDay={expenseDays.get(selected)} unconfirmed={Boolean(expenseNotice)} />}
          </>}
    </Card>
  )
}
