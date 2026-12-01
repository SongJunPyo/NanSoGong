import { useRef, useState } from 'react'
import { useExpenseActions } from './queries'
import { expenseSaveMessage } from './expenseModel'
import { expenseReviewError, expenseReviewTarget } from './expenseReviewFeedback'

export default function useExpenseReviewAction() {
  const action = useExpenseActions()
  const lock = useRef(false)
  const [notice, setNotice] = useState('')
  const [error, setError] = useState('')
  const [feedbackTarget, setFeedbackTarget] = useState(null)
  const run = async (command, message = expenseSaveMessage) => {
    if (lock.current) return
    lock.current = true; setNotice(''); setError(''); setFeedbackTarget(expenseReviewTarget(command))
    try {
      await action.mutateAsync(command, {
        onSuccess: (result) => { if (action.isCurrent()) setNotice(typeof message === 'function' ? message(result) : message) },
        onError: (err) => { if (action.isCurrent()) setError(expenseReviewError(err)) },
      })
    } catch { /* 이동·매장·세션 전환 뒤의 안내는 per-call 콜백으로 막는다. */ }
    finally { lock.current = false }
  }
  return { run, notice, error, feedbackTarget, isPending: action.isPending,
    showError: (message) => { setNotice(''); setError(message) },
    clearFeedback: () => { setNotice(''); setError('') } }
}
