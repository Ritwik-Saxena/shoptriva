-- ==========================================
-- TRANSACTIONAL OUTBOX
-- ==========================================

CREATE TABLE outbox_events (

                               id BIGINT NOT NULL AUTO_INCREMENT,

                               event_id VARCHAR(36) NOT NULL,

                               aggregate_type VARCHAR(50) NOT NULL,

                               aggregate_id BIGINT NOT NULL,

                               event_type VARCHAR(100) NOT NULL,

                               topic VARCHAR(200) NOT NULL,

                               payload TEXT NOT NULL,

                               status VARCHAR(30) NOT NULL DEFAULT 'PENDING',

                               attempt_count INT NOT NULL DEFAULT 0,

                               next_attempt_at DATETIME(6) NOT NULL,

                               locked_until DATETIME(6) NULL,

                               lock_token VARCHAR(36) NULL,

                               published_at DATETIME(6) NULL,

                               last_error VARCHAR(1000) NULL,

                               created_at DATETIME(6) NOT NULL,

                               updated_at DATETIME(6) NOT NULL,

                               PRIMARY KEY (id),

                               CONSTRAINT uk_outbox_event_id
                                   UNIQUE (event_id),

                               CONSTRAINT uk_outbox_aggregate_event
                                   UNIQUE (
                                           aggregate_type,
                                           aggregate_id,
                                           event_type
                                       ),

                               INDEX idx_outbox_polling (
        status,
        next_attempt_at,
        id
    ),

                               INDEX idx_outbox_lease (
        status,
        locked_until
    )

) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_0900_ai_ci;


-- ==========================================
-- CONSUMER IDEMPOTENCY
-- ==========================================

CREATE TABLE processed_events (

                                  id BIGINT NOT NULL AUTO_INCREMENT,

                                  event_id VARCHAR(36) NOT NULL,

                                  consumer_name VARCHAR(100) NOT NULL,

                                  processed_at DATETIME(6) NOT NULL,

                                  PRIMARY KEY (id),

                                  CONSTRAINT uk_processed_event_consumer
                                      UNIQUE (
                                              event_id,
                                              consumer_name
                                          )

) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_0900_ai_ci;
