package com.majstr.backend.entity;

/**
 * What a PRO checkout's «Продовжувати автоматично» came to (V243). Null on the payment = the master
 * did not ask to save the card. {@link #PENDING} until monobank hands over a token (the webhook's
 * {@code walletData}, or the hourly reconcile asking again); {@link #SAVED} once it did — auto-renew
 * is on from then; {@link #FAILED} when monobank refused or never tokenized it, and the master is told.
 */
public enum CardSave {
    PENDING,
    SAVED,
    FAILED
}
