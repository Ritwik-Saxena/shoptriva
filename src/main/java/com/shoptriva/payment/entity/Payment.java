package com.shoptriva.payment.entity;

import com.shoptriva.common.entity.BaseEntity;
import com.shoptriva.order.entity.Order;
import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(
        name = "payments",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_payment_order_initiation_key",
                        columnNames = {"order_id", "initiation_key"}
                ),
                @UniqueConstraint(
                        name = "uk_payment_provider_order",
                        columnNames = {"provider", "provider_order_id"}
                )
        },
        indexes = {
                @Index(
                        name = "idx_payment_order_status",
                        columnList = "order_id,status"
                ),
                @Index(
                        name = "idx_payment_status_updated",
                        columnList = "status,updated_at"
                )
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Payment extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // ShopTriva order associated with this payment session
    @ManyToOne(
            fetch = FetchType.LAZY,
            optional = false
    )
    @JoinColumn(
            name = "order_id",
            nullable = false,
            updatable = false
    )
    private Order order;

    // Payment gateway used for this session
    @Enumerated(EnumType.STRING)
    @Column(
            nullable = false,
            length = 30,
            updatable = false
    )
    private PaymentProvider provider;

    // Amount in minor currency units (paise for INR)
    @Column(
            name = "amount_minor",
            nullable = false,
            updatable = false
    )
    private Long amountMinor;

    // ISO currency code, for example INR
    @Column(
            nullable = false,
            length = 3,
            updatable = false
    )
    private String currency;

    // Gateway-generated order identifier
    // Null until the gateway order is created
    @Column(
            name = "provider_order_id",
            length = 100
    )
    private String providerOrderId;

    // Prevents duplicate payment initiation requests
    @Column(
            name = "initiation_key",
            nullable = false,
            length = 36,
            updatable = false
    )
    private String initiationKey;

    // Current lifecycle status of the payment session
    @Enumerated(EnumType.STRING)
    @Column(
            nullable = false,
            length = 30
    )
    private PaymentStatus status;

    // Protects against concurrent updates
    @Version
    private Long version;
}
