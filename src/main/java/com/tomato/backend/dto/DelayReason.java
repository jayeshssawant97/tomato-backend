package com.tomato.backend.dto;

public enum DelayReason {
    PAYMENT_PENDING("Waiting for the payment to be confirmed took extra time."),
    RESTAURANT_SLOW_PREP("The restaurant needed longer than usual to prepare the food."),
    NO_RIDER_AVAILABLE("No free rider was available near the restaurant."),
    RIDER_NOT_ACCEPTING("Riders were offered the order but did not accept it."),
    RIDER_SLOW_PICKUP("The rider needed longer than expected to reach the restaurant."),
    RIDER_SLOW_DELIVERY("The trip from the restaurant to the customer took longer than expected."),
    RIDER_OFFLINE("The rider's phone has stopped sending its location.");

    private final String explanation;

    DelayReason(String explanation) {
        this.explanation = explanation;
    }

    public String explanation() {
        return explanation;
    }
}
