const FAILED = ['FAILED', 'CANCELED', 'SUPERSEDED']

export const menuImproveFailed = (entry) => Boolean(entry?.error || FAILED.includes(entry?.status))

/** 완료·진행 중인 메뉴를 중복 시작하지 않는다. */
export function menuImproveRequestIds(menuIds, results) {
  return [...new Set(menuIds)].filter((menuId) => {
    const entry = results.find((result) => result.menuId === menuId)
    return !entry || menuImproveFailed(entry)
  })
}

/** 새 후보·재시도 대상만 조회하고, 다른 메뉴의 결과와 진행 작업은 보존한다. */
export async function loadMenuImproveReview({ api, client, queryRoot, storeId, menuIds, entries }) {
  const next = await Promise.all(menuIds.map(async (menuId) => {
    try {
      const list = await client.fetchQuery({
        queryKey: [...queryRoot, 'improve-suggestions', menuId],
        queryFn: ({ signal }) => api.getImproveSuggestions(storeId, menuId, { signal }),
        staleTime: 0,
      })
      if (list.length) return { menuId, suggestionId: list[0].suggestionId }
      const job = await api.startImproveSuggestion(storeId, menuId)
      return { menuId, jobId: job.jobId }
    } catch (error) { return { menuId, error } }
  }))
  return [...entries.filter((entry) => !menuIds.includes(entry.menuId)), ...next]
}
