import { useParams } from 'react-router-dom'
import ExpenseScreen from '@/features/sales/components/ExpenseScreen'
import ExpenseForm from '@/features/sales/components/ExpenseForm'
import { useExpense } from '@/features/sales/queries'

function EditContent({ id }) {
  const query = useExpense(id)
  if (query.isError && !query.data) return <p role="alert" className="text-label text-danger">{query.error.message} <button className="min-h-11 px-2 font-bold" onClick={() => query.refetch()}>다시 조회</button></p>
  if (!query.data) return <p role="status">비용을 불러오고 있어요…</p>
  // 같은 비용 재조회가 작성 중인 입력을 덮어쓰지 않게 최초 조회로 폼을 연다.
  return <>{query.isError && <p role="alert" className="text-caption text-danger">{query.error.message} · 마지막 조회 자료와 작성 중인 입력을 유지하고 있어요.</p>}<ExpenseForm key={id} expense={query.data} /></>
}

export default function CostEditPage() {
  const { expenseId } = useParams()
  return <ExpenseScreen title="비용 수정"><EditContent id={expenseId} /></ExpenseScreen>
}
