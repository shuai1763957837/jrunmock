package com.vip.jmock.mock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

public final class MockMetrics {
    private static final int DEFAULT_RECENT_LIMIT = 20;
    private static final int ARG_LIMIT = 256;

    private final ConcurrentHashMap<String, RuleMetrics> metrics = new ConcurrentHashMap<String, RuleMetrics>();
    private final int recentLimit;

    public MockMetrics() {
        this(DEFAULT_RECENT_LIMIT);
    }

    MockMetrics(int recentLimit) {
        this.recentLimit = Math.max(1, recentLimit);
    }

    public void record(String ruleId, Object[] args, String outcome) {
        if (ruleId == null || ruleId.trim().isEmpty()) {
            return;
        }
        RuleMetrics ruleMetrics = metrics.get(ruleId);
        if (ruleMetrics == null) {
            RuleMetrics created = new RuleMetrics(this.recentLimit);
            RuleMetrics existing = metrics.putIfAbsent(ruleId, created);
            ruleMetrics = existing == null ? created : existing;
        }
        ruleMetrics.record(args, outcome);
    }

    public Map<String, Object> snapshot() {
        List<String> ids = new ArrayList<String>(metrics.keySet());
        Collections.sort(ids);
        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
        for (String id : ids) {
            RuleMetrics ruleMetrics = metrics.get(id);
            if (ruleMetrics != null) {
                rows.add(ruleMetrics.snapshot(id, true));
            }
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("count", rows.size());
        out.put("metrics", rows);
        return out;
    }

    Map<String, Object> snapshotForRule(String ruleId) {
        RuleMetrics ruleMetrics = metrics.get(ruleId);
        if (ruleMetrics == null) {
            Map<String, Object> empty = new LinkedHashMap<String, Object>();
            empty.put("hitCount", 0L);
            empty.put("firstHitAt", null);
            empty.put("lastHitAt", null);
            return empty;
        }
        return ruleMetrics.snapshot(ruleId, false);
    }

    public void retainRuleIds(Set<String> activeRuleIds) {
        for (String id : new ArrayList<String>(metrics.keySet())) {
            if (!activeRuleIds.contains(id)) {
                metrics.remove(id);
            }
        }
    }

    public void clear() {
        metrics.clear();
    }

    private static List<String> safeArgs(Object[] args) {
        List<String> out = new ArrayList<String>();
        if (args == null) {
            return out;
        }
        for (Object arg : args) {
            out.add(safeToString(arg));
        }
        return out;
    }

    private static String safeToString(Object value) {
        if (value == null) {
            return "null";
        }
        String text;
        try {
            text = String.valueOf(value);
        } catch (Throwable ignored) {
            text = "<unprintable>";
        }
        if (text.length() > ARG_LIMIT) {
            return text.substring(0, ARG_LIMIT) + "...";
        }
        return text;
    }

    private static final class RuleMetrics {
        private final LongAdder hitCount = new LongAdder();
        private final AtomicLong firstHitAt = new AtomicLong(0L);
        private final AtomicLong lastHitAt = new AtomicLong(0L);
        private final HitSample[] recent;
        private int nextIndex;
        private int recentSize;

        RuleMetrics(int recentLimit) {
            this.recent = new HitSample[recentLimit];
        }

        void record(Object[] args, String outcome) {
            long now = System.currentTimeMillis();
            hitCount.increment();
            firstHitAt.compareAndSet(0L, now);
            lastHitAt.set(now);
            HitSample sample = new HitSample(now, Thread.currentThread().getName(), safeArgs(args), outcome);
            synchronized (this) {
                recent[nextIndex] = sample;
                nextIndex = (nextIndex + 1) % recent.length;
                if (recentSize < recent.length) {
                    recentSize++;
                }
            }
        }

        Map<String, Object> snapshot(String ruleId, boolean includeRecent) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("id", ruleId);
            out.put("hitCount", hitCount.sum());
            long first = firstHitAt.get();
            long last = lastHitAt.get();
            out.put("firstHitAt", first == 0L ? null : Long.valueOf(first));
            out.put("lastHitAt", last == 0L ? null : Long.valueOf(last));
            if (includeRecent) {
                out.put("recent", recentSnapshot());
            }
            return out;
        }

        private List<Map<String, Object>> recentSnapshot() {
            List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
            synchronized (this) {
                for (int i = 0; i < recentSize; i++) {
                    int index = (nextIndex - recentSize + i + recent.length) % recent.length;
                    HitSample sample = recent[index];
                    if (sample != null) {
                        rows.add(sample.toMap());
                    }
                }
            }
            return rows;
        }
    }

    private static final class HitSample {
        private final long at;
        private final String thread;
        private final List<String> args;
        private final String outcome;

        HitSample(long at, String thread, List<String> args, String outcome) {
            this.at = at;
            this.thread = thread;
            this.args = args;
            this.outcome = outcome;
        }

        Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("at", at);
            out.put("thread", thread);
            out.put("args", args);
            out.put("outcome", outcome);
            return out;
        }
    }
}
