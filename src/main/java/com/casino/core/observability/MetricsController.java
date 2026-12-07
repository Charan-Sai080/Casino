package com.casino.core.observability;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Exposes Prometheus text format metrics for scraping.
 */
@RestController
@RequestMapping("/api/metrics")
public class MetricsController {

    private static final MediaType PROMETHEUS_TEXT_MEDIA_TYPE =
            MediaType.parseMediaType("text/plain; version=0.0.4; charset=utf-8");

    private final CasinoMetricsRegistry casinoMetricsRegistry;

    public MetricsController(CasinoMetricsRegistry casinoMetricsRegistry) {
        this.casinoMetricsRegistry = casinoMetricsRegistry;
    }

    @GetMapping("/prometheus")
    public ResponseEntity<String> prometheus() {
        return ResponseEntity.ok()
                .contentType(PROMETHEUS_TEXT_MEDIA_TYPE)
                .body(casinoMetricsRegistry.renderPrometheusText());
    }
}
