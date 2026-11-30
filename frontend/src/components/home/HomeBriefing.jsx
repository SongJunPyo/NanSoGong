import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronDown, ChevronRight, CloudRain, EyeOff } from 'lucide-react'
import { sortHomeNotifications } from '@/utils/home'
import { Skeleton } from '@/components/ui/loading'
import { AiLabel } from '@/components/ui/ai-label'
import SwipeToRemove from '@/features/purchase/components/SwipeToRemove'

/*
 * 우리 매장 현황 — 재고 카드와 같은 HCI 규칙
 *   목표: 홈을 열고 3초 안에 "오늘 뭘 해야 하지"를 알고, 엄지 한 번으로 처리
 *   - 할 일이 3건뿐이라 중요도 필터를 없앴다 (힉의 법칙: 선택지를 줄인다)
 *   - 색은 왼쪽 막대와 뱃지 두 곳에만. 뱃지는 글자 + 기호(● ◐ ○)로 색 없이도 구분
 *   - 뱃지 글자는 task.tag (부족 · 임박 …) — 같은 우유를 홈과 재고가 같은 이름으로 부르게. 급한 정도는 색 · 기호로
 *   - 카드 = ① 중요도 · 무엇 ② 핵심 숫자 한 줄 ③ 다음 행동 하나. 수치 표 · 근거는 [현황 자세히] 로 (점진적 공개)
 *   - 큰 파란 버튼은 긴급 카드에만 (카드 폭 전체 · 48px). 나머지는 펼친 뒤 테두리 버튼
 *   - 보조 글자 #4B5563 (흰 바탕 대비 약 7.6:1)
 */
const SUB = 'text-[#4B5563]'
const SEVERITY = {
  urgent: { label: '긴급', mark: '●', badge: 'bg-danger-bg text-danger', bar: 'bg-danger' },
  warning: { label: '주의', mark: '◐', badge: 'bg-warning-bg text-amber-800', bar: 'bg-amber-500' },
  normal: { label: '일반', mark: '○', badge: 'bg-surface-muted text-[#4B5563]', bar: 'bg-[#9CA3AF]' },
}

/** 날씨 한 줄 — 줄 전체가 버튼 (48px). 5일 예보 · 분석 과정은 눌러서 보는 팝업으로
 *  날씨를 근거로 쓰는 할 일(task.weather) 카드 안에 넣는다 — 같은 '비 · 라떼' 이야기를 두 번 하지 않게, 앱 · PC 같은 자리 */
function WeatherRow({ onAnalyze }) {
  return (
    <button
      type="button"
      onClick={onAnalyze}
      className="relative z-10 flex min-h-12 w-full items-center gap-3 rounded-input bg-woori-tint px-3 py-2.5 text-left transition-transform duration-100 hover:bg-woori-tint/70 focus-visible:outline-2 focus-visible:outline-woori-blue active:scale-[0.99]"
    >
      <CloudRain size={22} aria-hidden="true" className="shrink-0 text-weather-rain" />
      <span className="min-w-0 flex-1">
        <span className="block text-label font-bold text-ink">내일 비 · 따뜻한 라떼 +14잔 예상</span>
        <span className={`block text-[13px] ${SUB}`}>강수확률 90% · 최저 4°C</span>
      </span>
      <ChevronRight size={18} aria-hidden="true" className="shrink-0 text-woori-deep" />
    </button>
  )
}

