package com.aron.studio.data.flink;

import lombok.extern.slf4j.Slf4j;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.table.api.ExplainFormat;
import org.apache.flink.table.api.bridge.java.StreamTableEnvironment;
import org.apache.flink.table.api.internal.TableEnvironmentInternal;
import org.apache.flink.table.operations.CreateTableASOperation;
import org.apache.flink.table.operations.ModifyOperation;
import org.apache.flink.table.operations.Operation;
import org.apache.flink.table.operations.QueryOperation;
import org.apache.flink.table.operations.StatementSetOperation;
import org.apache.flink.table.operations.command.SetOperation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * SQL 语法/语义校验器：<b>只校验，不提交任何作业</b>。
 *
 * <p>分级策略（不启动 MiniCluster、不生成 JobGraph、不落地任何数据）：
 *
 * <ul>
 *   <li><b>DDL / SHOW / USE / EXPLAIN</b>（非 job 产生者）：走 {@code executeSql} 就地执行，
 *       只改内存 CatalogManager / TableConfig，这样后面的语句能引用前面建的表。
 *   <li><b>SET</b>：{@code executeSql} 不支持 SET，直接写 {@code TableConfig}。
 *   <li><b>INSERT / SELECT</b>：只执行 {@code EXPLAIN <sql>}，让 planner 完整编译出执行计划，不提交。
 *   <li><b>EXECUTE STATEMENT SET</b>：展开成内部的 {@code ModifyOperation} 列表再 explain
 *       （多条 INSERT 时 "EXPLAIN ..." 会被 executeSql 当成多条语句拒绝）。
 *   <li><b>CREATE TABLE AS SELECT</b>：不支持 {@code EXPLAIN CREATE TABLE ... AS}，直接 explain Operation。
 * </ul>
 *
 * <p>校验边界：不连接真实数据源（datagen/jdbc 连通性不校验），不检查运行时错误。
 */
@Slf4j
public final class LocalSqlGrammarChecker {

    private LocalSqlGrammarChecker() {
    }

    /** 校验失败详情：第几条、原始 SQL、Flink 原始异常类型与信息、原始异常本身（用于打完整堆栈） */
    public record Failure(int index, String sql, String errorType, String reason, Throwable cause) {
    }

    /** 校验结果；{@code failure == null} 表示通过 */
    public record Result(int statements, int executed, int explained, Failure failure) {
        public boolean passed() {
            return failure == null;
        }
    }

    public static Result check(String script, Configuration configuration) throws Exception {
        // 只有注释/空白的脚本没有任何语句。SqlStatementReader 末尾分支会把注释当成一条语句去 parse，
        // 从而抛 SqlParserEOFException，这里提前短路（顺便省掉一次 planner 初始化）
        if (isEffectivelyEmpty(script)) {
            log.info("grammar check: script contains only comments/whitespace, nothing to check");
            return new Result(0, 0, 0, null);
        }

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment(configuration);
        StreamTableEnvironment tableEnv = StreamTableEnvironment.create(env);
        TableEnvironmentInternal internalEnv = (TableEnvironmentInternal) tableEnv;

        int statements = 0;
        int executed = 0;
        int explained = 0;

        // 必须"取一条、校验一条"：DDL 先就地执行，后面语句解析时表才存在
        LocalSqlScriptRunner.SqlStatementReader reader =
                LocalSqlScriptRunner.statementIterator(script, internalEnv.getParser());
        while (true) {
            LocalSqlScriptRunner.SqlStatement statement;
            try {
                if (!reader.hasNext()) {
                    break;
                }
                statement = reader.next();
            } catch (Throwable t) {
                // 语法/语义解析阶段就失败（例如语法错、EXECUTE 块缺 END），此时还拿不到 SqlStatement
                statements++;
                String failedSql = reader.currentStatement();
                log.error(
                        "grammar check #{} parse failed: {}\n--- sql ---\n{}",
                        statements,
                        t.toString(),
                        failedSql,
                        t);
                return new Result(
                        statements,
                        executed,
                        explained,
                        new Failure(
                                statements,
                                failedSql,
                                t.getClass().getName(),
                                describe(t),
                                t));
            }
            statements++;
            try {
                String handling = checkOne(tableEnv, internalEnv, statement);
                if ("executed".equals(handling)) {
                    executed++;
                } else {
                    explained++;
                }
                log.info(
                        "grammar check #{}: {} -> {}\n--- sql ---\n{}",
                        statements,
                        statement.operation().getClass().getSimpleName(),
                        handling,
                        statement.sql());
            } catch (Throwable t) {
                // 打完整堆栈（含 Flink 原始异常链）
                log.error(
                        "grammar check #{} failed: {}\n--- sql ---\n{}",
                        statements,
                        t.toString(),
                        statement.sql(),
                        t);
                return new Result(
                        statements,
                        executed,
                        explained,
                        new Failure(
                                statements,
                                statement.sql(),
                                t.getClass().getName(),
                                describe(t),
                                t));
            }
        }
        return new Result(statements, executed, explained, null);
    }

