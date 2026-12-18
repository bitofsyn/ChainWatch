package com.chainwatch.backend.ops.api;

import com.chainwatch.backend.ops.service.PipelineStatusService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ops/pipeline")
public class PipelineStatusController {

    private final PipelineStatusService pipelineStatusService;

    public PipelineStatusController(PipelineStatusService pipelineStatusService) {
        this.pipelineStatusService = pipelineStatusService;
    }

    @GetMapping
    public PipelineStatusResponse getPipelineStatus() {
        return pipelineStatusService.status();
    }
}
