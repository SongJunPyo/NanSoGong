package com.nansogong.dto;

/**
 * MenuService.findPosTargets 결과: POS 메뉴 연결에서 쓰는 앱 메뉴 정보.
 *
 * @param parentMenuId 옵션이면 기본 메뉴 번호, 기본 메뉴면 null
 * @param hasRecipe    지금 레시피(valid_to 없음)가 한 줄이라도 있으면 true. 기본 메뉴는 레시피가 없으면 차감되지 않는다
 * @param deleted      삭제된 메뉴(또는 삭제된 메뉴의 옵션)인지. 새로 연결할 수 없다
 */
public record MenuPosTarget(Long menuId, String name, Long parentMenuId, boolean hasRecipe, boolean deleted) {

    public boolean isOption() {
        return parentMenuId != null;
    }
}
