package com.happyericsix.stocktracker.service;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 本体同步契约（ONTOLOGY-PRD FR3，2026-11-28 一期）：ExecutionContract 的封闭常量集
 * 必须与本体源派生的快照（ontology/generated/vocab_snapshot.json）逐字一致。
 *
 * <p>两个方向的漂移都在这里被拦：
 * <ol>
 *   <li>只加了 Java 常量没加本体词条 → "未入本体的常量"红灯；</li>
 *   <li>改了本体词条没同步 Java → 值不一致红灯。</li>
 * </ol>
 * Python 侧的对称测试见 {@code python-data-service/tests/test_ontology_sync.py}
 * （那里还多钉一层"快照忠实于 YAML"）。
 *
 * <p>背景：本项目已经因为"两边字符串各写一份"栽过跟头（user_id/user_name 那次，
 * 静默故障）；二期将把本类守卫的常量段改为生成区，一期先以反射比对钉住现状，
 * 避免与在途功能改动冲突。
 */
class OntologySyncTest {

    private static final Path SNAPSHOT = Path.of("ontology", "generated", "vocab_snapshot.json");

    private static Map<String, String> contractConstants() throws IllegalAccessException {
        Map<String, String> constants = new HashMap<>();
        for (Field field : ExecutionContract.class.getDeclaredFields()) {
            if (field.getType() == String.class
                    && java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                field.setAccessible(true);
                constants.put(field.getName(), (String) field.get(null));
            }
        }
        return constants;
    }

    private static JsonNode snapshot() throws Exception {
        assertTrue(Files.exists(SNAPSHOT),
                "缺 " + SNAPSHOT + " —— 先跑 python-data-service/scripts/gen_ontology.py");
        return new ObjectMapper().readTree(Files.readString(SNAPSHOT));
    }

    @Test
    void constantsMatchOntologySnapshot() throws Exception {
        JsonNode root = snapshot();
        Map<String, String> constants = contractConstants();

        root.path("vocabularies").properties().forEach(entry -> {
            String vocab = entry.getKey();
            entry.getValue().properties().forEach(term -> {
                String constant = term.getKey();
                String expected = term.getValue().asText();
                String actual = constants.get(constant);
                assertNotNull(actual, vocab + "：ExecutionContract 缺常量 " + constant
                        + "（本体词条已声明）");
                assertEquals(expected, actual,
                        vocab + "." + constant + "：代码与本体源不一致");
            });
        });
    }

    @Test
    void noUncapturedConstants() throws Exception {
        JsonNode root = snapshot();
        Map<String, String> constants = contractConstants();

        Set<String> captured = new HashSet<>();
        Set<String> prefixes = new HashSet<>();
        root.path("vocabularies").properties().forEach(entry ->
                entry.getValue().properties().forEach(term -> captured.add(term.getKey())));
        root.path("_meta").path("prefixes").properties().forEach(entry -> {
            String prefix = entry.getValue().asText("");
            if (!prefix.isEmpty()) {
                prefixes.add(prefix);
            }
        });
        Set<String> metaExcludes = new HashSet<>();
        root.path("_meta").path("meta_excludes").forEach(node -> metaExcludes.add(node.asText()));

        for (Map.Entry<String, String> field : constants.entrySet()) {
            boolean matchesPrefix = prefixes.stream().anyMatch(field.getKey()::startsWith);
            if (matchesPrefix && !captured.contains(field.getKey())
                    && !metaExcludes.contains(field.getKey())) {
                throw new AssertionError("ExecutionContract 存在未入本体的常量 "
                        + field.getKey() + "=" + field.getValue()
                        + "：先在 ontology/vocabularies.yaml 加词条并跑生成器，再提交代码");
            }
        }
    }
}
