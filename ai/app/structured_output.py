"""LLM 구조화 출력을 받는 공용 부분. 그래프마다 같은 처리를 복사하지 않는다.

형식 오류 · 모델 거절 · 빈 응답만 각 기능의 생성 오류로 바꾸고,
네트워크 · API 오류는 그대로 올려서 작업 실행기가 재시도한다.
"""

from langchain_core.exceptions import ModelRefusalError, OutputParserException
from langchain_core.language_models import BaseChatModel
from pydantic import BaseModel

# ValueError: 구조화 출력 파서가 결과를 못 찾을 때 (ValidationError · OutputParserException 도 ValueError 다)
FORMAT_ERRORS: tuple[type[Exception], ...] = (ValueError, OutputParserException, ModelRefusalError)


class StructuredOutput:
    """schema 모양으로만 답을 받는다. format_errors 는 회사 SDK 별 형식 실패 오류다 (예: OpenAI 출력 잘림)."""

    def __init__(self, chat_model: BaseChatModel, schema: type[BaseModel], format_errors: tuple[type[Exception], ...] = ()):
        # json_schema: 도구 호출을 강제하지 않고 회사의 구조화 출력 기능으로 받는다 (Claude output_config.format).
        # 도구 강제 방식은 thinking 이 켜진 모델에서 막힌다
        self._schema = schema
        self._structured = chat_model.with_structured_output(schema, method="json_schema")
        self._format_errors = (*FORMAT_ERRORS, *format_errors)

    def invoke(self, prompt, error: type[Exception], bad_format: str, empty: str, strict: bool = False):
        """prompt 는 부르는 쪽이 try 밖에서 만든다 (프롬프트 파일 오류가 형식 오류로 숨지 않게).

        strict: 응답 없음(None)뿐 아니라 schema 객체가 아닌 값(dict 등)도 빈 응답으로 본다.
        """
        try:
            result = self._structured.invoke(prompt)
        except self._format_errors as exc:
            raise error(bad_format) from exc
        if result is None or (strict and not isinstance(result, self._schema)):
            raise error(empty)
        return result
