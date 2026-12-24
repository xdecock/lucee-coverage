package io.github.xdecock.luceecoverage.analysis;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** How often each arm of a file's decisions ran, from the decisions and the hits per statement offset: a port of cfml/Branches.cfc. */
public final class Branches {

    private Branches() {
    }

    /** The counts of one arm. */
    public static final class ArmCount {
        public final String label;
        public final long hits;
        public final boolean measurable;
        public final boolean exact;

        ArmCount(String label, long hits, boolean measurable, boolean exact) {
            this.label = label;
            this.hits = hits;
            this.measurable = measurable;
            this.exact = exact;
        }
    }

    /** The counts of one decision: {@code reached} is -1 when it cannot be known. */
    public static final class Counted {
        public final String kind;
        public final int line;
        public final long reached;
        public final List<ArmCount> arms;
        public final int covered;
        public final int total;
        /** A decision of a region Lucee never logs (the pseudo-constructor of a component): nothing can be said about it, it is not reported. */
        public final boolean unlogged;
        /** The tested expression of the decision (null when it has none or no usable range): see {@link Spans#condition}. */
        public final Spans.Span condition;

        Counted(String kind, int line, long reached, List<ArmCount> arms, int covered, int total, boolean unlogged, Spans.Span condition) {
            this.kind = kind;
            this.line = line;
            this.reached = reached;
            this.arms = arms;
            this.covered = covered;
            this.total = total;
            this.unlogged = unlogged;
            this.condition = condition;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> decision = new LinkedHashMap<>();
            decision.put("kind", kind);
            decision.put("line", line);
            decision.put("reached", reached);
            List<Object> armMaps = new ArrayList<>();
            for (ArmCount arm : arms) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("label", arm.label);
                m.put("hits", arm.hits);
                m.put("measurable", arm.measurable);
                m.put("exact", arm.exact);
                armMaps.add(m);
            }
            decision.put("arms", armMaps);
            decision.put("covered", covered);
            decision.put("total", total);
            if (condition != null) {
                decision.put("condition", Spans.toMap(condition));
            }
            return decision;
        }
    }

    /** @param hits statement offset -> times it ran (every logged statement is in there, with 0 when it never ran) */
    public static List<Counted> count(List<Decisions.Decision> decisions, Map<Integer, Long> hits) {
        List<Counted> counted = new ArrayList<>();
        for (Decisions.Decision decision : decisions) {
            long reached = -1;
            if (decision.offset != null) {
                // An offset Lucee does not log is not 0 hits: how often the decision was reached is then unknown.
                Long found = hits.get(decision.offset);
                reached = found != null ? found : -1;
            } else if (decision.parent > 0) {
                // An else if is reached when its parent was and the parent's first arm did not run.
                Counted parent = counted.get(decision.parent - 1);
                if (parent.reached >= 0 && parent.arms.get(0).exact) {
                    reached = Math.max(0, parent.reached - parent.arms.get(0).hits);
                }
            }
            List<ArmCount> arms = new ArrayList<>();
            int covered = 0;
            int total = 0;
            for (Decisions.Arm arm : decision.arms) {
                long count = -1;
                if (arm.offset != null) {
                    Long found = hits.get(arm.offset);
                    count = found != null ? found : 0;
                } else if (arm.implicit && reached >= 0 && !arms.isEmpty() && arms.get(0).exact) {
                    // The else of an if without else block: reached, and the first arm did not run.
                    count = Math.max(0, reached - arms.get(0).hits);
                }
                boolean measurable = count >= 0;
                arms.add(new ArmCount(arm.label, measurable ? count : 0, measurable, measurable && arm.exact));
                if (measurable) {
                    total++;
                    if (count > 0) {
                        covered++;
                    }
                }
            }
            // An else if has no statement of its own: it is in the region of its parent.
            boolean unlogged = total == 0 && reached == -1
                && (decision.offset != null ? !hits.containsKey(decision.offset) : decision.parent > 0 && counted.get(decision.parent - 1).unlogged);
            counted.add(new Counted(decision.kind, decision.line, reached, arms, covered, total, unlogged, decision.condition));
        }
        return counted;
    }

    /** The lines (sorted, once each) of the decisions {@link #measurable} leaves out: reported as not measured, reason "pseudo-constructor". */
    public static List<Integer> unloggedLines(List<Counted> counted) {
        java.util.TreeSet<Integer> lines = new java.util.TreeSet<>();
        for (Counted decision : counted) {
            if (decision.unlogged) {
                lines.add(decision.line);
            }
        }
        return new ArrayList<>(lines);
    }

    /** What {@link #count} gave, without the decisions of a region Lucee never logs (see {@link Counted#unlogged}). */
    public static List<Counted> measurable(List<Counted> counted) {
        List<Counted> kept = new ArrayList<>();
        for (Counted decision : counted) {
            if (!decision.unlogged) {
                kept.add(decision);
            }
        }
        return kept;
    }
}
