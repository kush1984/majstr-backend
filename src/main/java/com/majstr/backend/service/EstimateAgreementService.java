package com.majstr.backend.service;

import com.majstr.backend.dto.EstimateResponse;
import com.majstr.backend.service.nudge.NudgeService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * «Він погодився» → «Погоджено усно» (iteration-assistant-4, owner 2026-12-23): the master marks a price the client
 * agreed to by word. His estimate (or 404/403 before anything changes), then the signature's own door
 * ({@link PublicEstimateService#agreeOffline}) — so the snapshot, the economy, the acts and ReopenGuard treat it like
 * any SIGNED — and a nudge event for the admin. No push, no Telegram: he did it himself.
 */
@Service
@RequiredArgsConstructor
public class EstimateAgreementService {

    private final EstimateService estimates;
    private final PublicEstimateService signatures;
    private final NudgeService nudges;

    public EstimateResponse agreeOffline(UUID estimateId, UUID ownerId) {
        estimates.get(estimateId, ownerId);
        signatures.agreeOffline(estimateId);
        nudges.recordAgreed(ownerId, estimateId);
        return estimates.get(estimateId, ownerId);
    }
}
