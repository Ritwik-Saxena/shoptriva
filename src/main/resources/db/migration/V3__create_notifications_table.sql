CREATE TABLE notifications (

                               id BIGINT NOT NULL AUTO_INCREMENT,

                               event_id VARCHAR(36) NOT NULL,

                               user_id BIGINT NOT NULL,

                               order_id BIGINT NOT NULL,

                               type VARCHAR(50) NOT NULL,

                               title VARCHAR(200) NOT NULL,

                               message VARCHAR(1000) NOT NULL,

                               is_read BOOLEAN NOT NULL DEFAULT FALSE,

                               created_at DATETIME(6) NOT NULL,

                               updated_at DATETIME(6) NOT NULL,

                               PRIMARY KEY (id),

                               CONSTRAINT uk_notification_event_id
                                   UNIQUE (event_id),

                               INDEX idx_notification_user_created (
        user_id,
        created_at
    ),

                               INDEX idx_notification_user_unread (
        user_id,
        is_read,
        created_at
    )

) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_0900_ai_ci;
