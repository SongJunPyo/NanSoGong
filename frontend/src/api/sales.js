import { request } from './client.js'
import { createSalesApi } from './sales-server.js'

export const { getCashflow, getCashflowTransactions, getSalesSummary, getSalesCalendar, getSalesDay, getSalesCosts, getSalesProfit } = createSalesApi(request)
