-- ═══════════════════════════════════════════════════════════════════════════
-- Table: location_validation
-- Database: delivery_routing
--
-- Supports the 3-phase location validation workflow:
--
--   Phase 1 (Validator):  Identifies SF vs ADDS coordinate mismatches.
--                         Inserts records with mismatch details.
--
--   Phase 2 (GeocodeResolver): Geocodes both addresses via Go app.
--                               Updates geocode results + closer_system.
--
--   Phase 3 (Manual Review):   A human reviews and sets the final correct
--                               lat/long. Marks resolution_status = 'RESOLVED'
--                               which triggers downstream system update.
-- ═══════════════════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS location_validation (
    id                      BIGINT          AUTO_INCREMENT PRIMARY KEY,

    -- ── Record Identity ──────────────────────────────────────────────────
    composite_id            VARCHAR(50)     NOT NULL COMMENT 'SF composite ID: accountNumber-tankNumber',
    division                VARCHAR(20)     NOT NULL,
    account_number          VARCHAR(20)     NULL,
    tank_number             VARCHAR(10)     NULL,

    -- ── Phase 1: Mismatch Detection ─────────────────────────────────────
    mismatch_reason         VARCHAR(30)     NOT NULL COMMENT 'DISTANCE_EXCEEDED, NO_ADDS_RECORD, SF_MISSING_COORDINATES, ADDS_MISSING_COORDINATES',
    sf_latitude             DECIMAL(10,7)   NULL,
    sf_longitude            DECIMAL(10,7)   NULL,
    sf_address              VARCHAR(500)    NULL,
    adds_latitude           DECIMAL(10,7)   NULL,
    adds_longitude          DECIMAL(10,7)   NULL,
    adds_address            VARCHAR(500)    NULL,
    distance_meters         DECIMAL(12,2)   NULL COMMENT 'Distance between SF and ADDS coordinates',
    distance_method         VARCHAR(30)     NULL COMMENT 'HAVERSINE, OSRM, HAVERSINE_FALLBACK',
    validation_run_id       VARCHAR(50)     NOT NULL COMMENT 'Unique ID per validation run (timestamp-based)',
    validated_at            DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    environment             VARCHAR(4)      NOT NULL DEFAULT 'UAT' COMMENT 'UAT or PROD',

    -- ── Phase 2: Geocode Analysis ───────────────────────────────────────
    -- SF address geocode result
    sf_geo_latitude         DECIMAL(10,7)   NULL,
    sf_geo_longitude        DECIMAL(10,7)   NULL,
    sf_geo_source           VARCHAR(30)     NULL COMMENT 'NOMINATIM, HERE, etc.',
    sf_geo_quality          VARCHAR(10)     NULL COMMENT 'Geocoding quality score from Go app',
    sf_geo_location_type    VARCHAR(50)     NULL COMMENT 'e.g., houseNumber - PA',
    dist_sf_to_sf_geo       DECIMAL(12,2)   NULL COMMENT 'Distance from SF coords to SF address geocode',
    dist_adds_to_sf_geo     DECIMAL(12,2)   NULL COMMENT 'Distance from ADDS coords to SF address geocode',

    -- ADDS address geocode result
    adds_geo_latitude       DECIMAL(10,7)   NULL,
    adds_geo_longitude      DECIMAL(10,7)   NULL,
    adds_geo_source         VARCHAR(30)     NULL,
    adds_geo_quality        VARCHAR(10)     NULL,
    adds_geo_location_type  VARCHAR(50)     NULL,
    dist_sf_to_adds_geo     DECIMAL(12,2)   NULL COMMENT 'Distance from SF coords to ADDS address geocode',
    dist_adds_to_adds_geo   DECIMAL(12,2)   NULL COMMENT 'Distance from ADDS coords to ADDS address geocode',

    closer_system           VARCHAR(20)     NULL COMMENT 'SF, ADDS, EQUAL, INCONCLUSIVE',
    confidence_note         VARCHAR(50)     NULL COMMENT 'HIGH_CONFIDENCE, MODERATE_CONFIDENCE, LOW_CONFIDENCE, etc.',
    geocoded_at             DATETIME        NULL,

    -- ── Phase 3: Manual Review & Resolution ─────────────────────────────
    resolution_status       VARCHAR(20)     NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING, GEOCODED, RESOLVED, SKIPPED',
    resolved_latitude       DECIMAL(10,7)   NULL COMMENT 'Final correct latitude (may be SF, ADDS, or manually entered)',
    resolved_longitude      DECIMAL(10,7)   NULL COMMENT 'Final correct longitude',
    resolved_source         VARCHAR(20)     NULL COMMENT 'SF, ADDS, GEOCODE, MANUAL',
    resolved_by             VARCHAR(100)    NULL COMMENT 'Username of the person who resolved',
    resolved_at             DATETIME        NULL,
    resolution_notes        TEXT            NULL COMMENT 'Free text notes from reviewer',

    -- ── Downstream Sync ─────────────────────────────────────────────────
    target_system           VARCHAR(20)     NULL COMMENT 'Which system needs updating: SF, ADDS, BOTH',
    sync_status             VARCHAR(20)     NULL DEFAULT NULL COMMENT 'NULL=not needed, PENDING, IN_PROGRESS, COMPLETED, FAILED',
    sync_attempted_at       DATETIME        NULL,
    sync_completed_at       DATETIME        NULL,
    sync_error              TEXT            NULL,

    -- ── Metadata ────────────────────────────────────────────────────────
    created_at              DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at              DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,

    -- ── Indexes ─────────────────────────────────────────────────────────
    UNIQUE INDEX idx_composite_run (composite_id, environment),
    INDEX idx_division (division),
    INDEX idx_mismatch_reason (mismatch_reason),
    INDEX idx_resolution_status (resolution_status),
    INDEX idx_sync_status (sync_status),
    INDEX idx_validation_run (validation_run_id),
    INDEX idx_validated_at (validated_at)

) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='SF vs ADDS location validation: mismatch detection → geocode analysis → manual resolution → downstream sync';


-- ═══════════════════════════════════════════════════════════════════════════
-- View: Pending manual review (Phase 3 work queue)
-- ═══════════════════════════════════════════════════════════════════════════
CREATE OR REPLACE VIEW v_pending_review AS
SELECT
    id,
    composite_id,
    division,
    mismatch_reason,
    sf_latitude, sf_longitude, sf_address,
    adds_latitude, adds_longitude, adds_address,
    distance_meters,
    closer_system,
    confidence_note,
    sf_geo_quality,
    adds_geo_quality,
    resolution_status,
    validated_at,
    geocoded_at
FROM location_validation
WHERE resolution_status IN ('PENDING', 'GEOCODED')
  AND mismatch_reason = 'DISTANCE_EXCEEDED'
ORDER BY distance_meters DESC;


-- ═══════════════════════════════════════════════════════════════════════════
-- View: Ready for downstream sync
-- ═══════════════════════════════════════════════════════════════════════════
CREATE OR REPLACE VIEW v_pending_sync AS
SELECT
    id,
    composite_id,
    division,
    account_number,
    tank_number,
    resolved_latitude,
    resolved_longitude,
    resolved_source,
    target_system,
    sync_status,
    resolved_by,
    resolved_at
FROM location_validation
WHERE resolution_status = 'RESOLVED'
  AND sync_status = 'PENDING'
ORDER BY resolved_at ASC;
