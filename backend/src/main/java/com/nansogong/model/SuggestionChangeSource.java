package com.nansogong.model;

/** 이 제안 버전을 만든 주체 (suggestion.change_source) */
public enum SuggestionChangeSource {
    AI_GENERATED, OWNER_EDITED, REGENERATE_REQUESTED, REANALYZED,
    /** AI 없이 서버가 계산해 만든 버전 (단골 가게 발주 제안, #423) */
    SYSTEM_GENERATED
}
