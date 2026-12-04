package com.shoptriva.notification.service;

import com.shoptriva.auth.service.CurrentUserService;
import com.shoptriva.common.exception.NotificationNotFoundException;
import com.shoptriva.notification.entity.Notification;
import com.shoptriva.notification.enums.NotificationType;
import com.shoptriva.notification.repository.NotificationRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class NotificationQueryServiceTest {

    @Mock
    private NotificationRepository notificationRepository;

    @Mock
    private CurrentUserService currentUserService;

    @InjectMocks
    private NotificationQueryService service;

    private static final Long USER_ID = 1L;

    private static final Long NOTIFICATION_ID = 10L;

    private Notification notification;

    @BeforeEach
    void setUp() {

        notification = Notification.builder()
                .id(NOTIFICATION_ID)
                .eventId("test-event")
                .userId(USER_ID)
                .orderId(3L)
                .type(NotificationType.ORDER_CONFIRMED)
                .title("Order Confirmed")
                .message("Your order has been confirmed.")
                .read(false)
                .build();

        // Simulate the timestamp normally populated
        // automatically by Spring Data JPA auditing
        ReflectionTestUtils.setField(
                notification,
                "createdAt",
                LocalDateTime.now()
        );
    }

    // ==========================================
    // 1. GET CUSTOMER NOTIFICATIONS
    // ==========================================

    @Test
    void shouldReturnPaginatedNotifications() {

        when(currentUserService.getCurrentUserId())
                .thenReturn(USER_ID);

        PageRequest pageable =
                PageRequest.of(0, 20);

        when(notificationRepository
                .findByUserIdOrderByCreatedAtDescIdDesc(
                        USER_ID,
                        pageable
                ))
                .thenReturn(
                        new PageImpl<>(
                                List.of(notification),
                                pageable,
                                1
                        )
                );

        var response =
                service.getMyNotifications(
                        0, 20, false
                );

        assertEquals(1, response.content().size());

        assertEquals(1L, response.totalElements());

        assertEquals(1, response.totalPages());

        assertEquals(
                NOTIFICATION_ID,
                response.content().getFirst().id()
        );

        assertFalse(
                response.content().getFirst().read()
        );

        assertTrue(response.first());

        assertTrue(response.last());
    }

    // ==========================================
    // 2. UNREAD FILTER
    // ==========================================

    @Test
    void shouldReturnOnlyUnreadNotifications() {

        when(currentUserService.getCurrentUserId())
                .thenReturn(USER_ID);

        PageRequest pageable =
                PageRequest.of(0, 20);

        when(notificationRepository
                .findByUserIdAndReadFalseOrderByCreatedAtDescIdDesc(
                        USER_ID,
                        pageable
                ))
                .thenReturn(
                        new PageImpl<>(
                                List.of(notification),
                                pageable,
                                1
                        )
                );

        var response =
                service.getMyNotifications(
                        0, 20, true
                );

        assertEquals(
                1,
                response.content().size()
        );

        verify(notificationRepository, never())
                .findByUserIdOrderByCreatedAtDescIdDesc(
                        anyLong(),
                        any()
                );
    }

    // ==========================================
    // 3. EMPTY NOTIFICATION LIST
    // ==========================================

    @Test
    void shouldReturnEmptyNotifications() {

        when(currentUserService.getCurrentUserId())
                .thenReturn(USER_ID);

        PageRequest pageable =
                PageRequest.of(0, 20);

        when(notificationRepository
                .findByUserIdOrderByCreatedAtDescIdDesc(
                        USER_ID,
                        pageable
                ))
                .thenReturn(
                        new PageImpl<>(
                                List.of(),
                                pageable,
                                0
                        )
                );

        var response =
                service.getMyNotifications(
                        0, 20, false
                );

        assertTrue(response.content().isEmpty());

        assertEquals(0L, response.totalElements());
    }

    // ==========================================
    // 4. UNREAD COUNT
    // ==========================================

    @Test
    void shouldReturnUnreadCount() {

        when(currentUserService.getCurrentUserId())
                .thenReturn(USER_ID);

        when(notificationRepository
                .countByUserIdAndReadFalse(USER_ID))
                .thenReturn(5L);

        var response =
                service.getUnreadCount();

        assertEquals(
                5L,
                response.unreadCount()
        );
    }

    // ==========================================
    // 5. MARK NOTIFICATION AS READ
    // ==========================================

    @Test
    void shouldMarkNotificationAsRead() {

        when(currentUserService.getCurrentUserId())
                .thenReturn(USER_ID);

        notification.setRead(true);

        when(notificationRepository.markAsRead(
                eq(NOTIFICATION_ID),
                eq(USER_ID),
                any(LocalDateTime.class)
        )).thenReturn(1);

        when(notificationRepository.findByIdAndUserId(
                NOTIFICATION_ID,
                USER_ID
        )).thenReturn(Optional.of(notification));

        var response =
                service.markAsRead(NOTIFICATION_ID);

        assertTrue(response.read());

        assertEquals(
                NOTIFICATION_ID,
                response.id()
        );

        verify(notificationRepository)
                .markAsRead(
                        eq(NOTIFICATION_ID),
                        eq(USER_ID),
                        any(LocalDateTime.class)
                );
    }

    // ==========================================
    // 6. REPEATED READ REQUEST
    // ==========================================

    @Test
    void shouldHandleAlreadyReadNotification() {

        when(currentUserService.getCurrentUserId())
                .thenReturn(USER_ID);

        notification.setRead(true);

        when(notificationRepository.markAsRead(
                eq(NOTIFICATION_ID),
                eq(USER_ID),
                any(LocalDateTime.class)
        )).thenReturn(0);

        when(notificationRepository.findByIdAndUserId(
                NOTIFICATION_ID,
                USER_ID
        )).thenReturn(Optional.of(notification));

        var response =
                service.markAsRead(NOTIFICATION_ID);

        assertTrue(response.read());
    }

    // ==========================================
    // 7. CUSTOMER OWNERSHIP
    // ==========================================

    @Test
    void shouldRejectNotificationOwnedByAnotherUser() {

        Long anotherUserId = 99L;

        when(currentUserService.getCurrentUserId())
                .thenReturn(anotherUserId);

        when(notificationRepository.markAsRead(
                eq(NOTIFICATION_ID),
                eq(anotherUserId),
                any(LocalDateTime.class)
        )).thenReturn(0);

        when(notificationRepository.findByIdAndUserId(
                NOTIFICATION_ID,
                anotherUserId
        )).thenReturn(Optional.empty());

        assertThrows(
                NotificationNotFoundException.class,
                () -> service.markAsRead(NOTIFICATION_ID)
        );

        verify(notificationRepository, never())
                .findById(anyLong());
    }

    // ==========================================
    // 8. NONEXISTENT NOTIFICATION
    // ==========================================

    @Test
    void shouldRejectNonexistentNotification() {

        Long invalidId = 999L;

        when(currentUserService.getCurrentUserId())
                .thenReturn(USER_ID);

        when(notificationRepository.markAsRead(
                eq(invalidId),
                eq(USER_ID),
                any(LocalDateTime.class)
        )).thenReturn(0);

        when(notificationRepository.findByIdAndUserId(
                invalidId,
                USER_ID
        )).thenReturn(Optional.empty());

        assertThrows(
                NotificationNotFoundException.class,
                () -> service.markAsRead(invalidId)
        );
    }

    // ==========================================
    // 9. BULK MARK ALL AS READ
    // ==========================================

    @Test
    void shouldMarkAllNotificationsAsRead() {

        when(currentUserService.getCurrentUserId())
                .thenReturn(USER_ID);

        when(notificationRepository.markAllAsRead(
                eq(USER_ID),
                any(LocalDateTime.class)
        )).thenReturn(10);

        var response =
                service.markAllAsRead();

        assertEquals(
                10,
                response.updatedCount()
        );
    }

    // ==========================================
    // 10. NO UNREAD NOTIFICATIONS
    // ==========================================

    @Test
    void shouldReturnZeroWhenAllNotificationsAreRead() {

        when(currentUserService.getCurrentUserId())
                .thenReturn(USER_ID);

        when(notificationRepository.markAllAsRead(
                eq(USER_ID),
                any(LocalDateTime.class)
        )).thenReturn(0);

        var response =
                service.markAllAsRead();

        assertEquals(
                0,
                response.updatedCount()
        );
    }

    // ==========================================
    // 11. INVALID PAGE NUMBER
    // ==========================================

    @Test
    void shouldRejectNegativePageNumber() {

        var exception = assertThrows(
                ResponseStatusException.class,
                () -> service.getMyNotifications(
                        -1, 20, false
                )
        );

        assertEquals(
                400,
                exception.getStatusCode().value()
        );

        verifyNoInteractions(
                notificationRepository
        );
    }

    // ==========================================
    // 12. INVALID PAGE SIZE
    // ==========================================

    @Test
    void shouldRejectZeroPageSize() {

        var exception = assertThrows(
                ResponseStatusException.class,
                () -> service.getMyNotifications(
                        0, 0, false
                )
        );

        assertEquals(
                400,
                exception.getStatusCode().value()
        );

        verifyNoInteractions(
                notificationRepository
        );
    }

    // ==========================================
    // 13. OVERSIZED PAGE
    // ==========================================

    @Test
    void shouldRejectOversizedPage() {

        var exception = assertThrows(
                ResponseStatusException.class,
                () -> service.getMyNotifications(
                        0, 101, false
                )
        );

        assertEquals(
                400,
                exception.getStatusCode().value()
        );

        verifyNoInteractions(
                notificationRepository
        );
    }

    // ==========================================
    // 14. EXCESSIVE PAGE NUMBER
    // ==========================================

    @Test
    void shouldRejectExcessivePageNumber() {

        var exception = assertThrows(
                ResponseStatusException.class,
                () -> service.getMyNotifications(
                        10001, 20, false
                )
        );

        assertEquals(
                400,
                exception.getStatusCode().value()
        );

        verifyNoInteractions(
                notificationRepository
        );
    }
}
