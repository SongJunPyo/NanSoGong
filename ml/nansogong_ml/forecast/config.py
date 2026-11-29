"""수요 예측 공통 설정"""
from pathlib import Path

TEST_DAYS = 90      # 마지막 90일: 성능 확인용 (학습에 안 씀)
VAL_DAYS = 30       # 그 앞 30일: 조기 종료(더 나아지지 않으면 학습 멈춤) 판단용
HORIZON_DAYS = 7    # 한 번에 예측하는 날 수. 과거 판매 피처를 모두 7일 이상 전 값으로 만든 이유
MODEL_NAME = "lgbm-v1"  # model_version = "lgbm-v1-<데이터 마지막 날 YYYYMMDD>" (DB 칸 VARCHAR(30))

DATA_DIR = Path(__file__).resolve().parents[2] / "data"  # ml/data (커밋하지 않는다)
MODEL_DIR = DATA_DIR / "models"
