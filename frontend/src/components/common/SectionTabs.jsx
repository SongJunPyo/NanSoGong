import { Link } from 'react-router-dom'

/** 주요 탭 안의 화면 전환. 재고와 같은 버튼 크기·선택 표시를 사용한다. */
export default function SectionTabs({ label, items, active }) {
  return <nav aria-label={label} className="sticky top-[94px] sm:top-20 z-10 -mx-screen bg-white px-screen py-2 md:-mx-6 md:px-6 lg:top-20 lg:-mx-8 lg:px-8">
    <div className="mx-auto flex max-w-xl gap-1 rounded-input bg-surface-muted p-1">
      {items.map((item) => <Link key={item.to} to={item.to} replace aria-current={item.to === active ? 'page' : undefined}
        className={`flex min-h-11 min-w-0 flex-1 items-center justify-center rounded-[9px] px-1 text-center text-label focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue ${item.to === active ? 'bg-white font-bold text-woori-deep shadow-sm' : 'font-medium text-ink-sub hover:text-ink'}`}>
        {item.label}
      </Link>)}
    </div>
  </nav>
}
