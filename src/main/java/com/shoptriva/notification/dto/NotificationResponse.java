package com.shoptriva.notification.dto;

import com.shoptriva.notification.enums.NotificationType;

import java.time.LocalDateTime;

public record NotificationResponse(

        Long id,

        Long orderId,

        NotificationType type,

        String title,

        String message,

        boolean read,

        LocalDateTime createdAt

) {
}
