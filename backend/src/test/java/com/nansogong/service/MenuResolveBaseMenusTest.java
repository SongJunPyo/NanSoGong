package com.nansogong.service;

import com.nansogong.TestcontainersConfig;
import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.PosMenuMapping;
import com.nansogong.model.Store;
import com.nansogong.repository.IntegrationRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MenuService.resolveBaseMenus (#99, 수요예측 입력): POS 메뉴 코드 여러 개 → 지금 기본 메뉴 연결의 앱 메뉴 번호.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class MenuResolveBaseMenusTest {

    @Autowired MenuService menuService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired IntegrationRepository integrationRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired PosMenuMappingRepository mappingRepository;

    Long storeId, posId, otherPosId, otherStoreId, otherStorePosId, americanoId, latteId, shotId;

    @BeforeEach
    void setUp() {
        Long memberId = memberRepository.save(Member.create("base-menus", "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "1230000099", "내카페", "사장", LocalDate.of(2023, 1, 1))).getId();
        posId = integrationRepository.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "TP-BASE-1", "test/ref")).getId();
        otherPosId = integrationRepository.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "TP-BASE-2", "test/ref")).getId();
        Long otherMember = memberRepository.save(Member.create("base-menus-2", "hash", "옆", "010-0000-0001")).getId();
        otherStoreId = storeRepository.save(Store.create(otherMember, "1230000098", "옆카페", "옆", LocalDate.of(2023, 1, 1))).getId();
        otherStorePosId = integrationRepository.save(Integration.connect(otherStoreId, IntegrationProvider.TOSS_PLACE, "TP-BASE-3", "test/ref")).getId();

        americanoId = menuRepository.save(Menu.create(storeId, "아메리카노", "커피", new BigDecimal("4500"), MenuSource.POS)).getId();
        latteId = menuRepository.save(Menu.create(storeId, "카페라떼", "커피", new BigDecimal("5000"), MenuSource.POS)).getId();
        shotId = menuRepository.save(Menu.createOption(storeId, americanoId, "샷 추가", new BigDecimal("500"), MenuSource.POS)).getId();

        mappingRepository.saveAll(List.of(
                mapped(storeId, posId, "M001", "", americanoId),       // 기본 메뉴 연결
                mapped(storeId, posId, "M001", "O001", shotId),        // 같은 코드의 옵션 연결: 세지 않는다
                mapped(storeId, posId, "M002", "", latteId),
                excluded(storeId, posId, "M003"),                      // 제외
                PosMenuMapping.unmapped(storeId, posId, "M004", "", "미연결"),
                mapped(storeId, posId, "M005", "", shotId),            // (잘못된 데이터) 기본 메뉴 행이 옵션 메뉴를 가리킴
                mapped(storeId, otherPosId, "M002", "", americanoId),  // 다른 POS 연동에서는 같은 코드가 다른 메뉴
                mapped(otherStoreId, otherStorePosId, "M001", "", americanoId)));
    }

    @Test
    void 지금_기본_메뉴_연결만_돌려준다() {
        assertThat(menuService.resolveBaseMenus(storeId, posId, List.of("M001", "M002", "M003", "M004", "M005", "M999")))
                .containsOnlyKeys("M001", "M002")
                .containsEntry("M001", americanoId)
                .containsEntry("M002", latteId);
    }

    @Test
    void 연동마다_따로_찾는다() {
        assertThat(menuService.resolveBaseMenus(storeId, otherPosId, List.of("M001", "M002")))
                .containsOnlyKeys("M002").containsEntry("M002", americanoId);
    }

    @Test
    void 다른_매장의_연동이나_메뉴는_나오지_않는다() {
        assertThat(menuService.resolveBaseMenus(storeId, otherStorePosId, List.of("M001"))).isEmpty();   // 연동이 다른 매장 것
        assertThat(menuService.resolveBaseMenus(otherStoreId, otherStorePosId, List.of("M001"))).isEmpty(); // 연결된 메뉴가 다른 매장 것
    }

    @Test
    void 빈_목록_중복_null_은_그대로_받는다() {
        assertThat(menuService.resolveBaseMenus(storeId, posId, List.of())).isEmpty();
        assertThat(menuService.resolveBaseMenus(storeId, posId, Arrays.asList("M001", "M001", null)))
                .containsOnlyKeys("M001");
    }

    @Test
    void 판매_중지한_메뉴도_연결돼_있으면_넣는다() {
        menuRepository.findById(latteId).orElseThrow().changeSaleStatus(com.nansogong.model.MenuSaleStatus.INACTIVE);
        assertThat(menuService.resolveBaseMenus(storeId, posId, List.of("M002"))).containsEntry("M002", latteId);
    }

    private static PosMenuMapping mapped(Long store, Long integration, String menuCode, String optionCode, Long menuId) {
        PosMenuMapping m = PosMenuMapping.unmapped(store, integration, menuCode, optionCode, menuCode + optionCode);
        m.mapTo(menuId);
        return m;
    }

    private static PosMenuMapping excluded(Long store, Long integration, String menuCode) {
        PosMenuMapping m = PosMenuMapping.unmapped(store, integration, menuCode, "", menuCode);
        m.exclude();
        return m;
    }
}
