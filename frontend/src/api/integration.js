import { request } from './client.js'
import { createIntegrationApi } from './integration-server.js'

export const integrationApi = createIntegrationApi(request)
