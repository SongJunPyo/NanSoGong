import { request } from './client.js'
import { createSalesApi } from './sales-server.js'
import { createExpenseApi } from './expense-server.js'

export const { getCashflow, getCashflowTransactions, getSalesSummary, getSalesCalendar, getSalesDay, getSalesCosts, getSalesProfit } = createSalesApi(request)
export const { getExpenses, getExpense, createExpense, updateExpense, changeExpenseStatus, getExpenseConfirmations, confirmExpenseMonth } = createExpenseApi(request)