/** 할 일 카드 하나 */
function TaskCard({ task, approval, open, onToggle, onWeatherAnalyze, onDismiss }) {
  const s = SEVERITY[task.severity] ?? SEVERITY.normal
  const urgent = task.severity === 'urgent'
  const label = task.actionLabel ?? (approval ? `${approval.title} · ${approval.value}` : '확인하러 가기')

  return (
    <div className="relative flex min-w-0 flex-col gap-3 overflow-hidden rounded-card border border-line bg-white py-4 pr-4 pl-5 lg:gap-2.5 lg:py-3">
      <span aria-hidden="true" className={`absolute inset-y-0 left-0 w-1 ${s.bar}`} />

      {/* ① 중요도 · 무엇 + ② 핵심 숫자 (붙여서 4px) */}
      <div className="flex flex-col gap-1">
        {/* 뱃지 줄 오른쪽에 [현황 자세히] — 따로 한 줄을 쓰지 않아 카드마다 56px 줄어든다 (PC 에서 할 일이 한 화면에 다 보이게) */}
        <div className="flex items-center gap-2">
          <span className={`inline-flex w-fit items-center gap-1 rounded-md px-2 py-1 text-[13px] leading-none font-bold ${s.badge}`}>
            <span aria-hidden="true">{s.mark}</span>
            {task.tag ?? s.label}
          </span>
          {/* 점진적 공개 — 현황 수치 · 근거 */}
          <button
            type="button"
            aria-expanded={open}
            aria-controls={`briefing-detail-${task.id}`}
            onClick={onToggle}
            className={`relative z-10 -my-3 -mr-2 ml-auto inline-flex min-h-11 items-center gap-1 rounded-lg px-2 text-[13px] font-medium ${SUB} hover:bg-surface-muted hover:text-ink focus-visible:outline-2 focus-visible:outline-woori-blue`}
          >
            {open ? '접기' : '현황 자세히'}
            <ChevronDown size={16} aria-hidden="true" className={`transition-transform ${open ? 'rotate-180' : ''}`} />
          </button>
        </div>
        {/* 카드 어디를 눌러도 이 링크로 (after 가 카드 전체를 덮는다 · 제목 줄만 누르면 22px 라 너무 작다). 안쪽 버튼은 z-10 으로 위에 */}
        <Link to={task.to} className="mt-1 text-[16px] leading-snug font-bold text-ink after:absolute after:inset-0 hover:text-woori-blue focus-visible:outline-2 focus-visible:outline-woori-blue">
          {task.title}
        </Link>
        {task.headline && <p className={`num text-[13px] ${SUB}`}>{task.headline}</p>}
      </div>

      {task.weather && onWeatherAnalyze && <WeatherRow onAnalyze={onWeatherAnalyze} />}

      {/* ③ 다음 행동 — 긴급만 바로 보이는 큰 버튼 */}
      {urgent && (
        <Link
          to={task.to}
          className="relative z-10 inline-flex min-h-12 w-full items-center justify-center rounded-input bg-woori-deep px-4 text-label font-bold text-white transition-transform duration-100 hover:bg-woori-blue active:scale-[0.98]"
        >
          {label}
        </Link>
      )}

      {open && (
        <div id={`briefing-detail-${task.id}`} className="relative z-10 flex flex-col gap-3 bg-white">
          {task.status?.length ? (
            <dl aria-label="이 항목의 현황 수치" className="flex flex-col gap-1.5 rounded-input bg-surface-muted px-3 py-2.5">
              {task.status.map(({ label: name, value, warn }) => (
                <div key={name} className="flex items-baseline justify-between gap-3 text-[13px]">
                  <dt className={SUB}>{name}</dt>
                  <dd className={`num text-right font-bold ${warn ? 'text-danger' : 'text-ink'}`}>{value}</dd>
                </div>
              ))}
              {task.calc && <p className="mt-0.5 border-t border-line pt-1.5 text-[13px] font-bold text-woori-deep">{task.calc}</p>}
            </dl>
          ) : (
            <p className={`text-[13px] leading-relaxed ${SUB}`}>{task.description}</p>
          )}
          {task.basis && <p className={`text-[12px] ${SUB}`}>근거 · {task.basis}</p>}
          {!urgent && (
            <Link
              to={task.to}
              className="inline-flex min-h-12 w-full items-center justify-center rounded-input border border-woori-deep px-4 text-label font-bold text-woori-deep transition-transform duration-100 hover:bg-woori-tint active:scale-[0.98]"
            >
              {label}
            </Link>
          )}
          {/* 밀기를 못 쓰는 PC · 키보드에서도 지울 수 있게 (누르면 한 번 더 묻는다) */}
          {onDismiss && (
            <button type="button" onClick={onDismiss} className={`inline-flex min-h-11 items-center gap-1 self-end rounded-lg px-2 text-[13px] font-medium ${SUB} hover:bg-surface-muted hover:text-ink focus-visible:outline-2 focus-visible:outline-woori-blue`}>
              <EyeOff size={15} aria-hidden="true" />이 할 일 지우기
            </button>
          )}
        </div>
      )}
    </div>
  )
}

