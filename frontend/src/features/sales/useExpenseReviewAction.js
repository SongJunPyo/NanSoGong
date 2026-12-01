import { useRef, useState } from 'react'
import { useExpenseActions } from './queries'
import { expenseSaveMessage } from './expenseModel'

export default function useExpenseReviewAction() {
  const action = useExpenseActions()
  const lock = useRef(false)
  const [notice, setNotice] = useState('')
  const [error, setError] = useState('')
  const run = async (command, message = expenseSaveMessage) => {
    if (lock.current) return
    lock.current = true; setNotice(''); setError('')
    try {
      await action.mutateAsync(command, {
        onSuccess: (result) => { if (action.isCurrent()) setNotice(typeof message === 'function' ? message(result) : message) },
        onError: (err) => { if (action.isCurrent()) setError(`${err.message} 저장 여부가 불확실하면 새로고침으로 확인해 주세요.`) },
      })
    } catch { /* 이동·매장·세션 전환 뒤의 안내는 per-call 콜백으로 막는다. */ }
    finally { lock.current = false }
  }
  return { run, notice, error, isPending: action.isPending, clearFeedback: () => { setNotice(''); setError('') } }
}
