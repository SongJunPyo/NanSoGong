package com.nansogong.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PosMenuClientTest {

    @Test
    void 옵션_코드는_그룹_선택지이고_구분자가_든_이름끼리_겹치지_않는다() {
        assertThat(PosMenuClient.optionCode(" 온도 ", " ICE ")).isEqualTo("온도:ICE");
        assertThat(PosMenuClient.optionCode("추가:샷", "더블")).isEqualTo("추가\\:샷:더블");
        assertThat(PosMenuClient.optionCode("추가", "샷:더블")).isEqualTo("추가:샷\\:더블");
        assertThat(PosMenuClient.optionCode("a\\", ":b")).isNotEqualTo(PosMenuClient.optionCode("a", "\\:b"));
    }

    @Test
    void 그룹이나_선택지_이름이_없으면_옵션_코드를_만들지_않는다() {
        assertThatThrownBy(() -> PosMenuClient.optionCode(null, "ICE")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PosMenuClient.optionCode(" ", "ICE")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PosMenuClient.optionCode("온도", "")).isInstanceOf(IllegalArgumentException.class);
    }
}
