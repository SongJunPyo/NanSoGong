"""환경변수에서 읽는 설정.

이름은 환경변수와 같다 (대소문자 무시): ai_service_token ← AI_SERVICE_TOKEN
비밀값은 SecretStr 로 둔다 → 로그 · 오류 메시지에 찍혀도 '**********' 로만 보인다.
"""

from enum import StrEnum
from functools import lru_cache

from pydantic import SecretStr
from pydantic_settings import BaseSettings, SettingsConfigDict


class AiProvider(StrEnum):
    """워커가 부를 LLM 회사. 기본은 Claude 다 (AGENTS.md 기술 표). OpenAI 는 내 PC 테스트용으로 고를 수 있다."""

    ANTHROPIC = "anthropic"
    OPENAI = "openai"


CLAUDE_DEFAULT_MODEL = "claude-haiku-5-5"      # 개발 중 기본 모델 (docs/rules/ai.md)


class Settings(BaseSettings):
    model_config = SettingsConfigDict(extra="ignore")

    # Spring → Python 내부 호출 토큰 (X-Internal-Token). 비어 있으면 내부 API 를 모두 거절한다
    ai_service_token: SecretStr = SecretStr("")
    # AI 작업 저장소(ai 스키마) 접속 주소. Python 전용 계정이다 (업무 표 쓰기 권한 없음, docs/rules/db.md)
    # 예: postgresql://ai_app:비밀번호@postgres:5432/nansogong. 비어 있으면 작업 API 가 503 을 돌려준다
    ai_database_url: SecretStr = SecretStr("")

    # ---------- 워커 (python -m app.worker) ----------
    # Spring 주소 (같은 docker 네트워크). 예: http://app:8080
    spring_base_url: str = ""
    # Python → Spring 내부 호출 토큰 (X-Internal-Token). Spring app.internal.token 과 같은 환경변수 · 같은 값
    internal_api_token: SecretStr = SecretStr("")
    # 브라우저 실행기 주소 (주문서 만들기 작업이 브라우저 도구를 부른다, #40). 예: http://10.0.1.20:10000
    # 비어 있어도 워커는 뜨고, 주문서 만들기 작업만 FAILED(EXECUTOR_NOT_CONFIGURED) 로 끝난다
    executor_base_url: str = ""
    # LLM. AI_PROVIDER 로 회사를 고르고, 그 회사의 키 · 모델만 있으면 된다
    ai_provider: AiProvider = AiProvider.ANTHROPIC
    # Claude. 이름은 Spring 설정(application.yml)과 같은 환경변수를 쓴다 → AI_MODEL 은 Claude 모델 이름만 넣는다
    anthropic_api_key: SecretStr = SecretStr("")
    ai_model: str = CLAUDE_DEFAULT_MODEL        # 운영 모델은 환경변수로 바꾼다
    # OpenAI (워커 전용). Spring 이 .env 의 AI_MODEL 을 Claude 모델로 읽으므로 모델 이름을 따로 둔다. 기본값 없음
    openai_api_key: SecretStr = SecretStr("")
    openai_model: str = ""

    def model_name(self) -> str:
        """쓸 모델 이름. OpenAI 인데 OPENAI_MODEL 이 없으면 빈 문자열."""
        return self.openai_model if self.ai_provider == AiProvider.OPENAI else self.ai_model

    # ---------- LangSmith 추적 (app/tracing.py) ----------
    # 기본은 꺼짐. 켜면 LANGSMITH_API_KEY 가 있어야 워커가 뜬다. pytest · CI 는 끈다 (tests/conftest.py)
    langsmith_tracing: bool = False
    langsmith_api_key: SecretStr = SecretStr("")
    langsmith_project: str = "nansogong-local"   # 환경별 프로젝트. 예: nansogong-local · nansogong-dev


@lru_cache
def get_settings() -> Settings:
    return Settings()
