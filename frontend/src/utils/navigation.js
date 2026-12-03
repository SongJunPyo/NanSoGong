/** '/'는 정확히 일치하고, 다른 탭과 별칭은 경로 구간 단위로 하위 화면까지 포함한다. */
export function tabMatchesPath(tab, pathname) {
  return [tab.to, ...(tab.also ?? [])].some((path) =>
    pathname === path || (path !== '/' && pathname.startsWith(`${path}/`)))
}

/** 별칭이 겹치면 더 구체적인 경로의 탭 하나만 선택한다. */
export function activeTabForPath(tabs, pathname) {
  let active
  let longest = -1
  for (const tab of tabs) {
    for (const path of [tab.to, ...(tab.also ?? [])]) {
      if (path.length > longest && tabMatchesPath({ to: path }, pathname)) {
        active = tab
        longest = path.length
      }
    }
  }
  return active
}