    /** 去掉注释后是否只剩空白 */
    private static boolean isEffectivelyEmpty(String script) {
        if (script == null || script.isBlank()) {
            return true;
        }
        String withoutBlockComment = script.replaceAll("(?s)/\\*.*?\\*/", " ");
        String withoutLineComment = withoutBlockComment.replaceAll("(?m)--.*$", " ");
        return withoutLineComment.isBlank();
    }

    /** 把异常链拼成可读文本：Exception: msg | caused by X: msg | caused by Y: msg */
    private static String describe(Throwable t) {
        StringBuilder sb = new StringBuilder();
        sb.append(t.getClass().getSimpleName())
                .append(": ")
                .append(t.getMessage() == null ? "(no message)" : t.getMessage());
        Throwable cause = t.getCause();
        int depth = 0;
        while (cause != null && depth++ < 10) {
            sb.append(" | caused by ")
                    .append(cause.getClass().getSimpleName())
                    .append(": ")
                    .append(cause.getMessage() == null ? "(no message)" : cause.getMessage());
            cause = cause.getCause();
        }
        return sb.toString();
    }

    /**
     * 校验单条语句。
     *
     * @return {@code "executed"}（就地执行）或 {@code "explained"}（只编译计划）
     */
    private static String checkOne(
            StreamTableEnvironment tableEnv,
            TableEnvironmentInternal internalEnv,
            LocalSqlScriptRunner.SqlStatement statement)
            throws Exception {
        Operation operation = statement.operation();
        // 只有这三类会真正产生作业
        boolean producesJob =
                operation instanceof ModifyOperation
                        || operation instanceof StatementSetOperation
                        || operation instanceof QueryOperation;

        if (operation instanceof SetOperation setOperation) {
            setOperation
                    .getKey()
                    .ifPresent(
                            key ->
                                    tableEnv.getConfig()
                                            .set(key.trim(), setOperation.getValue().orElse("").trim()));
            return "executed";
        }
        if (!producesJob) {
            tableEnv.executeSql(statement.sql());
            return "executed";
        }
        if (operation instanceof StatementSetOperation statementSetOperation) {
            List<Operation> innerOperations = new ArrayList<>(statementSetOperation.getOperations());
            internalEnv.explainInternal(innerOperations, ExplainFormat.TEXT);
            return "explained";
        }
        if (operation instanceof CreateTableASOperation createTableASOperation) {
            // 不支持 "EXPLAIN CREATE TABLE ... AS"，且必须先把表建出来（后面的语句可能引用它），
            // 再单独编译它的 insert 部分；只改内存 catalog，不提交作业
            internalEnv.executeInternal(createTableASOperation.getCreateTableOperation());
            internalEnv.explainInternal(
                    Collections.singletonList(
                            createTableASOperation.toSinkModifyOperation(
                                    internalEnv.getCatalogManager())),
                    ExplainFormat.TEXT);
            return "explained";
        }
        tableEnv.executeSql("EXPLAIN " + statement.sql());
        return "explained";
    }
}