/**
 * 우리 매장 현황 = 지금 해야 할 일 (긴급 → 주의 → 일반). 날씨는 그 날씨를 근거로 쓰는 할 일 카드 안에
 * 이미 일어난 일의 기록은 헤더 알림 패널에서 보여 준다 (같은 내용이 겹치지 않게)
 * @param items     할 일 (features/home/mock.js 의 homeBriefing)
 * @param approvals 승인 · 확인 대기 (할 일과 겹치지 않는 것만 맨 아래 목록으로)
 * @param onWeatherAnalyze 날씨 줄을 눌렀을 때
 * @param dismissed 사장님이 지운 할 일 id
 * @param onDismiss (task) => void — 지우기를 요청 (앱: 카드를 왼쪽으로 밀기 · PC: 현황 자세히 → 지우기). 부른 쪽이 확인 창으로 한 번 더 묻는다
 */
export default function HomeBriefing({ items, approvals, onWeatherAnalyze, isPending, error, dismissed = [], onDismiss }) {
  const [open, setOpen] = useState([]) // 현황을 펼친 할 일 id
  const toggle = (id) => setOpen((ids) => (ids.includes(id) ? ids.filter((x) => x !== id) : [...ids, id]))
  const all = sortHomeNotifications(items)
  const tasks = all.filter((task) => !dismissed.includes(task.id))
  // 주소의 ?뒤(품목 지정 등)는 빼고 같은 화면이면 겹친다고 본다
  //   지운 할 일도 겹침에 넣는다 — 우유 카드를 지웠는데 같은 '발주 승인' 줄이 대신 튀어나오지 않게
  const pathOf = (to) => to.split(/[?#]/)[0]
  const covered = new Set(all.map((task) => pathOf(task.to)))
  const remaining = approvals.filter((approval) => !covered.has(pathOf(approval.to)))
  // PC 에서 목록이 칸보다 길어 아래가 가려졌는지 (창 크기 · 펼치기로 바뀌면 다시 잰다)
  const listRef = useRef(null)
  const [more, setMore] = useState(false)
  const checkMore = () => {
    const el = listRef.current
    if (el) setMore(el.scrollHeight - el.scrollTop - el.clientHeight > 1)
  }
  useEffect(() => {
    const el = listRef.current
    if (!el) return
    const observer = new ResizeObserver(checkMore)
    observer.observe(el)
    if (el.firstElementChild) [...el.children].forEach((child) => observer.observe(child))
    return () => observer.disconnect()
  })

  return (
    <section aria-labelledby="home-briefing-title" className="flex min-w-0 flex-col gap-3 md:flex-1 md:gap-2 md:rounded-card md:border md:border-line md:bg-white md:p-4 md:pt-2.5 lg:min-h-0">
      {/* PC: 캘린더처럼 테두리 상자 안에 제목 + 할 일 (오른쪽 매출 · 캘린더와 위 · 아래 끝을 맞춘다). 앱은 폭을 아끼려고 상자 없이 */}
      <div className="flex items-center gap-2">
        <h2 id="home-briefing-title" className="flex items-center gap-1.5 text-h2 font-bold text-ink">
          우리 매장 현황 <AiLabel />
        </h2>
        <span data-coach="home-approvals" className="num rounded-md bg-woori-tint px-2 py-1 text-[13px] leading-none font-bold text-woori-deep">
          할 일 {tasks.length + remaining.length}건
        </span>
        <Link to="/suggestions" className={`-mr-2 ml-auto inline-flex min-h-11 items-center px-2 text-label font-bold text-woori-deep`}>
          전체 보기 ›
        </Link>
      </div>

      {/* PC: 제목 줄은 고정, 할 일이 화면보다 길면 이 안에서만 스크롤 (페이지 아래가 잘리지 않게) */}
      <div className="relative flex min-w-0 flex-col lg:min-h-0 lg:flex-1">
      <div ref={listRef} onScroll={checkMore} className="flex min-w-0 flex-col gap-3 lg:-mr-2 lg:min-h-0 lg:flex-1 lg:gap-2 lg:overflow-y-auto lg:pr-2">
      {error && <p role="alert" className="text-label text-danger">{error.message}</p>}
      {isPending ? (
        <div role="status" aria-label="매장 현황을 불러오는 중이에요" className="flex flex-col gap-3">
          {[0, 1, 2].map((i) => (
            <div key={i} className="flex flex-col gap-2 rounded-card border border-line p-4">
              <Skeleton className="h-4 w-1/5" />
              <Skeleton className="h-5 w-4/5" />
              <Skeleton className="h-3 w-3/5" />
            </div>
          ))}
        </div>
      ) : tasks.length === 0 ? (
        <p role="status" className={`rounded-card border border-line py-8 text-center text-label ${SUB}`}>
          지금 해야 할 일이 없어요.
        </p>
      ) : (
        <ul aria-label="지금 해야 할 일" className="flex flex-col gap-3 lg:gap-2">
          {tasks.map((task) => (
            <li key={task.id}>
              {/* 앱: 왼쪽으로 밀면 '지우기'가 드러나고, 놓으면 확인 창. PC 는 밀기 없이 카드 안의 [이 할 일 지우기] */}
              <SwipeToRemove label="지우기" className="rounded-card" onRemove={() => onDismiss?.(task)}>
                <TaskCard
                  task={task}
                  approval={approvals.find((item) => pathOf(item.to) === pathOf(task.to))}
                  open={open.includes(task.id)}
                  onToggle={() => toggle(task.id)}
                  onWeatherAnalyze={onWeatherAnalyze}
                  onDismiss={onDismiss && (() => onDismiss(task))}
                />
              </SwipeToRemove>
            </li>
          ))}
        </ul>
      )}

      {/* 날씨를 근거로 쓰는 할 일이 없으면 날씨만 맨 아래 한 줄로 */}
      {!isPending && onWeatherAnalyze && !tasks.some((task) => task.weather) && <WeatherRow onAnalyze={onWeatherAnalyze} />}

      {/* 할 일 카드에 없는 확인 대기 — 한 줄씩 (48px) */}
      {remaining.length > 0 && (
        <ul aria-label="추가로 확인할 일" className="flex flex-col divide-y divide-line rounded-card border border-line bg-white px-4">
          {remaining.map((approval) => (
            <li key={approval.to}>
              <Link to={approval.to} className="flex min-h-12 items-center gap-2 text-label">
                <span className="min-w-0 flex-1 font-medium text-ink">{approval.title}</span>
                <span className="num shrink-0 font-bold text-woori-deep">{approval.value}</span>
                <ChevronRight size={16} aria-hidden="true" className="shrink-0 text-woori-deep" />
              </Link>
            </li>
          ))}
        </ul>
      )}
      </div>
      {/* PC: 아래에 할 일이 더 남아 있을 때만 칸 아래쪽을 흰색으로 흐리게 (다 보이면 그리지 않는다) */}
      {more && <div aria-hidden="true" className="pointer-events-none absolute inset-x-0 bottom-0 hidden h-10 bg-gradient-to-t from-white lg:block" />}
      </div>
    </section>
  )
}
