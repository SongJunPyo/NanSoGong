package com.nansogong.common;

import org.springframework.security.oauth2.jwt.Jwt;

/** 로그인한 회원 번호. 사용자 토큰(JWT)의 subject 에 회원 번호가 들어 있다. 컨트롤러는 모두 이 함수로 얻는다. */
public final class LoginMember {

    private LoginMember() {
    }

    public static Long id(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());
    }
}
