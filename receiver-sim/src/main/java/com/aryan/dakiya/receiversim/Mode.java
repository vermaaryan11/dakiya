package com.aryan.dakiya.receiversim;

/** How the fake receiver behaves. */
public enum Mode {
    /** Record the ID, wait delayMs, reply 200. */
    HEALTHY,
    /** Record nothing, reply 503. */
    DOWN,
    /**
     * First time an ID arrives: record it, then hang for 15 seconds so the sender gives up
     * (the "reply" is lost). Every later time: reply 200 at once.
     */
    LOSE_REPLY
}
