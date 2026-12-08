package com.aryan.dakiya.delivery;

/**
 * The life of a delivery.
 * <pre>
 *   PENDING -> QUEUED -> SENDING -> DELIVERED
 *      ^         |          |-----> DEAD (no attempts left)
 *      +---------+----------+  (attempt failed, or lease expired)
 *   DEAD -> PENDING when a person replays it
 * </pre>
 */
public enum DeliveryStatus {
    PENDING, QUEUED, SENDING, DELIVERED, DEAD
}
