package com.refiner.model;

import java.util.List;

public record ProposalDoc(
        int version,
        String title,
        String oneLiner,
        String targetUserAndScenario,
        List<String> coreAssumptions,
        List<String> solutionDesign,
        List<String> scopeBoundaries,
        List<RiskMitigation> keyRisksAndMitigations) {
    public ProposalDoc {
        coreAssumptions = List.copyOf(coreAssumptions);
        solutionDesign = List.copyOf(solutionDesign);
        scopeBoundaries = List.copyOf(scopeBoundaries);
        keyRisksAndMitigations = List.copyOf(keyRisksAndMitigations);
    }
}
