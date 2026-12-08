package com.majstr.backend.dto;

import jakarta.validation.constraints.NotNull;

/** The admin's beta switches for one master (V233). One today: «Розмітка на фото». */
public record AdminBetaRequest(@NotNull Boolean photoMarkup) {}
