package com.tomato.backend.entity;

public enum OfferStatus {
    PENDING,   // waiting for the rider
    ACCEPTED,
    DECLINED,  // the rider said no
    EXPIRED,   // the rider did not answer in time
    REVOKED    // the order was cancelled
}