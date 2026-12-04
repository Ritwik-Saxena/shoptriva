package com.shoptriva.notification.repository;

import com.shoptriva.notification.entity.Notification;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import org.springframework.data.repository.query.Param;

import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public interface NotificationRepository
        extends JpaRepository<Notification, Long> {

    // ==========================================
    // EVENT-BASED LOOKUP
    // ==========================================

    Optional<Notification> findByEventId(
            String eventId
    );

    // ==========================================
    // CUSTOMER-SCOPED NOTIFICATION LOOKUP
    // ==========================================

    Optional<Notification> findByIdAndUserId(
            Long id,
            Long userId
    );

    // ==========================================
    // PAGINATED NOTIFICATIONS
    // ==========================================

    Page<Notification>
    findByUserIdOrderByCreatedAtDescIdDesc(

            Long userId,

            Pageable pageable
    );

    // ==========================================
    // PAGINATED UNREAD NOTIFICATIONS
    // ==========================================

    Page<Notification>
    findByUserIdAndReadFalseOrderByCreatedAtDescIdDesc(

            Long userId,

            Pageable pageable
    );

    // ==========================================
    // COUNT UNREAD NOTIFICATIONS
    // ==========================================

    long countByUserIdAndReadFalse(
            Long userId
    );

    // ==========================================
    // MARK A SINGLE NOTIFICATION AS READ
    // ==========================================

    @Modifying(
            flushAutomatically = true,
            clearAutomatically = true
    )
    @Query("""
            UPDATE Notification n
            SET n.read = true,
                n.updatedAt = :updatedAt
            WHERE n.id = :notificationId
              AND n.userId = :userId
              AND n.read = false
            """)
    int markAsRead(

            @Param("notificationId")
            Long notificationId,

            @Param("userId")
            Long userId,

            @Param("updatedAt")
            LocalDateTime updatedAt
    );

    // ==========================================
    // MARK ALL CUSTOMER NOTIFICATIONS AS READ
    // ==========================================

    @Modifying(
            flushAutomatically = true,
            clearAutomatically = true
    )
    @Query("""
            UPDATE Notification n
            SET n.read = true,
                n.updatedAt = :updatedAt
            WHERE n.userId = :userId
              AND n.read = false
            """)
    int markAllAsRead(

            @Param("userId")
            Long userId,

            @Param("updatedAt")
            LocalDateTime updatedAt
    );
}
