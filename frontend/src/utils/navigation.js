/** '/'는 정확히 일치하고, 다른 탭과 별칭은 경로 구간 단위로 하위 화면까지 포함한다. */
export function tabMatchesPath(tab, pathname) {
  return [tab.to, ...(tab.also ?? [])].some((path) =>
    pathname === path || (path !== '/' && pathname.startsWith(`${path}/`)))
}

export const activeTabForPath = (tabs, pathname) => tabs.find((tab) => tabMatchesPath(tab, pathname))
