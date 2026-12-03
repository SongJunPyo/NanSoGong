package com.nansogong.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 메뉴와 옵션 (menu 표). 옵션은 parent_menu_id 로 기본 메뉴 하나에 붙는다.
 * 기본 메뉴의 삭제는 행을 지우지 않고 deleted_at 만 남긴다 (지난 판매 · 레시피 · POS 연결이 이 메뉴를 가리킨다). 옵션은 INACTIVE 로 끈다.
 */
@Entity
@Table(name = "menu")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Menu {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "menu_id")
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(length = 50)
    private String category;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal price;

    @Column(length = 50)
    private String spec;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private MenuSaleStatus saleStatus;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private MenuSource source;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private MenuType menuType;

    private Long parentMenuId;

    private Short seasonStartMonth;     // SMALLINT

    private Short seasonEndMonth;

    /** 하루 예상 판매량 (개 · 잔). 예측 없는 신메뉴의 재고 부족 기준에 쓴다 (#327 후속). null 이면 모름 */
    private Integer expectedDailySales;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, columnDefinition = "varchar(10)[]")
    private List<String> sizes = new ArrayList<>();

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, columnDefinition = "varchar(10)[]")
    private List<String> temperatures = new ArrayList<>();

    private Instant deletedAt;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(nullable = false)
    private Instant updatedAt;

    /** 기본 메뉴 등록 */
    public static Menu create(Long storeId, String name, String category, BigDecimal price, MenuSource source) {
        Menu menu = new Menu();
        menu.storeId = storeId;
        menu.name = name;
        menu.category = category;
        menu.price = price;
        menu.source = source;
        menu.saleStatus = MenuSaleStatus.ON_SALE;
        menu.menuType = MenuType.MENU;
        return menu;
    }

    /** 옵션 등록 (parent 는 같은 매장의 기본 메뉴여야 한다: 서비스에서 확인) */
    public static Menu createOption(Long storeId, Long parentMenuId, String name, BigDecimal price, MenuSource source) {
        Menu option = create(storeId, name, null, price, source);
        option.menuType = MenuType.OPTION;
        option.parentMenuId = parentMenuId;
        return option;
    }

    /** 이름 · 카테고리 · 가격 · 규격 수정 */
    public void update(String name, String category, BigDecimal price, String spec) {
        this.name = name;
        this.category = category;
        this.price = price;
        this.spec = spec;
    }

    /** 옵션 이름 · 가격 수정. 옵션은 카테고리 · 규격이 없고 0원도 된다 (서비스에서 옵션인지 확인) */
    public void updateOption(String name, BigDecimal price) {
        this.name = name;
        this.price = price;
    }

    /** 판매중 / 품절 / 비활성. 메뉴는 지우지 않고 INACTIVE 로 둔다 (지난 매출이 이 메뉴를 가리키고 있어서) */
    public void changeSaleStatus(MenuSaleStatus saleStatus) {
        this.saleStatus = saleStatus;
    }

    /** 하루 예상 판매량을 바꾼다. null 이면 지운다. 값 검사는 요청 DTO 에서 한다 */
    public void changeExpectedDailySales(Integer expectedDailySales) {
        this.expectedDailySales = expectedDailySales;
    }

    /** 시즌 판매 기간 (시작 · 종료 월). 시즌 메뉴가 아니면 둘 다 null. 값 검사는 서비스에서 한다 */
    public void changeSeason(Integer startMonth, Integer endMonth) {
        this.seasonStartMonth = startMonth == null ? null : startMonth.shortValue();
        this.seasonEndMonth = endMonth == null ? null : endMonth.shortValue();
    }

    public Integer getSeasonStartMonth() {
        return seasonStartMonth == null ? null : seasonStartMonth.intValue();
    }

    public Integer getSeasonEndMonth() {
        return seasonEndMonth == null ? null : seasonEndMonth.intValue();
    }

    /** 시즌 메뉴면 그 달(1~12)이 판매 기간 안인지. 시즌 메뉴가 아니면 항상 true. 12월~4월처럼 해를 넘길 수 있다 */
    public boolean isInSeason(int month) {
        if (seasonStartMonth == null) {
            return true;
        }
        int from = seasonStartMonth, to = seasonEndMonth;
        return from <= to ? month >= from && month <= to : month >= from || month <= to;
    }

    /** 판매 사이즈 · 지원 온도 (영어 코드). 같은 값은 서비스에서 한 번만 넘긴다 */
    public void changeVariants(List<String> sizes, List<String> temperatures) {
        this.sizes = new ArrayList<>(sizes);
        this.temperatures = new ArrayList<>(temperatures);
    }

    /** 삭제 (이미 삭제됐으면 처음 삭제 시각을 그대로 둔다) */
    public void delete(Instant now) {
        if (deletedAt == null) {
            deletedAt = now;
        }
    }

    public void restore() {
        deletedAt = null;
    }

    public boolean isDeleted() {
        return deletedAt != null;
    }

    public boolean isOption() {
        return menuType == MenuType.OPTION;
    }

    /**
     * 운영 중인 메뉴인지: 삭제되지 않았고 판매 중지(INACTIVE)가 아니다. 품절(SOLD_OUT)은 운영 중이다 (#274).
     * 재고 운영 기준 · 수요예측 대상 · AI 맥락이 같은 기준을 쓴다 (MenuRepository.findOperatingBaseMenus)
     */
    public boolean isOperating() {
        return !isDeleted() && saleStatus != MenuSaleStatus.INACTIVE;
    }
}
