package com.shoptriva.common.exception;

public class PaymentGatewayException
        extends RuntimeException {

    private final boolean uncertainOutcome;

    public PaymentGatewayException(
            String message,
            boolean uncertainOutcome
    ) {
        super(message);
        this.uncertainOutcome = uncertainOutcome;
    }

    public PaymentGatewayException(
            String message,
            boolean uncertainOutcome,
            Throwable cause
    ) {
        super(message, cause);
        this.uncertainOutcome = uncertainOutcome;
    }

    public boolean isUncertainOutcome() {
        return uncertainOutcome;
    }
}
