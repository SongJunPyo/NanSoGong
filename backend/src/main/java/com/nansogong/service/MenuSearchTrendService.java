package com.nansogong.service;

import com.nansogong.dto.MenuSearchTrendRequest;
import com.nansogong.dto.MenuSearchTrendResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class MenuSearchTrendService {
    private final StoreService storeService;
    private final MenuSearchTrendClient menuSearchTrendClient;

    public MenuSearchTrendResponse search(Long memberId, Long storeId, MenuSearchTrendRequest request) {
        // 전국 검색 추이 캐시를 공유하더라도 매장 권한을 먼저 확인한다. 외부 호출 중 DB 트랜잭션을 잡지 않는다.
        storeService.checkOwner(memberId, storeId);
        var data = menuSearchTrendClient.lookup(request);
        return new MenuSearchTrendResponse(storeId, "NAVER_DATALAB", data.mock(), data.fetchedAt(),
                data.startDate(), data.endDate(), data.timeUnit(), data.results());
    }
}
