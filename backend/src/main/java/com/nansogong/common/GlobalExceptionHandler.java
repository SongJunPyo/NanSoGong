package com.nansogong.common;

import com.nansogong.dto.ErrorResponse;
import com.nansogong.dto.CouponValidateResponse;
import com.nansogong.controller.*;
import com.nansogong.exception.*;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.TransientDataAccessException;
import com.nansogong.exception.BusinessException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/**
 * {@link BusinessException} 을 {@link ErrorResponse}({@code code}, {@code message}) 로 응답하는 공용 변환기 (backend.md 예외).
 * <p>
 * 업무 예외는 {@code BusinessException} 을 상속해 상태 · 코드 · 문구를 직접 정한다.
 * <p>
 * <b>{@code BusinessException} 만 받고, {@code @Order} 로 맨 앞에 선다.</b> Spring 은 {@code @ExceptionHandler} 를
 * advice 단위로 찾아 <b>맞는 메서드가 있는 첫 advice</b> 를 쓴다 (메서드 구체성은 advice 경계를 넘지 않는다).
 * {@code BusinessException} 은 {@code ResponseStatusException} 의 하위라, 맨 앞에 서지 않으면 도메인별 변환기
 * ({@code @RestControllerAdvice(assignableTypes = …)}) 의 {@code ResponseStatusException} 핸들러가 먼저 잡아
 * 예외가 들고 온 코드 대신 그 변환기의 코드로 응답한다.
 * <p>
 * 맨 앞에 서도 기존 응답은 바뀌지 않는다. 여기에 맞는 메서드가 없는 예외는 다음 advice 로 넘어가기 때문이다.
 * <p>
 * 기존 도메인별 입력 · 저장소 오류는 아래의 범위 제한된 advice 에서 처리한다.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 업무 예외. 예외가 들고 온 코드 · 문구를 그대로 응답한다 */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResponse> business(BusinessException exception) {
        String message = StringUtils.hasText(exception.getReason()) ? exception.getReason() : "요청을 처리할 수 없어요";
        return ResponseEntity.status(exception.getStatusCode()).body(new ErrorResponse(exception.getCode(), message));
    }

    /** 기존 API의 도메인별 오류 계약을 한곳에서 유지한다. 범위를 제한해 다른 컨트롤러의 응답은 바꾸지 않는다. */
    @Slf4j
    @Order(Ordered.HIGHEST_PRECEDENCE + 1)
    @RestControllerAdvice(assignableTypes = {
            AgentAnalysisController.class, AuthController.class, AuthPasswordResetController.class,
            AuthPhoneVerificationController.class, CouponManageController.class, CouponPerformanceController.class,
            CouponPosSyncController.class, CouponSettingsController.class, CouponSuggestController.class,
            ExpenseController.class, HomeEventController.class, HomeHolidayController.class, HomeReadController.class,
            IntegrationController.class, InventoryItemController.class, InventoryStockController.class,
            MemberController.class, MemberLockController.class, MenuAnalysisController.class, MenuController.class,
            MenuCostController.class, MenuImproveController.class, MenuSearchTrendController.class,
            MenuSuggestController.class, PosMenuMappingController.class, PosPluginCouponController.class,
            PurchaseOrderController.class, PurchaseSuggestController.class, PurchaseSupplierController.class,
            RecipeController.class, RecipeDraftController.class, SalesBankAccountController.class,
            SalesCashflowController.class, SalesCostController.class, SalesForecastController.class,
            SalesProfitController.class, SalesSummaryController.class, StoreController.class, WeatherController.class
    })
    public static class Legacy {
        private static final String INVALID = "입력값을 확인해 주세요";
        private static final String PERIOD = "기간(from · to)을 YYYY-MM-DD 형식으로 넣어 주세요";
        private static final String RETRY = "잠시 후 다시 시도해 주세요";
        private static final String INTERNAL = "요청을 처리하지 못했어요. 잠시 후 다시 시도해 주세요";

        @ExceptionHandler(Exception.class)
        public ResponseEntity<?> handle(Exception exception, HttpServletRequest request) throws Exception {
            String domain = domain(request);
            if (domain == null) throw exception;
            if ("COUPON".equals(domain) && exception instanceof CouponEditRejectedException rejected) {
                return ResponseEntity.status(rejected.getStatusCode())
                        .body(new Rejected(rejected.getCode(), rejected.getReason(), rejected.getValidation()));
            }
            if (exception instanceof ResponseStatusException status) return status(domain, status);
            if (exception instanceof MethodArgumentNotValidException invalid) {
                ResponseEntity<ErrorResponse> response = validation(domain, invalid, request);
                if (response != null) return response;
            }
            if (exception instanceof HttpMessageNotReadableException || exception instanceof MethodArgumentTypeMismatchException
                    || exception instanceof ServletRequestBindingException) {
                ResponseEntity<ErrorResponse> response = input(domain, exception, request);
                if (response != null) return response;
            }
            if (exception instanceof DataIntegrityViolationException) {
                ResponseEntity<ErrorResponse> response = conflict(domain, (DataIntegrityViolationException) exception);
                if (response != null) return response;
            }
            if (exception instanceof DataAccessException || exception instanceof CannotCreateTransactionException) {
                ResponseEntity<ErrorResponse> response = unavailable(domain, exception);
                if (response != null) return response;
            }
            ResponseEntity<ErrorResponse> response = unexpected(domain, exception);
            if (response != null) return response;
            throw exception;
        }

        /** 컨트롤러 → 도메인. {@code assignableTypes} 와 같은 목록이어야 한다 (GlobalExceptionHandlerLegacyTest 가 검사) */
        static final Map<Class<?>, String> DOMAINS = Map.ofEntries(
                Map.entry(AuthController.class, "AUTH"), Map.entry(AuthPhoneVerificationController.class, "AUTH"),
                Map.entry(AuthPasswordResetController.class, "AUTH"), Map.entry(MemberController.class, "AUTH"),
                Map.entry(MemberLockController.class, "AUTH"), Map.entry(StoreController.class, "AUTH"),
                Map.entry(AgentAnalysisController.class, "AGENT"),
                Map.entry(CouponPerformanceController.class, "COUPON_PERFORMANCE"),
                Map.entry(CouponSettingsController.class, "COUPON"), Map.entry(CouponSuggestController.class, "COUPON"),
                Map.entry(CouponPosSyncController.class, "COUPON"), Map.entry(PosPluginCouponController.class, "COUPON"),
                Map.entry(CouponManageController.class, "COUPON"),
                Map.entry(ExpenseController.class, "EXPENSE"),
                Map.entry(HomeEventController.class, "HOME_EVENT"),
                Map.entry(HomeHolidayController.class, "HOME_HOLIDAY"),
                Map.entry(HomeReadController.class, "HOME_READ"),
                Map.entry(IntegrationController.class, "INTEGRATION"), Map.entry(PosMenuMappingController.class, "INTEGRATION"),
                Map.entry(InventoryItemController.class, "INVENTORY"), Map.entry(InventoryStockController.class, "INVENTORY"),
                Map.entry(MenuAnalysisController.class, "MENU_ANALYSIS"),
                Map.entry(MenuSearchTrendController.class, "MENU_TREND"),
                Map.entry(MenuController.class, "MENU"), Map.entry(RecipeController.class, "MENU"),
                Map.entry(MenuCostController.class, "MENU"), Map.entry(RecipeDraftController.class, "MENU"),
                Map.entry(MenuSuggestController.class, "MENU"), Map.entry(MenuImproveController.class, "MENU"),
                Map.entry(PurchaseOrderController.class, "PURCHASE"), Map.entry(PurchaseSupplierController.class, "PURCHASE"),
                Map.entry(PurchaseSuggestController.class, "PURCHASE"),
                Map.entry(SalesCostController.class, "SALES_COST"), Map.entry(SalesProfitController.class, "SALES_COST"),
                Map.entry(SalesSummaryController.class, "SALES"), Map.entry(SalesCashflowController.class, "SALES"),
                Map.entry(SalesForecastController.class, "SALES"), Map.entry(SalesBankAccountController.class, "SALES"),
                Map.entry(WeatherController.class, "WEATHER"));

        /** 로그에 쓰는 도메인 이름 (예전 도메인별 변환기의 로그 문구) */
        private static final Map<String, String> LOG_NAMES = Map.of(
                "AGENT", "매출 AI 분석",
                "INVENTORY", "재고",
                "PURCHASE", "발주",
                "MENU_ANALYSIS", "메뉴 분석",
                "SALES", "매출 · 입출금 조회",
                "SALES_COST", "원가율 · 비용 구성 · 예상 이익",
                "COUPON_PERFORMANCE", "쿠폰 성과 조회");

        private static String domain(HttpServletRequest request) {
            Object handler = request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE);
            if (!(handler instanceof HandlerMethod method)) return null;
            return DOMAINS.get(method.getBeanType());
        }

        private static ResponseEntity<ErrorResponse> status(String domain, ResponseStatusException error) {
            int status = error.getStatusCode().value();
            String code = switch (domain) {
                case "AUTH" -> switch (status) {
                    case 400 -> "INVALID_REQUEST"; case 401 -> "UNAUTHORIZED"; case 403 -> "FORBIDDEN";
                    case 404 -> "NOT_FOUND"; case 409 -> "CONFLICT"; case 429 -> "RATE_LIMITED";
                    case 502 -> "NTS_INVALID_RESPONSE"; default -> "UNAVAILABLE";
                };
                case "COUPON" -> error instanceof CouponException coupon ? coupon.getCode() : switch (status) {
                    case 403 -> "FORBIDDEN"; case 404 -> "NOT_FOUND"; case 409 -> "CONFLICT";
                    default -> "COUPON_REQUEST_FAILED";
                };
                case "COUPON_PERFORMANCE" -> error instanceof CouponException coupon ? coupon.getCode() : switch (status) {
                    case 403 -> "FORBIDDEN"; case 404 -> "COUPON_NOT_FOUND"; default -> "COUPON_INVALID_REQUEST";
                };
                case "EXPENSE" -> error instanceof ExpenseException expense ? expense.getCode() : switch (status) {
                    case 403 -> "FORBIDDEN"; case 404 -> "NOT_FOUND"; default -> "EXPENSE_REQUEST_FAILED";
                };
                case "HOME_EVENT" -> error instanceof HomeEventLookupException event ? event.getCode()
                        : status == 403 ? "FORBIDDEN" : "REQUEST_FAILED";
                case "HOME_HOLIDAY" -> error instanceof HomeHolidayLookupException holiday ? holiday.getCode()
                        : status == 403 ? "FORBIDDEN" : "HOLIDAY_UNAVAILABLE";
                case "HOME_READ" -> error instanceof HomeReadException home ? home.getCode()
                        : status == 403 ? "FORBIDDEN" : "HOME_UNAVAILABLE";
                case "MENU_ANALYSIS" -> error instanceof MenuAnalysisException analysis ? analysis.getCode()
                        : basicCode(status, false, false);
                case "MENU_TREND" -> error instanceof MenuSearchTrendException trend ? trend.getCode()
                        : status == 403 ? "FORBIDDEN" : "NAVER_TREND_UNAVAILABLE";
                case "WEATHER" -> error instanceof WeatherLookupException weather ? weather.getCode()
                        : status == 403 ? "FORBIDDEN" : "WEATHER_UNAVAILABLE";
                case "AGENT", "SALES", "SALES_COST" -> basicCode(status, false, false);
                case "INVENTORY", "PURCHASE" -> basicCode(status, true, false);
                case "MENU" -> basicCode(status, true, true);
                case "INTEGRATION" -> status == 502 ? "BAD_GATEWAY" : basicCode(status, true, true);
                default -> "REQUEST_FAILED";
            };
            String message = "HOME_READ".equals(domain) && !(error instanceof HomeReadException)
                    ? status == 403 ? "내 매장 정보만 조회할 수 있어요" : "홈 정보를 불러올 수 없어요"
                    : switch (domain) {
                        case "HOME_EVENT", "HOME_HOLIDAY", "WEATHER", "MENU_TREND", "AUTH" -> error.getReason();
                        default -> StringUtils.hasText(error.getReason()) ? error.getReason() : "요청을 처리할 수 없어요";
                    };
            var builder = ResponseEntity.status(error.getStatusCode());
            if ("AUTH".equals(domain)) builder.headers(error.getHeaders());
            return builder.body(new ErrorResponse(code, message));
        }

        private static String basicCode(int status, boolean conflict, boolean unavailable) {
            return switch (status) {
                case 400 -> "INVALID_REQUEST"; case 403 -> "FORBIDDEN"; case 404 -> "NOT_FOUND";
                case 409 -> conflict ? "CONFLICT" : "REQUEST_FAILED";
                case 503 -> unavailable ? "UNAVAILABLE" : "REQUEST_FAILED";
                default -> "REQUEST_FAILED";
            };
        }

        private static ResponseEntity<ErrorResponse> validation(String domain, MethodArgumentNotValidException error,
                                                                 HttpServletRequest request) {
            var field = error.getBindingResult().getFieldError();
            String name = field == null ? null : field.getField();
            return switch (domain) {
                case "AUTH" -> bad("INVALID_REQUEST", field == null ? INVALID : field.getDefaultMessage());
                case "AGENT" -> bad("INVALID_REQUEST", agentInput(request));
                case "COUPON" -> bad(couponInputCode(request), INVALID + (name == null ? "" : ": " + name));
                case "EXPENSE" -> bad("EXPENSE_INVALID_REQUEST", INVALID + (name == null ? "" : ": " + name));
                case "INVENTORY", "PURCHASE", "MENU" -> bad("INVALID_REQUEST", INVALID + (name == null ? "" : ": " + name));
                case "INTEGRATION" -> bad("INVALID_REQUEST", INVALID);
                case "MENU_TREND" -> bad("INVALID_REQUEST", "조회 날짜·단위·검색어 묶음을 확인해 주세요");
                case "SALES" -> bad("INVALID_REQUEST", "요청 본문과 입력값을 확인해 주세요");
                default -> null;
            };
        }

        private static ResponseEntity<ErrorResponse> input(String domain, Exception error, HttpServletRequest request) {
            boolean readable = error instanceof HttpMessageNotReadableException;
            boolean mismatch = error instanceof MethodArgumentTypeMismatchException;
            boolean binding = error instanceof ServletRequestBindingException;
            return switch (domain) {
                case "AUTH" -> readable || mismatch ? bad("INVALID_REQUEST", INVALID) : null;
                case "AGENT" -> bad("INVALID_REQUEST", agentInput(request));
                case "COUPON" -> readable || mismatch || error instanceof MissingRequestHeaderException
                        ? bad(couponInputCode(request), "목표 · 금액 · 날짜 · 시간(HH:mm) 형식을 확인해 주세요") : null;
                case "COUPON_PERFORMANCE" -> mismatch || binding ? bad("COUPON_INVALID_REQUEST", "기간(YYYY-MM-DD), 상태(UPCOMING · RUNNING · ENDED), 페이지 입력을 확인해 주세요") : null;
                case "EXPENSE" -> bad("EXPENSE_INVALID_REQUEST", "필수 값과 날짜·금액·분류 형식을 확인해 주세요");
                case "HOME_EVENT" -> mismatch || binding ? bad("INVALID_REQUEST", "매장 번호·연도·월·조회 반경을 확인해 주세요") : null;
                case "HOME_HOLIDAY" -> mismatch || binding ? bad("INVALID_REQUEST", "매장 번호·연도·월을 확인해 주세요") : null;
                case "HOME_READ" -> mismatch || binding ? bad("HOME_INVALID_REQUEST", "매장 번호·연도·월·페이지를 확인해 주세요") : null;
                case "INTEGRATION", "MENU" -> bad("INVALID_REQUEST", "요청 형식을 확인해 주세요");
                case "INVENTORY", "PURCHASE" -> bad("INVALID_REQUEST", INVALID);
                case "MENU_ANALYSIS", "SALES_COST" -> mismatch || binding ? bad("INVALID_REQUEST", PERIOD) : null;
                case "MENU_TREND" -> readable || mismatch ? bad("INVALID_REQUEST", "조회 날짜·단위·검색어 묶음을 확인해 주세요") : null;
                case "SALES" -> readable ? bad("INVALID_REQUEST", "요청 본문과 입력값을 확인해 주세요")
                        : mismatch ? bad("INVALID_REQUEST", salesInput(((MethodArgumentTypeMismatchException) error).getName()))
                        : binding ? bad("INVALID_REQUEST", salesInput(error instanceof MissingServletRequestParameterException missing
                            ? missing.getParameterName() : "")) : null;
                case "WEATHER" -> mismatch ? bad("INVALID_REQUEST", "매장 번호를 확인해 주세요") : null;
                default -> null;
            };
        }

        private static ResponseEntity<ErrorResponse> conflict(String domain, DataIntegrityViolationException error) {
            if ("INVENTORY".equals(domain) || "PURCHASE".equals(domain)) {
                log.warn("{} 저장 충돌: {}", LOG_NAMES.get(domain), error.getMostSpecificCause().toString());
            }
            return switch (domain) {
                case "INVENTORY", "PURCHASE" -> reply(HttpStatus.CONFLICT, "CONFLICT", "같은 내용이 이미 저장됐어요. 다시 조회해 주세요");
                case "EXPENSE" -> reply(HttpStatus.CONFLICT, "EXPENSE_CONFLICT", "이미 처리된 비용 또는 출금이에요. 다시 조회해 주세요");
                default -> null;
            };
        }

        private static ResponseEntity<ErrorResponse> unavailable(String domain, Exception error) {
            boolean db = error instanceof DataAccessException;
            boolean transientDb = error instanceof TransientDataAccessException
                    || error instanceof DataAccessResourceFailureException || error instanceof CannotCreateTransactionException;
            if (transientDb) {
                switch (domain) {
                    case "INVENTORY", "PURCHASE", "MENU_ANALYSIS" ->
                            log.warn("{} DB 일시 오류: {}", LOG_NAMES.get(domain), error.toString());
                    case "SALES", "SALES_COST", "COUPON_PERFORMANCE" ->
                            log.warn("{} DB 일시 오류: {}", LOG_NAMES.get(domain), error.getClass().getSimpleName());
                    default -> { }
                }
            }
            return switch (domain) {
                case "AUTH" -> db ? reply(HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE", "저장소에 연결할 수 없어요. 잠시 후 다시 시도해 주세요") : null;
                case "HOME_EVENT" -> db ? reply(HttpStatus.SERVICE_UNAVAILABLE, "EVENT_UNAVAILABLE", "매장 정보를 확인할 수 없어요. 잠시 후 다시 시도해 주세요") : null;
                case "HOME_HOLIDAY" -> db ? reply(HttpStatus.SERVICE_UNAVAILABLE, "HOLIDAY_UNAVAILABLE", "매장 정보를 확인할 수 없어요. 잠시 후 다시 시도해 주세요") : null;
                case "HOME_READ" -> db || error instanceof CannotCreateTransactionException
                        ? reply(HttpStatus.SERVICE_UNAVAILABLE, "HOME_UNAVAILABLE", "홈 정보를 불러올 수 없어요. 잠시 후 다시 시도해 주세요") : null;
                case "MENU_TREND" -> db ? reply(HttpStatus.SERVICE_UNAVAILABLE, "NAVER_TREND_UNAVAILABLE", "매장 정보를 확인할 수 없어요. 잠시 후 다시 시도해 주세요") : null;
                case "WEATHER" -> db ? reply(HttpStatus.SERVICE_UNAVAILABLE, "WEATHER_UNAVAILABLE", "매장 정보를 확인할 수 없어요. 잠시 후 다시 시도해 주세요") : null;
                case "EXPENSE" -> transientDb ? reply(HttpStatus.SERVICE_UNAVAILABLE, "EXPENSE_UNAVAILABLE", "비용을 처리할 수 없어요. 잠시 후 다시 시도해 주세요") : null;
                case "COUPON_PERFORMANCE" -> transientDb ? reply(HttpStatus.SERVICE_UNAVAILABLE, "COUPON_UNAVAILABLE", "잠시 후 다시 조회해 주세요") : null;
                case "INVENTORY", "PURCHASE", "MENU_ANALYSIS", "SALES", "SALES_COST" -> transientDb
                        ? reply(HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE", RETRY) : null;
                default -> null;
            };
        }

        private static ResponseEntity<ErrorResponse> unexpected(String domain, Exception error) {
            String code = switch (domain) {
                case "AGENT", "INVENTORY", "PURCHASE", "MENU_ANALYSIS", "SALES", "SALES_COST" -> "INTERNAL_ERROR";
                case "COUPON", "COUPON_PERFORMANCE" -> "COUPON_INTERNAL_ERROR";
                case "EXPENSE" -> "EXPENSE_INTERNAL_ERROR";
                case "HOME_READ" -> "HOME_INTERNAL_ERROR";
                default -> null;
            };
            if (code == null) return null;
            switch (domain) {
                // 예전부터 오류 클래스 이름 · 맨 위 한 줄만 남기던 도메인
                case "COUPON", "COUPON_PERFORMANCE", "EXPENSE", "HOME_READ" -> {
                    StackTraceElement[] stack = error.getStackTrace();
                    String location = stack.length == 0 ? "unknown" : stack[0].toString();
                    log.error("{} API 처리 실패: {} at {}", domain, error.getClass().getSimpleName(), location);
                }
                default -> log.error("{} API 처리 실패", LOG_NAMES.get(domain), error);
            }
            String message = switch (domain) {
                case "COUPON" -> "처리하지 못했어요. 잠시 후 다시 시도해 주세요";
                case "COUPON_PERFORMANCE" -> "조회하지 못했어요. 잠시 후 다시 시도해 주세요";
                case "EXPENSE" -> "비용을 처리하지 못했어요. 잠시 후 다시 시도해 주세요";
                case "HOME_READ" -> "홈 정보를 불러올 수 없어요. 잠시 후 다시 시도해 주세요";
                default -> INTERNAL;
            };
            return reply(HttpStatus.INTERNAL_SERVER_ERROR, code, message);
        }

        private static String agentInput(HttpServletRequest request) {
            return request.getRequestURI().endsWith("/settings")
                    ? "꺼 둘 분류(disabledCategories)를 분류 코드 배열로 넣어 주세요"
                    : "기간(from · to · compareFrom · compareTo)을 YYYY-MM-DD 형식으로 넣어 주세요";
        }

        private static String couponInputCode(HttpServletRequest request) {
            return request.getRequestURI().endsWith("/coupons/settings") ? "COUPON_SETTINGS_INVALID" : "COUPON_INVALID_REQUEST";
        }

        private static String salesInput(String name) {
            return switch (name) {
                case "month" -> "월(month)을 YYYY-MM 형식으로 넣어 주세요";
                case "groupBy" -> "묶음 단위(groupBy)는 HOUR · DAY · WEEK · MONTH 중 하나예요";
                case "date" -> "날짜를 YYYY-MM-DD 형식으로 넣어 주세요";
                case "from", "to", "compareFrom", "compareTo" -> "기간(" + name + ")을 YYYY-MM-DD 형식으로 넣어 주세요";
                default -> "요청 값을 확인해 주세요";
            };
        }

        private static ResponseEntity<ErrorResponse> bad(String code, String message) {
            return reply(HttpStatus.BAD_REQUEST, code, message);
        }

        private static ResponseEntity<ErrorResponse> reply(HttpStatus status, String code, String message) {
            return ResponseEntity.status(status).body(new ErrorResponse(code, message));
        }

        public record Rejected(String code, String message, CouponValidateResponse validation) {}
    }
}
