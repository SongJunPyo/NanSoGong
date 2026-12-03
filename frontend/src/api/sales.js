import { request } from './client.js'
import { createSalesApi } from './sales-server.js'
import { createExpenseApi } from './expense-server.js'

export const { getSalesCalendarExpenses } = createSalesApi(request)
export const { getCashflow, getCashflowTransactions, getSalesSummary, getSalesCalendar, getSalesDay, getSalesCosts, getSalesProfit, getSalesForecast,
  startSalesAnalysis, getSalesAnalysis, getSalesAnalysisJob } = createSalesApi(request)
export const { getExpenses, getExpense, createExpense, updateExpense, changeExpenseStatus, getExpenseConfirmations, confirmExpenseMonth,
  getExpenseBankTransactions, classifyExpenseBank, createExpenseFromBank, linkExpenseBank, getExpenseDuplicateCandidates,
  resolveExpenseDuplicate, replaceExpensePayroll } = createExpenseApi(request)
