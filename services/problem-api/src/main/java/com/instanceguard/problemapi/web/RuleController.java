package com.instanceguard.problemapi.web;

import com.instanceguard.problemapi.problem.ProblemReadService;
import com.instanceguard.problemapi.web.dto.RuleView;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Read-only rule catalogue for dashboard labels and filter options. */
@RestController
@RequestMapping("/api/v1/rules")
public class RuleController {

    private final ProblemReadService readService;

    public RuleController(ProblemReadService readService) {
        this.readService = readService;
    }

    @GetMapping
    public List<RuleView> rules() {
        return readService.rules();
    }
}
