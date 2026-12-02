package com.nansogong.service;

import com.nansogong.dto.SalesFinanceGuidanceResponse.Candidate;
import com.nansogong.dto.SalesFinanceGuidanceResponse.Evidence;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/** 공식 설명을 수동 확인한 목록이다. 실시간 상품 조회·신용 심사를 수행하지 않는다. */
@Service
public class SalesFinanceProductCatalog {
    private static final LocalDate CHECKED_ON = LocalDate.of(2026, 12, 3);
    private static final String DETAIL = "https://spot.wooribank.com/pot/Dream?withyou=POLON0052&cc=c010528%3Ac010531%3Bc012425%3Ac012399&PRD_YN=Y&PRD_CD=";
    private record Product(String id, String name, String purpose, String summary, List<String> conditions) {}
    private static final List<Product> PRODUCTS = List.of(
            new Product("P020006667", "우리 사장님 대출", "OPERATING", "개인사업자의 사업 운영에 필요한 자금을 살펴보는 상품이에요.",
                    List.of("개인사업자 해당 여부", "우리은행 내부 신용평가와 상환 능력")),
            new Product("P020006763", "우리 사장님 인테리어론", "INTERIOR", "매장 공사 용도의 비용을 살펴보는 상품이에요.",
                    List.of("공사 계약 및 선급금 납부 여부", "신용평가와 취급 대상 업종 등 나머지 조건")),
            new Product("P020006795", "우리 사장님 대출(갈아타기)", "REFINANCE", "기존 사업자 대출을 다른 대출로 옮기는 용도의 상품이에요.",
                    List.of("타 금융기관의 개인사업자 무담보 신용대출 및 12개월 이상 이용 여부", "사업기간·신고소득·신용평가 등 나머지 조건")));

    public List<Candidate> candidates(String purpose, String prerequisite, Evidence evidence) {
        if ("NOT_MET".equals(prerequisite)) return List.of();
        return PRODUCTS.stream().filter(product -> product.purpose().equals(purpose)).map(product -> {
            List<String> unknown = new ArrayList<>(product.conditions());
            // MET은 사용자가 선택한 시연 조건일 뿐 은행이 자격을 확인했다는 뜻이 아니다.
            unknown.add("실제 가입 가능 여부·금리·개인 한도·실행 가능 시점은 은행 확인 필요");
            return new Candidate(product.id(), product.name(), product.purpose(), product.summary(), evidence,
                    List.copyOf(unknown), DETAIL + product.id(), CHECKED_ON);
        }).toList();
    }
}
