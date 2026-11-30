package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.AuthSessionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.*;
import java.time.LocalDate;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

/** Swagger UI/OpenAPI와 실제 HTTP + 서명된 JWT + 테스트 DB 흐름. 외부 금융 API는 호출하지 않는다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"app.inventory.deduct-job-enabled=false"})
@Import(TestcontainersConfig.class)
class ExpenseHttpFlowTest {
    @Value("${local.server.port}") int port;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired AuthSessionService sessions;
    private static final JsonMapper JSON=JsonMapper.builder().build();

    @Test void swaggerAndRealHttpExpenseRegistration() throws Exception {
        HttpClient client=HttpClient.newHttpClient();
        String base="http://localhost:"+port;
        var ui=client.send(HttpRequest.newBuilder(URI.create(base+"/swagger-ui/index.html")).GET().build(),HttpResponse.BodyHandlers.ofString());
        assertThat(ui.statusCode()).isEqualTo(200);
        assertThat(ui.body()).contains("Swagger UI");
        var docs=client.send(HttpRequest.newBuilder(URI.create(base+"/v3/api-docs")).GET().build(),HttpResponse.BodyHandlers.ofString());
        assertThat(docs.statusCode()).isEqualTo(200);
        var paths=JSON.readTree(docs.body()).path("paths");
        assertThat(paths.has("/api/stores/{storeId}/sales/expenses")).isTrue();
        assertThat(paths.has("/api/stores/{storeId}/sales/expenses/confirmations/{year}/{month}/{category}")).isTrue();
        Member member=members.saveAndFlush(Member.create("h"+UUID.randomUUID().toString().substring(0,20),"test-hash","HTTP테스트","01000000000"));
        Store store=stores.saveAndFlush(Store.create(member.getId(),"%09d7".formatted(member.getId()),"HTTP카페","HTTP테스트",LocalDate.of(2026,1,1)));
        String token=sessions.create(member,false).access().accessToken();
        String url=base+"/api/stores/"+store.getId()+"/sales/expenses";
        String body=JSON.writeValueAsString(java.util.Map.of("category","RENT","amount",1500000,"periodStart","2026-11-01","periodEnd","2026-11-30","allocation","EVEN"));
        var created=client.send(HttpRequest.newBuilder(URI.create(url)).header("Authorization","Bearer "+token)
                .header("Content-Type","application/json").header("Idempotency-Key","http-create")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
        assertThat(created.statusCode()).isEqualTo(201);
        long id=JSON.readTree(created.body()).path("expenseId").asLong();
        var saved=client.send(HttpRequest.newBuilder(URI.create(url+"/"+id)).header("Authorization","Bearer "+token).GET().build(),HttpResponse.BodyHandlers.ofString());
        assertThat(saved.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(saved.body()).path("amount").asDecimal()).isEqualByComparingTo("1500000");
    }
}
