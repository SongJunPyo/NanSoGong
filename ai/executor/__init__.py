"""브라우저 실행기 (#462). Playwright 로 데모 쇼핑몰 화면을 열고, AI 워커에 브라우저 도구를 주고, 주문서를 승인 범위와 대조한다.

AI 서비스(app/)와 다른 이미지로 띄운다. 모델 API 키 · DB · Redis 를 쓰지 않는다 (docs/rules/architecture.md 시스템별 역할).
app/ 에서는 계약 모델(app.models) · 화면 글 가리기(app.page_text)만 가져다 쓴다.
"""
