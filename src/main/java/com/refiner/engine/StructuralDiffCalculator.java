package com.refiner.engine;

import com.refiner.model.ProposalDoc;
import java.util.*;
import java.util.regex.Pattern;

public final class StructuralDiffCalculator {
    private static final Pattern WORD = Pattern.compile("\\p{IsHan}+|[\\p{IsLatin}0-9]+");

    public double diff(ProposalDoc a, ProposalDoc b) {
        double sum = 5 * distance(List.of(a.title()), List.of(b.title()))
                + 10 * distance(List.of(a.oneLiner()), List.of(b.oneLiner()))
                + 15 * distance(List.of(a.targetUserAndScenario()), List.of(b.targetUserAndScenario()))
                + 15 * distance(a.coreAssumptions(), b.coreAssumptions())
                + 30 * distance(a.solutionDesign(), b.solutionDesign())
                + 10 * distance(a.scopeBoundaries(), b.scopeBoundaries())
                + 15 * distance(risks(a), risks(b));
        return sum / 100;
    }

    private List<String> risks(ProposalDoc doc) {
        return doc.keyRisksAndMitigations().stream().map(p -> p.risk() + " " + p.mitigation()).toList();
    }

    private double distance(List<String> a, List<String> b) {
        var left = tokens(a);
        var right = tokens(b);
        int total = left.size() + right.size();
        if (total == 0) return 0;
        left.retainAll(right);
        return 1 - (double) left.size() / (total - left.size());
    }

    private Set<String> tokens(List<String> fields) {
        var set = new HashSet<String>();
        for (String field : fields) {
            var matcher = WORD.matcher(field.toLowerCase(Locale.ROOT));
            while (matcher.find()) {
                String word = matcher.group();
                if (Character.UnicodeScript.of(word.codePointAt(0)) == Character.UnicodeScript.HAN) {
                    int[] points = word.codePoints().toArray();
                    if (points.length == 1) set.add(word);
                    for (int i = 1; i < points.length; i++) set.add(new String(points, i - 1, 2));
                } else set.add(word);
            }
        }
        return set;
    }
}
