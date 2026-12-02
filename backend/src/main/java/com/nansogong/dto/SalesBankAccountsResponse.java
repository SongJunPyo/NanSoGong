package com.nansogong.dto;

import org.springframework.data.domain.Page;
import java.util.List;

public record SalesBankAccountsResponse(String source, Page<SalesBankAccountResponse> accounts,
                                        List<IntegrationConnectionResponse> connections) {}
