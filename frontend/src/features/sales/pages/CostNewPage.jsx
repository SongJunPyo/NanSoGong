import { useSearchParams } from 'react-router-dom'
import ExpenseScreen from '@/features/sales/components/ExpenseScreen'
import ExpenseForm from '@/features/sales/components/ExpenseForm'

export default function CostNewPage() {
  const [params] = useSearchParams()
  return <ExpenseScreen title="비용 추가"><ExpenseForm category={params.get('category')} /></ExpenseScreen>
}
