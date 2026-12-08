package com.majstr.backend.service;

import com.majstr.backend.feature.PhotoMarkupAccess;

import com.majstr.backend.dto.AdminBetaFeedbackRow;
import com.majstr.backend.entity.BetaFeature;
import com.majstr.backend.entity.BetaFeedback;
import com.majstr.backend.entity.User;
import com.majstr.backend.exception.BetaFeatureException;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.repository.BetaFeedbackRepository;
import com.majstr.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * «Написати відгук» from a beta screen (V233). Only a master the beta is on for may write about it —
 * a note about a feature he cannot see is not a note we can act on.
 */
@Service
@RequiredArgsConstructor
public class BetaFeedbackService {

    private final BetaFeedbackRepository feedbackRepository;
    private final UserRepository userRepository;

    @Transactional
    public void submit(UUID userId, BetaFeature feature, String text) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));
        if (feature == BetaFeature.PHOTO_MARKUP && !PhotoMarkupAccess.allowed(user)) {
            throw BetaFeatureException.notEnabled();
        }
        String value = text == null ? "" : text.trim();
        if (value.isEmpty()) {
            throw BetaFeatureException.invalid("error.beta.feedback-empty");
        }
        feedbackRepository.save(BetaFeedback.builder()
                .userId(userId)
                .feature(feature)
                .text(value.length() > 2000 ? value.substring(0, 2000) : value)
                .build());
    }

    /** The newest 200, with who wrote each. */
    @Transactional(readOnly = true)
    public List<AdminBetaFeedbackRow> recent() {
        List<BetaFeedback> rows = feedbackRepository.findTop200ByOrderByCreatedAtDesc();
        Map<UUID, User> users = userRepository.findAllById(rows.stream().map(BetaFeedback::getUserId).distinct().toList())
                .stream().collect(Collectors.toMap(User::getId, Function.identity()));
        return rows.stream().map(r -> {
            User u = users.get(r.getUserId());
            return new AdminBetaFeedbackRow(r.getId(), r.getUserId(),
                    u == null ? null : u.getEmail(), u == null ? null : u.getFullName(),
                    r.getFeature(), r.getText(), r.getCreatedAt());
        }).toList();
    }
}
