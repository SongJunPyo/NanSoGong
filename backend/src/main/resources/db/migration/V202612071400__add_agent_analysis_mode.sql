ALTER TABLE agent_analysis_setting
    ADD COLUMN mode VARCHAR(30) NOT NULL DEFAULT 'BALANCED',
    ADD CONSTRAINT ck_agent_analysis_setting_mode CHECK (mode IN ('BALANCED', 'SALES_FOCUSED'));
