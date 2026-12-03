package com.nansogong.dto;

/**
 * POS 연동(TOSS_PLACE)을 연결했다는 이벤트 (#312). 연동을 연결하는 쪽이 연동 행을 저장하는 트랜잭션 안에서 발행한다.
 * 커밋된 뒤 PosMenuMappingService 가 받아 POS 메뉴를 한 번 불러온다. 불러오기가 실패해도 연결은 그대로다 (다음 날 정기 작업이 다시 불러온다).
 * IntegrationService.connectTossPlace(토스 POS 연결 · 다시 연결, #351)가 발행한다. 토스 앱 설치 웹훅도 같은 연결 메서드를 부를 예정이다.
 */
public record PosIntegrationConnectedEvent(Long storeId, Long integrationId) {
}
