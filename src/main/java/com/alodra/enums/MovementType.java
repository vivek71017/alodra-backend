package com.alodra.enums;

import com.alodra.entity.AuditLog;
import com.alodra.entity.Order;
import com.alodra.entity.OrderItem;
import com.alodra.service.OrderService;

/**
 * Minimum required set for manual admin operations (matches the spec exactly — no
 * SALE/CANCELLATION/REFUND variants added here, since those are already fully
 * traceable through the existing Order/OrderItem/AuditLog trail via
 * OrderService#checkout/restock/markRefunded and don't need a second, parallel log).
 */
public enum MovementType {
    STOCK_IN,
    STOCK_OUT,
    ADJUSTMENT
}
