package com.refiner.transport;

import com.refiner.Json;
import com.refiner.model.*;
import com.refiner.transport.AgentTransport.*;
import java.util.*;
import java.util.stream.*;

public final class JsonResponseValidator {
    public sealed interface Output permits Proposal, Reviews, Synthesis {}
    public record Proposal(ProposalDoc doc) implements Output {}
    public record Reviews(List<ReviewItem> items) implements Output {}
    public record Synthesis(List<SynthesisDecision> decisions, ProposalDoc nextProposal) implements Output {}
    private static final Set<String> FIELDS = Arrays.stream(ProposalDoc.class.getRecordComponents())
            .map(c -> c.getName()).collect(Collectors.toSet());

    public Output parse(AgentRole role, Request input, String content) throws Exception {
        String json = Objects.requireNonNull(content, "missing content").strip()
                .replaceFirst("(?i)^```(?:json)?\\s*", "").replaceFirst("```$", "").strip();
        return switch (input) {
            case Draft ignored -> new Proposal(check(Json.MAPPER.readValue(json, ProposalDoc.class), 1));
            case Review r -> {
                var items = List.of(Json.MAPPER.readValue(json, ReviewItem[].class));
                require(items.size() <= (role == AgentRole.CRITIC ? 4 : 3), "too many reviews");
                var ids = new HashSet<String>();
                for (var item : items) {
                    require(item.role() == role && item.category() != null && item.severity() != null,
                            "expected role " + role + ", category and severity");
                    String prefix = "R" + r.currentProposal().version() + "-" + role + "-";
                    require(item.id() != null && item.id().matches(prefix + "[0-9]{2}") && ids.add(item.id()),
                            "expected unique id like " + prefix + "01");
                    require(FIELDS.contains(item.targetField()), "invalid targetField: " + item.targetField());
                    text(item.claim(), item.reasoning(), item.suggestedChange());
                    require(r.rejectedLedger().stream().noneMatch(t -> t.targetField().equals(item.targetField())
                            && t.rejectedClaim().strip().equalsIgnoreCase(item.claim().strip())), "repeated rejectedClaim");
                }
                yield new Reviews(items);
            }
            case Synthesize s -> {
                var result = Json.MAPPER.readValue(json, Synthesis.class);
                check(result.nextProposal(), s.currentProposal().version() + 1);
                var missing = s.reviews().stream().map(ReviewItem::id).collect(Collectors.toSet());
                for (var decision : Objects.requireNonNull(result.decisions(), "missing decisions")) {
                    require(missing.remove(decision.reviewId()), "unknown or duplicate reviewId: " + decision.reviewId());
                    Objects.requireNonNull(decision.verdict(), "missing verdict");
                    text(decision.rationale());
                }
                require(missing.isEmpty(), "missing decisions for " + missing);
                yield new Synthesis(List.copyOf(result.decisions()), result.nextProposal());
            }
        };
    }

    private ProposalDoc check(ProposalDoc doc, int version) {
        require(doc != null && doc.version() == version, "expected proposal version " + version);
        text(doc.title(), doc.oneLiner(), doc.targetUserAndScenario());
        require(doc.coreAssumptions().size() >= 3, "need at least 3 coreAssumptions");
        for (var list : List.of(doc.coreAssumptions(), doc.solutionDesign(), doc.scopeBoundaries())) {
            require(!list.isEmpty(), "empty proposal list");
            list.forEach(JsonResponseValidator::text);
        }
        require(!doc.keyRisksAndMitigations().isEmpty(), "missing keyRisksAndMitigations");
        for (var pair : doc.keyRisksAndMitigations()) text(pair.risk(), pair.mitigation());
        return doc;
    }

    private static void text(String... values) {
        for (String value : values) require(value != null && !value.isBlank(), "required text is blank");
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalArgumentException(reason);
    }
}
