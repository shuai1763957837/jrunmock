package com.vip.jmock.mock;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleStateStoreTest {
    @TempDir
    Path dir;

    @Test
    void disableAndDeleteSurviveReloadOfDiskRules() throws Exception {
        Path file = dir.resolve("ok.mock.json");
        Files.write(file, (
                "["
                + "{ \"id\": \"keep\", \"className\": \"A\", \"method\": \"m\", \"returns\": 1, \"enabled\": true },"
                + "{ \"id\": \"off\", \"className\": \"A\", \"method\": \"n\", \"returns\": 2, \"enabled\": true },"
                + "{ \"id\": \"gone\", \"className\": \"A\", \"method\": \"p\", \"returns\": 3 }"
                + "]"
        ).getBytes(StandardCharsets.UTF_8));

        RuleLoader loader = new RuleLoader(new com.fasterxml.jackson.databind.ObjectMapper());
        List<MockRule> initial = loader.load(dir).getRules();
        assertEquals(3, initial.size());

        RuleStateStore.setEnabled(dir, "off", false);
        RuleStateStore.delete(dir, "gone");

        RuleLoadResult reloaded = loader.load(dir);
        assertTrue(reloaded.isValid());
        assertEquals(2, reloaded.getRules().size());
        MockRule keep = find(reloaded.getRules(), "keep");
        MockRule off = find(reloaded.getRules(), "off");
        assertTrue(keep.isEnabled());
        assertFalse(off.isEnabled());
        assertTrue(Files.isRegularFile(file));
        assertTrue(new String(Files.readAllBytes(file), StandardCharsets.UTF_8).contains("\"gone\""));
        assertTrue(Files.isRegularFile(RuleStateStore.path(dir)));
    }

    @Test
    void overlayWinsOverDiskEnabledFlag() throws Exception {
        Files.write(dir.resolve("ok.mock.json"),
                "{ \"id\": \"r1\", \"className\": \"A\", \"method\": \"m\", \"returns\": 1, \"enabled\": true }"
                        .getBytes(StandardCharsets.UTF_8));
        RuleStateStore.setEnabled(dir, "r1", false);
        List<MockRule> rules = new RuleLoader(new com.fasterxml.jackson.databind.ObjectMapper()).load(dir).getRules();
        assertEquals(1, rules.size());
        assertFalse(rules.get(0).isEnabled());
    }

    private static MockRule find(List<MockRule> rules, String id) {
        for (MockRule rule : rules) {
            if (id.equals(rule.getId())) {
                return rule;
            }
        }
        throw new AssertionError("missing " + id + " in " + rules);
    }
}
