import { createStore } from 'zustand/vanilla'
import { FINANCE_DEMO_ACCOUNTS } from './financeDemo.js'

/** 자금현황과 캘린더가 공유하는 임시 상태다. 브라우저 저장소·서버에는 저장하지 않는다. */
export function createFinanceDemoSession(today) {
  return createStore((set) => ({
    month: today.slice(0, 7), selected: today,
    includedIds: FINANCE_DEMO_ACCOUNTS.map((account) => account.id), overrides: {}, notice: '', nextId: 0,
    update: (field, value) => set((current) => ({ [field]: typeof value === 'function' ? value(current[field]) : value })),
    saveEntry: (entry) => set((current) => {
      const id = entry.id ?? `manual-${current.nextId}`
      return { overrides: { ...current.overrides, [id]: { ...entry, id } }, nextId: current.nextId + (entry.id ? 0 : 1), month: entry.date.slice(0, 7), selected: entry.date, notice: '데모 일정에 반영했어요. 새로고침하면 초기화돼요.' }
    }),
    removeEntry: (id) => set((current) => ({ overrides: Object.fromEntries(Object.entries(current.overrides).filter(([key]) => key !== id)), notice: '데모 일정의 변경을 취소했어요.' })),
  }))
}
