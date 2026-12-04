package com.shoptriva.notification.service;

import com.shoptriva.auth.service.CurrentUserService;

import com.shoptriva.common.exception
        .NotificationNotFoundException;

import com.shoptriva.notification.dto.MarkAllReadResponse;
import com.shoptriva.notification.dto.NotificationPageResponse;
import com.shoptriva.notification.dto.NotificationResponse;
import com.shoptriva.notification.dto.UnreadCountResponse;

import com.shoptriva.notification.entity.Notification;

import com.shoptriva.notification.repository
        .NotificationRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import org.springframework.http.HttpStatus;

import org.springframework.stereotype.Service;

import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class NotificationQueryService {

    private final NotificationRepository
            notificationRepository;

    private final CurrentUserService
            currentUserService;

    private static final int MAX_PAGE_SIZE = 100;

    private static final int MAX_PAGE_NUMBER = 10000;

    // ==========================================
    // 1. GET CUSTOMER NOTIFICATIONS
    // ==========================================

    public NotificationPageResponse getMyNotifications(

            int page,

            int size,

            boolean unreadOnly
    ) {

        validatePagination(
                page,
                size
        );

        // Resolve user ID from authenticated JWT
        Long userId =
                currentUserService.getCurrentUserId();

        PageRequest pageable =
                PageRequest.of(page, size);

        Page<Notification> notificationPage;

        if (unreadOnly) {

            notificationPage =
                    notificationRepository
                            .findByUserIdAndReadFalseOrderByCreatedAtDescIdDesc(
                                    userId,
                                    pageable
                            );

        } else {

            notificationPage =
                    notificationRepository
                            .findByUserIdOrderByCreatedAtDescIdDesc(
                                    userId,
                                    pageable
                            );
        }

        return new NotificationPageResponse(

                notificationPage
                        .getContent()
                        .stream()
                        .map(this::toResponse)
                        .toList(),

                notificationPage.getNumber(),

                notificationPage.getSize(),

                notificationPage.getTotalElements(),

                notificationPage.getTotalPages(),

                notificationPage.isFirst(),

                notificationPage.isLast()
        );
    }

    // ==========================================
    // 2. GET UNREAD NOTIFICATION COUNT
    // ==========================================

    public UnreadCountResponse getUnreadCount() {

        Long userId =
                currentUserService.getCurrentUserId();

        long unreadCount =
                notificationRepository
                        .countByUserIdAndReadFalse(
                                userId
                        );

        return new UnreadCountResponse(
                unreadCount
        );
    }

    // ==========================================
    // 3. MARK ONE NOTIFICATION AS READ
    // ==========================================

    @Transactional(
            isolation = Isolation.READ_COMMITTED
    )
    public NotificationResponse markAsRead(
            Long notificationId
    ) {

        Long userId =
                currentUserService.getCurrentUserId();

        // Atomic, customer-scoped update
        notificationRepository.markAsRead(

                notificationId,

                userId,

                LocalDateTime.now()
        );

        // Retrieve only a notification belonging
        // to the currently authenticated customer

        Notification notification =
                notificationRepository
                        .findByIdAndUserId(
                                notificationId,
                                userId
                        )
                        .orElseThrow(() ->
                                new NotificationNotFoundException(
                                        notificationId
                                )
                        );

        return toResponse(
                notification
        );
    }

    // ==========================================
    // 4. MARK ALL NOTIFICATIONS AS READ
    // ==========================================

    @Transactional(
            isolation = Isolation.READ_COMMITTED
    )
    public MarkAllReadResponse markAllAsRead() {

        Long userId =
                currentUserService.getCurrentUserId();

        int updatedCount =
                notificationRepository.markAllAsRead(

                        userId,

                        LocalDateTime.now()
                );

        return new MarkAllReadResponse(
                updatedCount
        );
    }

    // ==========================================
    // 5. VALIDATE PAGINATION
    // ==========================================

    private void validatePagination(

            int page,

            int size
    ) {

        if (page < 0 || page > MAX_PAGE_NUMBER) {

            throw new ResponseStatusException(

                    HttpStatus.BAD_REQUEST,

                    "Page must be between 0 and "
                            + MAX_PAGE_NUMBER
            );
        }

        if (size < 1 || size > MAX_PAGE_SIZE) {

            throw new ResponseStatusException(

                    HttpStatus.BAD_REQUEST,

                    "Page size must be between 1 and "
                            + MAX_PAGE_SIZE
            );
        }
    }

    // ==========================================
    // 6. ENTITY TO DTO MAPPING
    // ==========================================

    private NotificationResponse toResponse(
            Notification notification
    ) {

        return new NotificationResponse(

                notification.getId(),

                notification.getOrderId(),

                notification.getType(),

                notification.getTitle(),

                notification.getMessage(),

                notification.isRead(),

                notification.getCreatedAt()
        );
    }
}
