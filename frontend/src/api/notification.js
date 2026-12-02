import { request } from './client.js'
import { createNotificationApi } from './notification-server.js'

// 실제 서버 API: 헤더 알림 (결정 전 운영 제안 · 알림)
export const notificationApi = createNotificationApi(request)
