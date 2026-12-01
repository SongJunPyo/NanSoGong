/** 현재 사용 중인 품목의 과거 추정 수량만 읽는다. 과거 부족 판정·발주 상태를 만들어 내지 않는다. */
export function createHomeInventoryPreviewApi(request) {
  return {
    getHomeInventoryPreview: async (storeId, { at, page = 0, size = 5, signal } = {}) => {
      if (!storeId) throw new Error('매장을 먼저 선택해 주세요.')
      if (!at) throw new Error('재고 조회 날짜를 확인해 주세요.')
      const base = `/stores/${encodeURIComponent(storeId)}/inventory-items`
      const items = await request(`${base}/stocks?${new URLSearchParams({ active: true, page, size })}`, { signal })
      const content = await Promise.all(items.content.map(async (item) => {
        const stock = await request(`${base}/${encodeURIComponent(item.itemId)}/stock?${new URLSearchParams({ at })}`, { signal })
        if (stock.itemId !== item.itemId || Date.parse(stock.asOf) !== Date.parse(at)) throw new Error('재고 조회 결과를 확인할 수 없어요. 다시 조회해 주세요.')
        return { itemId: item.itemId, name: item.name, unit: stock.unit, initialized: stock.initialized,
          estimatedQty: stock.estimatedQty, baseAt: stock.baseAt, baseType: stock.baseType, asOf: stock.asOf }
      }))
      return { ...items, content, asOf: at }
    },
  }
}
