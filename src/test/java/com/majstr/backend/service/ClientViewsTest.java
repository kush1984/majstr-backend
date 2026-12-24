package com.majstr.backend.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Deep review A2 (2026-12-23): the «відкрив» stamp never runs inside the page's transaction — it is handed over after
 * the commit — and whatever goes wrong with it never reaches the client's page.
 */
class ClientViewsTest {

    private final ClientViewStamp stamp = mock(ClientViewStamp.class);
    private final ClientViews views = new ClientViews(new AfterCommit(), stamp);

    @AfterEach
    void clear() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void insideAPageTransaction_theStampWaitsForTheCommit() {
        UUID id = UUID.randomUUID();
        TransactionSynchronizationManager.initSynchronization();

        views.opened(List.of(id));

        verify(stamp, never()).stamp(any());
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(stamp).stamp(List.of(id));
    }

    @Test
    void aStampThatFails_neverFailsThePage() {
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("no connection")).when(stamp).stamp(any());

        assertThatCode(() -> views.opened(List.of(UUID.randomUUID()))).doesNotThrowAnyException();
    }
}
