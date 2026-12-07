package com.nansogong;

import com.nansogong.common.AppProperties;
import com.nansogong.service.AuthCookieService;
import com.nansogong.service.AuthSessionService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Instant;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuthCookiePolicyTest {
    @Test void crossSiteHttpsCookiesAndDeletionKeepSecureHttpOnlyPathAndSameSite() {
        var cookies=new AuthCookieService(props(true,"None"));
        var created=new MockHttpServletResponse();
        cookies.write(created,new AuthSessionService.IssuedSession(null,"test-only-cookie",Instant.now().plusSeconds(1209600),true));
        assertThat(created.getHeaders("Set-Cookie")).last().asString().contains("Secure","HttpOnly","SameSite=None","Partitioned","Path=/api/auth","Max-Age=").doesNotContain("Domain=");
        var deleted=new MockHttpServletResponse();cookies.clear(deleted);
        assertThat(deleted.getHeaders("Set-Cookie")).last().asString().contains("Secure","HttpOnly","SameSite=None","Partitioned","Path=/api/auth","Max-Age=0");
    }
    // #562 Lax 로 발급된 예전 쿠키가 남으면 둘 다 전송되어 갱신이 거절된다 → 새 쿠키 앞에서 지운다 (뒤에 두면 Partitioned 를 모르는 브라우저에서 새 쿠키가 지워진다)
    @Test void partitionedCookieFirstExpiresTheUnpartitionedOneWithTheSameName() {
        var cookies=new AuthCookieService(props(true,"None"));
        var created=new MockHttpServletResponse();
        cookies.write(created,new AuthSessionService.IssuedSession(null,"test-only-cookie",Instant.now().plusSeconds(1209600),true));
        var headers=created.getHeaders("Set-Cookie");
        assertThat(headers).hasSize(2);
        assertThat(headers.get(0)).startsWith(AuthCookieService.NAME+"=;").contains("Path=/api/auth","Max-Age=0","Secure").doesNotContain("Partitioned");
        assertThat(headers.get(1)).startsWith(AuthCookieService.NAME+"=test-only-cookie").contains("Partitioned");
        var deleted=new MockHttpServletResponse();cookies.clear(deleted);
        assertThat(deleted.getHeaders("Set-Cookie")).hasSize(2).allSatisfy(header->assertThat(header).contains("Max-Age=0"));
    }
    @Test void sameSiteLaxKeepsASingleUnpartitionedCookie() {
        var cookies=new AuthCookieService(props(true,"Lax"));
        var created=new MockHttpServletResponse();
        cookies.write(created,new AuthSessionService.IssuedSession(null,"test-only-cookie",Instant.now().plusSeconds(1209600),true));
        assertThat(created.getHeaders("Set-Cookie")).singleElement().asString().contains("SameSite=Lax").doesNotContain("Partitioned");
        var deleted=new MockHttpServletResponse();cookies.clear(deleted);
        assertThat(deleted.getHeaders("Set-Cookie")).singleElement().asString().doesNotContain("Partitioned");
    }
    @Test void refusesInsecureSameSiteNoneAndUnknownCookiePolicy() {
        assertThatThrownBy(()->new AppProperties.Session(false,"None")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new AppProperties.Session(true,"unknown")).isInstanceOf(IllegalArgumentException.class);
    }
    private static AppProperties props(boolean secure, String sameSite) {
        var props=mock(AppProperties.class);
        when(props.session()).thenReturn(new AppProperties.Session(secure,sameSite));
        return props;
    }
}
