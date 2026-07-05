-- =============================================
-- V5: routes 테이블에 auth_policy 컬럼 추가
-- =============================================
ALTER TABLE routes
    ADD COLUMN auth_policy VARCHAR(20) NOT NULL DEFAULT 'API_KEY';

ALTER TABLE routes
    ADD CONSTRAINT chk_routes_auth_policy
        CHECK (auth_policy IN ('PUBLIC', 'API_KEY', 'JWT'));
