package com.lee.AllInOneStocks.global.common;

/** A well-formed order cannot be filled under current account or market conditions. */
public class OrderRejectedException extends IllegalArgumentException {
    public OrderRejectedException(String reason) {
        super(reason);
    }
}
