package com.aron.studio.controller;

import com.aron.studio.data.Response;
import com.aron.studio.data.dto.flink.DeployScriptDTO;
import com.aron.studio.data.flink.LocalSqlGrammarChecker;
import org.apache.commons.io.FileUtils;
import org.apache.flink.configuration.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class FlinkControllerTest {

    @BeforeEach
    void setUp() {
    }

    @AfterEach
    void tearDown() {
    }

    @Test
    void deployScriptLocal() throws Exception {
        String yaml = FileUtils.readFileToString(new File("src/main/resources/flink/config/local/config.yaml"), "UTF-8");
        // String script = FileUtils.readFileToString(new File("src/main/resources/flink/sql/flink.sql"), "UTF-8");
        String script = FileUtils.readFileToString(new File("src/main/resources/flink/sql/create_table_as_select.sql"), "UTF-8");

        FlinkController controller = new FlinkController();
        DeployScriptDTO deployScriptDTO = new DeployScriptDTO();
        deployScriptDTO.setScript(script);
        deployScriptDTO.setConfigYaml(yaml);
        deployScriptDTO.setExecutionConfig(Map.of(
                "rest.bind-port", "8081",
                "rest.bind-address", "0.0.0.0",
                "taskmanager.log.path", "logs/studio.log",
                "web.log.path", "logs/studio.log"));

        Response<Map<String, String>> response = controller.deployScriptLocal(deployScriptDTO);
        System.out.println(response);

        Thread.sleep(Long.MAX_VALUE);
    }

    /**
     * 遍历 src/main/resources/flink/sql/grammarCheck 下的所有脚本：
     * ok_*.sql 必须校验通过；fail_*.sql 必须失败，且返回"第几条 + 原始 SQL + 异常类型 + 失败原因"。
     * 所有问题先收集、最后统一断言，避免第一个失败就中断后续覆盖。
     */
    @Test
    void grammarCheck() throws Exception {
        Path dir = Path.of("src/main/resources/flink/sql/grammarCheck");
        assertTrue(Files.isDirectory(dir), "测试脚本目录不存在: " + dir.toAbsolutePath());

        List<Path> sqlFiles;
        try (Stream<Path> stream = Files.list(dir)) {
            sqlFiles =
                    stream.filter(p -> p.getFileName().toString().endsWith(".sql"))
                            .sorted()
                            .collect(Collectors.toList());
        }
        assertFalse(sqlFiles.isEmpty(), "目录下没有 .sql 测试脚本");

        int okCount = 0;
        int failCount = 0;
        List<String> problems = new ArrayList<>();

        for (Path file : sqlFiles) {
            String name = file.getFileName().toString();
            String script = Files.readString(file, StandardCharsets.UTF_8);

            Configuration conf = new Configuration();
            conf.setString("parallelism.default", "1");

            LocalSqlGrammarChecker.Result result = LocalSqlGrammarChecker.check(script, conf);
            LocalSqlGrammarChecker.Failure failure = result.failure();

            if (name.startsWith("ok_")) {
                if (result.passed()) {
                    okCount++;
                    System.out.printf(
                            "[OK-SUCCESS]  %-28s statements=%d executed=%d explained=%d%n",
                            name, result.statements(), result.executed(), result.explained());
                } else {
                    problems.add(
                            name + " 应该通过但失败: statement #" + failure.index() + " "
                                    + failure.errorType() + " | " + oneLine(failure.reason()));
                }
            } else if (name.startsWith("fail_")) {
                if (result.passed()) {
                    problems.add(name + " 应该失败但通过了（覆盖缺口）");
                } else {
                    if (failure.index() < 1) {
                        problems.add(name + " 失败语句序号异常: " + failure.index());
                    }
                    if (failure.sql() == null || failure.sql().isBlank()) {
                        problems.add(name + " 未返回失败的 SQL");
                    }
                    if (failure.reason() == null || failure.reason().isBlank()) {
                        problems.add(name + " 未返回失败原因");
                    }
                    if (failure.errorType() == null || failure.errorType().isBlank()) {
                        problems.add(name + " 未返回异常类型");
                    }
                    failCount++;
                    System.out.printf(
                            "[FAIL-CASE]    %-28s statement #%d%n    errorType: %s%n    reason   : %s%n    sql      : %s%n",
                            name,
                            failure.index(),
                            failure.errorType(),
                            oneLine(failure.reason()),
                            oneLine(failure.sql()));
                }
            } else {
                problems.add(name + " 命名不规范：必须以 ok_ 或 fail_ 开头");
            }
        }

        System.out.printf(
                "%n=== grammarCheck 覆盖: ok=%d, fail=%d, total=%d, problems=%d ===%n",
                okCount, failCount, sqlFiles.size(), problems.size());
        assertTrue(problems.isEmpty(), "存在以下问题:\n  - " + String.join("\n  - ", problems));
    }

    /** 接口返回值契约：通过时 status=OK；失败时必须能定位到具体语句并带出原始错误 */
    @Test
    void grammarCheckResponseContract() {
        // 1) 通过
        DeployScriptDTO okDto = new DeployScriptDTO();
        okDto.setScript(
                "CREATE TABLE t (id BIGINT) WITH ('connector'='print');\n"
                        + "-- 注释行\n"
                        + "SET 'parallelism.default' = '1';\n");
        okDto.setExecutionConfig(Map.of("parallelism.default", "1"));

        Response<Map<String, String>> okResponse = new FlinkController().grammarCheck(okDto);
        System.out.println("ok response      = " + okResponse);
        assertTrue(okResponse.isSuccess());
        assertEquals("OK", okResponse.getData().get("status"));
        assertEquals("2", okResponse.getData().get("statements"));

        // 2) 失败：第 3 条语句引用了不存在的列
        DeployScriptDTO failDto = new DeployScriptDTO();
        failDto.setScript(
                "CREATE TABLE src (id BIGINT, name STRING) WITH ('connector'='datagen');\n"
                        + "CREATE TABLE snk (id BIGINT, name STRING) WITH ('connector'='print');\n"
                        + "INSERT INTO snk SELECT id, no_such_col FROM src;\n");
        failDto.setExecutionConfig(Map.of("parallelism.default", "1"));

        Response<Map<String, String>> failResponse = new FlinkController().grammarCheck(failDto);
        System.out.println("failure response = " + failResponse);

        assertFalse(failResponse.isSuccess(), "校验失败时 success 必须为 false");
        Map<String, String> data = failResponse.getData();
        assertNotNull(data, "失败时也必须返回 data");
        assertEquals("FAILED", data.get("status"));
        assertEquals("3", data.get("failedIndex"), "失败的应该是第 3 条语句");
        assertNotNull(data.get("failedSql"), "必须返回失败的 SQL");
        assertTrue(data.get("failedSql").contains("no_such_col"), "失败 SQL 应包含出错的列");
        assertNotNull(data.get("errorType"), "必须返回异常类型");
        assertNotNull(data.get("reason"), "必须返回失败原因");
        assertTrue(data.get("reason").contains("no_such_col"), "失败原因里应指出出错的列");
        assertNotNull(data.get("rawError"), "必须返回原始错误信息");
        assertNotNull(failResponse.getMsg(), "msg 不能为空");
    }

    /** 健壮性：连续多次校验应稳定通过，且不累积线程（校验不提交作业，不该留下常驻线程） */
    @Test
    void grammarCheckRepeatable() throws Exception {
        String script =
                Files.readString(
                        Path.of("src/main/resources/flink/sql/grammarCheck/ok_mixed_everything.sql"),
                        StandardCharsets.UTF_8);

        int before = Thread.activeCount();
        for (int i = 0; i < 10; i++) {
            Configuration conf = new Configuration();
            conf.setString("parallelism.default", "1");
            LocalSqlGrammarChecker.Result result = LocalSqlGrammarChecker.check(script, conf);
            assertTrue(
                    result.passed(),
                    "第 " + (i + 1) + " 次校验应通过: "
                            + (result.passed() ? "" : oneLine(result.failure().reason())));
        }
        int after = Thread.activeCount();
        System.out.printf("repeatable : 10 次校验全部通过, threads %d -> %d%n", before, after);
        assertTrue(
                after - before <= 5,
                "重复校验不应累积线程, before=" + before + " after=" + after);
    }

    /** 健壮性：并发校验（正常脚本 + 错误脚本交替）结果必须稳定、互不干扰 */
    @Test
    void grammarCheckConcurrent() throws Exception {
        String okScript =
                Files.readString(
                        Path.of("src/main/resources/flink/sql/grammarCheck/ok_ddl_and_insert.sql"),
                        StandardCharsets.UTF_8);
        String failScript =
                Files.readString(
                        Path.of("src/main/resources/flink/sql/grammarCheck/fail_unknown_column.sql"),
                        StandardCharsets.UTF_8);

        int tasks = 8;
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Boolean> expected = new ArrayList<>();
        List<Future<Boolean>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < tasks; i++) {
                boolean expectPass = i % 2 == 0;
                String script = expectPass ? okScript : failScript;
                expected.add(expectPass);
                // lambda 里只返回结果，断言放到主线程，避免异常被 ExecutionException 包住看不清
                futures.add(
                        pool.submit(
                                () -> {
                                    Configuration conf = new Configuration();
                                    conf.setString("parallelism.default", "1");
                                    return LocalSqlGrammarChecker.check(script, conf).passed();
                                }));
            }

            for (int i = 0; i < tasks; i++) {
                boolean actual = futures.get(i).get(120, TimeUnit.SECONDS);
                assertEquals(
                        expected.get(i),
                        actual,
                        "并发任务 #" + i + " 结果不符（期望 " + expected.get(i) + "，实际 " + actual + "）");
            }
        } finally {
            pool.shutdownNow();
        }
        System.out.printf("concurrent : %d 次并发校验全部符合预期%n", tasks);
    }

    private static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").trim();
    }

    @Test
    void testGrammar() {

    }

}