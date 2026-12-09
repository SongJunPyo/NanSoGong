const FAILED = ['FAILED', 'CANCELED', 'SUPERSEDED']

export const menuImproveFailed = (entry) => Boolean(entry?.error || FAILED.includes(entry?.status))

/** 완료·진행 중인 메뉴를 중복 시작하지 않는다. */
export function menuImproveRequestIds(menuIds, results) {
  return [...new Set(menuIds)].filter((menuId) => {
    const entry = results.find((result) => result.menuId === menuId)
    return !entry || menuImproveFailed(entry)
  })
}

/**
 * 새 후보·재시도 대상만 조회하고, 다른 메뉴의 결과와 진행 작업은 보존한다.
 * 받은 추천이 있어도 새 작업(매일 05:00 자동 시작 등)이 돌고 있으면 그 작업을 이어 간다 (#574).
 * 추천이 없으면 시작 API 가 진행 중 작업을 돌려주므로 따로 묻지 않는다.
 * 진행 중 작업 조회는 보조라서 실패해도 받은 추천을 보여 준다 (그 메뉴 전체를 오류로 바꾸지 않는다).
 */
export async function loadMenuImproveReview({ api, client, queryRoot, storeId, menuIds, entries }) {
  const next = await Promise.all(menuIds.map(async (menuId) => {
    try {
      const list = await client.fetchQuery({
        queryKey: [...queryRoot, 'improve-suggestions', menuId],
        queryFn: ({ signal }) => api.getImproveSuggestions(storeId, menuId, { signal }),
        staleTime: 0,
      })
      if (list.length) {
        const running = await client.fetchQuery({
          queryKey: [...queryRoot, 'improve-running-job', menuId],
          queryFn: ({ signal }) => api.getImproveRunningJob(storeId, menuId, { signal }),
          staleTime: 0,
          gcTime: 0,
        }).catch(() => null)
        if (running?.runningJob) return { menuId, jobId: running.runningJob.jobId }
        return { menuId, suggestionId: list[0].suggestionId }
      }
      const job = await api.startImproveSuggestion(storeId, menuId)
      return { menuId, jobId: job.jobId }
    } catch (error) { return { menuId, error } }
  }))
  return [...entries.filter((entry) => !menuIds.includes(entry.menuId)), ...next]
}
