package com.shoptriva.checkout.service;

import com.shoptriva.checkout.entity.ReservationStatus;
import com.shoptriva.checkout.entity.StockReservation;
import com.shoptriva.checkout.repository.StockReservationRepository;
import com.shoptriva.common.exception.InsufficientStockException;
import com.shoptriva.common.exception.InventoryNotFoundException;
import com.shoptriva.common.exception.ReservationConflictException;
import com.shoptriva.common.exception.OrderNotFoundException;
import com.shoptriva.common.exception.QuantityLimitException;
import com.shoptriva.inventory.entity.Inventory;
import com.shoptriva.inventory.repository.InventoryRepository;
import com.shoptriva.order.entity.Order;
import com.shoptriva.order.entity.OrderStatus;
import com.shoptriva.order.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;

@Service
@RequiredArgsConstructor
public class StockReservationServiceImpl
        implements StockReservationService {

    private final StockReservationRepository reservationRepository;
    private final InventoryRepository inventoryRepository;
    private final OrderRepository orderRepository;

    // ==================================================
    // 1. RESERVE STOCK
    // ==================================================

    @Override
    @Transactional
    public StockReservation reserve(
            Order order,
            Long productId,
            int quantity,
            Instant expiresAt
    ) {

        if (order == null
                || order.getId() == null
                || order.getStatus() != OrderStatus.PENDING) {

            throw new ReservationConflictException(
                    "A saved PENDING order is required"
            );
        }

        if (quantity <= 0) {
            throw new ReservationConflictException(
                    "Reservation quantity must be positive"
            );
        }

        // Acquire order lock to prevent concurrent cancellation
        order = lockOrder(order.getId());

        if (order.getStatus() != OrderStatus.PENDING) {
            throw new ReservationConflictException(
                    "A saved PENDING order is required"
            );
        }

        if (expiresAt == null
                || !expiresAt.isAfter(Instant.now())) {

            throw new ReservationConflictException(
                    "Reservation expiry must be in the future"
            );
        }

        Inventory inventory = inventoryRepository
                .findByProductId(productId)
                .orElseThrow(() ->
                        new InventoryNotFoundException(productId)
                );

        // Prevent duplicate reservations for the same product
        boolean alreadyExists = reservationRepository
                .findByOrderIdAndInventoryId(
                        order.getId(),
                        inventory.getId()
                )
                .isPresent();

        if (alreadyExists) {
            throw new ReservationConflictException(
                    "Reservation already exists for this product"
            );
        }

        int available = inventory.getAvailableQuantity();

        if (quantity > available) {
            throw new InsufficientStockException(
                    productId,
                    quantity,
                    available
            );
        }

        // Deduct available inventory during reservation
        inventory.setAvailableQuantity(
                available - quantity
        );

        StockReservation reservation =
                StockReservation.builder()
                        .order(order)
                        .inventory(inventory)
                        .quantity(quantity)
                        .status(ReservationStatus.RESERVED)
                        .expiresAt(expiresAt)
                        .build();

        StockReservation saved =
                reservationRepository.save(reservation);

        // Force version-aware inventory update
        inventoryRepository.flush();

        return saved;
    }

    // ==================================================
    // 2. COMMIT RESERVATIONS AFTER SUCCESSFUL PAYMENT
    // ==================================================

    // Standard reservation commitment
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void commitForOrder(Long orderId) {

        // Acquire lock before determining eligibility time
        Order order = lockOrder(orderId);

        commitReservations(order, Instant.now());
    }

    // Payment-specific commitment using a consistent timestamp
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void commitForOrder(
            Long orderId,
            Instant eligibilityTime
    ) {

        Order order = lockOrder(orderId);

        if (eligibilityTime == null
                || eligibilityTime.isAfter(Instant.now())) {

            throw new ReservationConflictException(
                    "Invalid reservation eligibility time"
            );
        }

        commitReservations(order, eligibilityTime);
    }

    // Shared commitment logic
    private void commitReservations(
            Order order,
            Instant eligibilityTime
    ) {

        if (order.getStatus() == OrderStatus.CANCELLED) {

            throw new ReservationConflictException(
                    "Cancelled order reservations cannot be committed"
            );
        }

        List<StockReservation> reservations =
                getReservationsOrThrow(order.getId());

        // Idempotency: repeated commitment is harmless
        boolean allCommitted = reservations.stream()
                .allMatch(reservation ->
                        reservation.getStatus()
                                == ReservationStatus.COMMITTED
                );

        if (allCommitted) {
            return;
        }

        if (order.getStatus() != OrderStatus.PENDING) {

            throw new ReservationConflictException(
                    "Order reservations cannot be committed"
            );
        }

        // Validate all reservations before modifying any
        for (StockReservation reservation : reservations) {

            if (reservation.getStatus()
                    != ReservationStatus.RESERVED) {

                throw new ReservationConflictException(
                        "Order reservations cannot be committed"
                );
            }

            // Use the same timestamp as payment eligibility check
            if (!reservation.getExpiresAt()
                    .isAfter(eligibilityTime)) {

                throw new ReservationConflictException(
                        "Reservation has expired"
                );
            }
        }

        // Commit all reservations
        for (StockReservation reservation : reservations) {

            reservation.setStatus(
                    ReservationStatus.COMMITTED
            );
        }

        // Inventory was already deducted during checkout.
        // Do not deduct inventory again.
        reservationRepository.flush();
    }

    // ==================================================
    // 3. RELEASE OR EXPIRE RESERVATIONS
    // ==================================================

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void releaseForOrder(
            Long orderId,
            ReservationStatus finalStatus
    ) {

        if (finalStatus != ReservationStatus.RELEASED
                && finalStatus != ReservationStatus.EXPIRED) {

            throw new ReservationConflictException(
                    "Invalid release status"
            );
        }

        Order order = lockOrder(orderId);

        List<StockReservation> reservations =
                getReservationsOrThrow(orderId);

        boolean alreadyReleased = reservations.stream()
                .allMatch(reservation ->
                        reservation.getStatus() == finalStatus
                );

        // Idempotency: do not restore inventory twice
        if (alreadyReleased) {
            return;
        }

        if (order.getStatus() != OrderStatus.PENDING) {

            throw new ReservationConflictException(
                    "Only pending orders can release reservations"
            );
        }

        Instant now = Instant.now();

        // Validate all reservations before restoring inventory
        for (StockReservation reservation : reservations) {

            if (reservation.getStatus()
                    != ReservationStatus.RESERVED) {

                throw new ReservationConflictException(
                        "Reservation cannot be released"
                );
            }

            if (finalStatus == ReservationStatus.EXPIRED
                    && reservation.getExpiresAt().isAfter(now)) {

                throw new ReservationConflictException(
                        "Reservation has not expired yet"
                );
            }
        }

        restoreStock(
                order,
                reservations,
                finalStatus
        );
    }

    // ==================================================
    // 4. EXPIRE RESERVATIONS
    // ==================================================

    @Override
    @Transactional(
            isolation = Isolation.READ_COMMITTED,
            timeout = 30
    )
    public boolean expireForOrder(Long orderId) {

        Order order = lockOrder(orderId);

        // Confirmed or cancelled orders cannot expire
        if (order.getStatus() != OrderStatus.PENDING) {
            return false;
        }

        List<StockReservation> reservations =
                getReservationsOrThrow(orderId);

        Instant now = Instant.now();

        boolean cannotExpire = reservations.stream()
                .anyMatch(reservation ->

                        reservation.getStatus()
                                != ReservationStatus.RESERVED

                                || reservation.getExpiresAt()
                                .isAfter(now)
                );

        if (cannotExpire) {
            return false;
        }

        // Restore inventory and cancel the expired order
        restoreStock(
                order,
                reservations,
                ReservationStatus.EXPIRED
        );

        return true;
    }

    // ==================================================
    // 5. ORDER LOCKING
    // ==================================================

    private Order lockOrder(Long orderId) {

        // Pessimistic write lock prevents conflicting
        // payment confirmation and reservation expiry
        return orderRepository
                .findForReservationUpdate(orderId)
                .orElseThrow(() ->
                        new OrderNotFoundException(orderId)
                );
    }

    // ==================================================
    // 6. RESTORE INVENTORY
    // ==================================================

    private void restoreStock(
            Order order,
            List<StockReservation> reservations,
            ReservationStatus finalStatus
    ) {

        // Maintain consistent inventory update ordering
        // to reduce deadlock risk
        reservations.sort(
                Comparator.comparing(
                        reservation ->
                                reservation.getInventory().getId()
                )
        );

        for (StockReservation reservation : reservations) {

            Inventory inventory = reservation.getInventory();

            int restoredQuantity = QuantityLimitException.add(
                    inventory.getAvailableQuantity(),
                    reservation.getQuantity()
            );

            inventory.setAvailableQuantity(
                    restoredQuantity
            );

            reservation.setStatus(finalStatus);
        }

        // Cancel order after inventory restoration
        order.setStatus(OrderStatus.CANCELLED);

        // Flush all pending entity changes.
        // @Version protects inventory and reservation updates.
        reservationRepository.flush();
    }

    // ==================================================
    // 7. SHARED RESERVATION LOOKUP
    // ==================================================

    private List<StockReservation> getReservationsOrThrow(
            Long orderId
    ) {

        List<StockReservation> reservations =
                reservationRepository
                        .findByOrderIdOrderByIdAsc(orderId);

        if (reservations.isEmpty()) {

            throw new ReservationConflictException(
                    "No reservations found for order " + orderId
            );
        }

        return reservations;
    }
}
