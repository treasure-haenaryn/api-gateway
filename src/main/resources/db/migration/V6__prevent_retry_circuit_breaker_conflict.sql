-- =============================================
-- V6: retry_config / circuit_breaker_config 동시 설정 방지
-- =============================================
ALTER TABLE routes
ADD CONSTRAINT chk_retry_circuit_breaker_exclusive
CHECK (NOT (retry_config IS NOT NULL AND circuit_breaker_config IS NOT NULL));
