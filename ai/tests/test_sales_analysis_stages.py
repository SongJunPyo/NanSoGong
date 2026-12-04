"""실제 모델 없이 진단 → 선택 주제 제안의 단계 격리와 재작성 검증을 확인한다."""
import pytest

from app.clients.spring import SpringRejected
from app.graphs.sales_analysis import AnalysisOutcome, MAX_REVISIONS, build_prompt
from app.models.sales_analysis import SalesAnalysisDraft, SalesAnalysisWorkflow
from tests.sales_analysis_fakes import CONTEXT, GOOD, FakeSpring, FakeWriter, run


def context(stage, topics=None):
    return CONTEXT.model_copy(update={"workflow": SalesAnalysisWorkflow(
        stage=stage, actionTypes=topics or [], diagnosisJobId=42 if stage == "ACTIONS" else None,
        diagnosisCauses=[cause.model_dump(mode="json") for cause in GOOD.causes[:3]] if stage == "ACTIONS" else [],
    )})


def test_diagnosis_saves_only_causes_and_actions_use_only_the_confirmed_topic():
    diagnosis = SalesAnalysisDraft(causes=GOOD.causes[:3], actions=[])
    spring = FakeSpring(context("DIAGNOSIS"))
    assert run(spring, FakeWriter([diagnosis]))["outcome"] == AnalysisOutcome.SAVED
    assert not spring.results[0].actions
    for topic in ["PURCHASE", "COUPON", "MENU"]:
        action = {"type": topic, "title": "매장 운영을 살펴봐요", "reason": "매출 변화를 확인해 주세요"}
        spring = FakeSpring(context("ACTIONS", [topic]))
        assert run(spring, FakeWriter([SalesAnalysisDraft(causes=[], actions=[action])]))["outcome"] == AnalysisOutcome.SAVED
        assert not spring.results[0].causes
        assert [a.type for a in spring.results[0].actions] == [topic]


@pytest.mark.parametrize("stage,topics,bad", [
    ("DIAGNOSIS", [], {"causes": [], "actions": [{"type": "REVIEW", "title": "확인", "reason": "자료 확인"}]}),
    ("ACTIONS", ["MENU"], {"causes": [], "actions": [{"type": "COUPON", "title": "확인", "reason": "자료 확인"}]}),
    ("ACTIONS", ["MENU"], {"causes": [{"observed": "자료 확인", "basis": "매출 자료", "kind": "OBSERVED"}], "actions": []}),
])
def test_wrong_stage_or_unselected_topic_is_not_saved(stage, topics, bad):
    spring = FakeSpring(context(stage, topics))
    state = run(spring, FakeWriter([SalesAnalysisDraft.model_validate(bad)] * (MAX_REVISIONS + 1)))
    assert state["outcome"] == AnalysisOutcome.VALIDATION_FAILED
    assert not spring.results


def test_actions_prompt_contains_the_authoritative_diagnosis_and_selected_topic():
    prompt = build_prompt(context("ACTIONS", ["MENU"]))
    assert "MENU" in prompt
    assert GOOD.causes[0].observed in prompt


def test_actions_can_explain_missing_data_without_inventing_a_selected_recommendation():
    draft = SalesAnalysisDraft(causes=[], actions=[{"type": "REVIEW", "title": "자료를 확인해 주세요", "reason": "등록된 비용을 확인해 주세요"}])
    spring = FakeSpring(context("ACTIONS", ["MENU"]))
    assert run(spring, FakeWriter([draft]))["outcome"] == AnalysisOutcome.SAVED


@pytest.mark.parametrize("expected", [
    {"stage": "DIAGNOSIS", "actionTypes": [], "diagnosisJobId": None},
    {"stage": "ACTIONS", "actionTypes": ["COUPON"], "diagnosisJobId": 42},
    {"stage": "ACTIONS", "actionTypes": ["MENU"], "diagnosisJobId": 43},
])
def test_context_must_match_admitted_stage_topics_and_diagnosis_before_generation(expected):
    spring = FakeSpring(context("ACTIONS", ["MENU"]))
    writer = FakeWriter([])
    with pytest.raises(SpringRejected):
        run(spring, writer, workflow_request=expected)
    assert writer.calls == [] and spring.results == []


@pytest.mark.parametrize("stage", ["COMBINED", "DIAGNOSIS", "ACTIONS"])
def test_every_stage_keeps_the_staffing_evidence_limits_from_dev(stage):
    prompt = build_prompt(context(stage, ["MENU"] if stage == "ACTIONS" else []))
    assert "확인된(confirmed: true) 인건비(PAYROLL)가 0원보다 클 때만, 그 비중(share)을 근거로 POSSIBLE 에" in prompt
    assert "줄일 인원 · 시간 · 금액을 정하지 않습니다" in prompt
    assert "인력(인원 · 근무 시간) 이야기는 운영 제안에 쓰지 않습니다" in prompt
