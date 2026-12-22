package com.majstr.backend.controller;

import com.majstr.backend.dto.PublicTradeCatalog;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.security.ClientIp;
import com.majstr.backend.service.AbuseLimits;
import com.majstr.backend.service.PublicTradeCatalogService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/public/trade-catalog")
@RequiredArgsConstructor
@Tag(name = "Public trade catalog", description = "The library behind the site's trade pages — names and units, no prices")
public class PublicTradeCatalogController {

    private final PublicTradeCatalogService service;
    private final AbuseLimits abuseLimits;

    @Operation(summary = "A trade's library positions and default bundles, without prices (anonymous, rate-limited)")
    @GetMapping("/{trade}")
    public PublicTradeCatalog get(@PathVariable Trade trade, HttpServletRequest http) {
        abuseLimits.requireAnonymous(ClientIp.of(http));
        return service.forTrade(trade);
    }
}
