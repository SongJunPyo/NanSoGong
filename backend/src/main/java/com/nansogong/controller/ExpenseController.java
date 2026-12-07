package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.*;
import com.nansogong.model.ExpenseCategory;
import com.nansogong.model.ExpenseStatus;
import com.nansogong.service.ExpenseService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/stores/{storeId}/sales/expenses")
@RequiredArgsConstructor
@Tag(name = "운영 비용", description = "비용 등록·관리와 월별 입력 확인")
public class ExpenseController {
    private final ExpenseService expenses;

    @PostMapping
    @Operation(summary = "수동 비용 등록", description = "같은 입력을 재시도할 때는 같은 Idempotency-Key를 사용합니다.")
    public ResponseEntity<ExpenseResponse> create(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody ExpenseCreateRequest request) {
        ExpenseWriteResult result = expenses.create(LoginMember.id(jwt), storeId, key, request);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.expense());
    }
    @GetMapping
    @Operation(summary = "기간별 비용 목록", description = "적용 기간이 겹치는 비용을 조회합니다. 기본 20개, 최대 100개입니다.")
    public Page<ExpenseResponse> list(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) ExpenseCategory category, @RequestParam(required = false) ExpenseStatus status,
            @PageableDefault(size = 20) Pageable pageable) {
        return expenses.list(LoginMember.id(jwt), storeId, from, to, category, status, pageable);
    }
    @GetMapping("/{expenseId}")
    public ExpenseResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long expenseId) {
        return expenses.get(LoginMember.id(jwt), storeId, expenseId);
    }
    @PutMapping("/{expenseId}")
    public ExpenseResponse update(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @PathVariable Long expenseId, @Valid @RequestBody ExpenseCreateRequest request) {
        return expenses.update(LoginMember.id(jwt), storeId, expenseId, request);
    }
    @PatchMapping("/{expenseId}/status")
    @Operation(summary = "비용 반영·제외 확인")
    public ExpenseResponse status(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @PathVariable Long expenseId, @Valid @RequestBody ExpenseStatusRequest request) {
        return expenses.changeStatus(LoginMember.id(jwt), storeId, expenseId, request);
    }
    @GetMapping("/{expenseId}/duplicate-candidates")
    public Page<ExpenseResponse> candidates(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @PathVariable Long expenseId, @PageableDefault(size = 20) Pageable pageable) {
        return expenses.duplicateCandidates(LoginMember.id(jwt), storeId, expenseId, pageable);
    }
    @PostMapping("/{expenseId}/duplicate-resolutions")
    public ExpenseResponse resolve(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @PathVariable Long expenseId, @Valid @RequestBody ExpenseDuplicateResolutionRequest request) {
        return expenses.resolveDuplicate(LoginMember.id(jwt), storeId, expenseId, request);
    }
    @PutMapping("/{expenseId}/bank-transaction")
    public ExpenseResponse link(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @PathVariable Long expenseId, @Valid @RequestBody ExpenseBankLinkRequest request) {
        return expenses.linkBank(LoginMember.id(jwt), storeId, expenseId, request);
    }
    @GetMapping("/bank-transactions")
    public Page<ExpenseBankTransactionResponse> banks(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @PageableDefault(size = 20) Pageable pageable) {
        return expenses.bankTransactions(LoginMember.id(jwt), storeId, from, to, pageable);
    }
    @PatchMapping("/bank-transactions/{bankId}/category")
    public ExpenseBankTransactionResponse classify(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @PathVariable Long bankId, @Valid @RequestBody ExpenseBankCategoryRequest request) {
        return expenses.classifyBank(LoginMember.id(jwt), storeId, bankId, request);
    }
    @PostMapping("/bank-transactions/{bankId}/expenses")
    public ResponseEntity<ExpenseResponse> fromBank(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @PathVariable Long bankId, @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody ExpenseBankCreateRequest request) {
        ExpenseWriteResult result = expenses.createFromBank(LoginMember.id(jwt), storeId, bankId, key, request);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.expense());
    }
    @PutMapping("/{expenseId}/payroll-replacements")
    public List<ExpenseResponse> replacePayroll(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @PathVariable Long expenseId, @Valid @RequestBody ExpensePayrollSplitRequest request) {
        return expenses.splitPayroll(LoginMember.id(jwt), storeId, expenseId, request);
    }
    @GetMapping("/confirmations")
    public ExpenseConfirmationMonthResponse confirmations(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @RequestParam int year, @RequestParam int month) {
        return new ExpenseConfirmationMonthResponse(storeId, year, month, expenses.confirmations(LoginMember.id(jwt), storeId, year, month));
    }
    @PutMapping("/confirmations/{year}/{month}/{category}")
    public ExpenseConfirmationResponse confirm(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @PathVariable int year, @PathVariable int month, @PathVariable ExpenseCategory category,
            @Valid @RequestBody ExpenseConfirmationRequest request) {
        return expenses.confirmMonth(LoginMember.id(jwt), storeId, year, month, category, request);
    }
    @GetMapping("/period")
    @Operation(summary = "분석·캘린더용 비용 원본과 확인 상태", description = "반영 비용의 원본 금액·기간·배분 방식과 미확인 항목을 반환합니다.")
    public ExpensePeriodResponse period(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return expenses.getPeriod(LoginMember.id(jwt), storeId, from, to);
    }
}
