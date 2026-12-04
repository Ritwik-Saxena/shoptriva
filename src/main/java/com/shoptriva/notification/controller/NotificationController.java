package com.shoptriva.notification.controller;

import com.shoptriva.notification.dto.MarkAllReadResponse;
import com.shoptriva.notification.dto.NotificationPageResponse;
import com.shoptriva.notification.dto.NotificationResponse;
import com.shoptriva.notification.dto.UnreadCountResponse;

import com.shoptriva.notification.service
        .NotificationQueryService;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationQueryService
            notificationQueryService;

    // ==========================================
    // 1. GET PAGINATED NOTIFICATIONS
    // ==========================================

    @GetMapping
    public NotificationPageResponse getMyNotifications(

            @RequestParam(
                    defaultValue = "0"
            )
            int page,

            @RequestParam(
                    defaultValue = "20"
            )
            int size,

            @RequestParam(
                    defaultValue = "false"
            )
            boolean unreadOnly
    ) {

        return notificationQueryService
                .getMyNotifications(
                        page,
                        size,
                        unreadOnly
                );
    }

    // ==========================================
    // 2. GET UNREAD COUNT
    // ==========================================

    @GetMapping("/unread-count")
    public UnreadCountResponse getUnreadCount() {

        return notificationQueryService
                .getUnreadCount();
    }

    // ==========================================
    // 3. MARK ONE NOTIFICATION AS READ
    // ==========================================

    @PatchMapping("/{notificationId}/read")
    public NotificationResponse markAsRead(

            @PathVariable Long notificationId
    ) {

        return notificationQueryService
                .markAsRead(notificationId);
    }

    // ==========================================
    // 4. MARK ALL NOTIFICATIONS AS READ
    // ==========================================

    @PatchMapping("/read-all")
    public MarkAllReadResponse markAllAsRead() {

        return notificationQueryService
                .markAllAsRead();
    }
}
