import { request } from './client.js'
import { createFinanceApi } from './finance-server.js'

export const { getFinanceGuidance, getFinanceFundsPlan } = createFinanceApi(request)
export { getFinancePreview } from './finance-server.js'
