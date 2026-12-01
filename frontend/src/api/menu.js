import { request } from './client.js'
import { createMenuApi } from './menu-server.js'

export const menuApi = createMenuApi(request)
