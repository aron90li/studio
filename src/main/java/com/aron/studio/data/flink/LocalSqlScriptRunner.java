package com.aron.studio.data.flink;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.output.TeeOutputStream;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.table.api.SqlParserEOFException;
import org.apache.flink.table.api.TableResult;
import org.apache.flink.table.api.bridge.java.StreamTableEnvironment;
import org.apache.flink.table.api.internal.TableEnvironmentInternal;
import org.apache.flink.table.api.internal.TableResultInternal;
import org.apache.flink.table.delegation.Parser;
import org.apache.flink.table.operations.CreateTableASOperation;
import org.apache.flink.table.operations.ModifyOperation;
import org.apache.flink.table.operations.Operation;
import org.apache.flink.table.operations.SinkModifyOperation;
import org.apache.flink.table.operations.StatementSetOperation;
import org.apache.flink.table.operations.command.SetOperation;
import org.apache.flink.util.StringUtils;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 轻量本地 SQL 脚本执行器。
 *
 * <p>SQL 的切分（分号 / 单引号 / 双引号 / 反引号 / 行注释 / 块注释）与
 * {@code EXECUTE STATEMENT SET BEGIN ... END} 的续读逻辑，完全照搬 Flink 官方
 * {@code org.apache.flink.table.gateway.service.application.ScriptExecutor.ResultIterator}；
 * 但不再使用它的 {@code OperationExecutor} / {@code SessionContext}（那套会维护一个 gateway session，
 * 本地调试不需要），执行改为按解析出来的 {@link Operation} 类型分流：
 *
 * <ul>
 *   <li>{@link SetOperation} → 写进 TableConfig
 *   <li>{@link SinkModifyOperation}（INSERT）→ 收进同一个 {@link StatementSet}，最后统一提交
 *   <li>其他（CREATE TABLE 等 DDL）→ {@code TableEnvironment#executeSql}
 * </ul>
 *
 * <p>{@link StatementSet#execute()} 是同步提交，返回时作业已经在 MiniCluster 里 RUNNING，
 * 所以可以直接拿到 jobId，不需要轮询 REST。
 *
 * <p>与官方 {@code ScriptExecutor} 的语义差异（本地调试可接受，但需要知道）：
 *
 * <ul>
 *   <li>普通 INSERT 被延迟到最后统一提交，所以脚本中间出现的 SET 会作用于全部 INSERT；
 *       官方是逐条立即执行、SET 只影响其后的语句
 *   <li>不支持通过 SET 切换 planner（官方每读一条语句都会重建 OperationExecutor，
 *       注释里写明是为了 "statement may change planner"）
 *   <li>SET 只写 TableConfig，少了官方的 key 合法性预校验（官方会先用新配置试建一次 TableEnvironment）
 * </ul>
 */
@Slf4j
public final class LocalSqlScriptRunner {

    private LocalSqlScriptRunner() {
    }

    /** 一条解析好的语句 */
    public record SqlStatement(String sql, Operation operation) {
    }

    /** 执行结果 */
    public record Result(String jobId, int executedStatements, int setStatements, int insertStatements) {
    }

    /** 是否已重定向 System.out/err（幂等，只需一次） */
    private static volatile boolean stdoutRedirected = false;

    /**
     * Flink 的 print sink 是把结果打到 {@code System.out}，不走 slf4j，所以 logback 抓不到、日志文件里也没有。
     * 而 Flink Web UI 的 Stdout 页读的是 "<taskmanager.log.path 去掉扩展名>.out"。
     * 这里把 System.out / System.err tee 一份到该文件，就能在
     * Web UI → TaskManager → Stdout 里直接看到 print 的输出（控制台照旧打印，不受影响）。
     */
    private static void ensureStdoutRedirected(Configuration configuration) {
        if (stdoutRedirected) {
            return;
        }
        synchronized (LocalSqlScriptRunner.class) {
            if (stdoutRedirected) {
                return;
            }
            String logPath = configuration.getString("taskmanager.log.path", "logs/studio.log");
            String outPath = logPath.contains(".")
                    ? logPath.substring(0, logPath.lastIndexOf('.')) + ".out"
                    : logPath + ".out";
            try {
                Path path = Path.of(outPath).toAbsolutePath();
                if (path.getParent() != null) {
                    Files.createDirectories(path.getParent());
                }
                PrintStream tee = new PrintStream(
                        new TeeOutputStream(
                                System.out,
                                Files.newOutputStream(
                                        path, StandardOpenOption.CREATE, StandardOpenOption.APPEND)),
                        true,
                        StandardCharsets.UTF_8);
                System.setOut(tee);
                System.setErr(tee);
                stdoutRedirected = true;
                log.info("Redirected System.out/err to {}, view it in Flink Web UI → TaskManager → Stdout", path);
            } catch (Exception e) {
                log.warn("Failed to redirect System.out/err to {}, Web UI stdout will be empty", outPath, e);
            }
        }
    }

    public static Result run(String script, Configuration configuration) throws Exception {
        ensureStdoutRedirected(configuration);
        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment(configuration);
        StreamTableEnvironment tableEnv = StreamTableEnvironment.create(env);
        TableEnvironmentInternal internalEnv = (TableEnvironmentInternal) tableEnv;
        Parser parser = internalEnv.getParser();

        // 所有 INSERT（含 EXECUTE STATEMENT SET 块内的）都攒在这里，最后一次性提交成一个作业。
        // 用的是 TableEnvironmentInternal#executeInternal(List<ModifyOperation>)，
        // 也就是 StatementSetImpl#execute() 内部调用的同一个方法。
        List<ModifyOperation> modifyOperations = new ArrayList<>();

        int executedStatements = 0;
        int setStatements = 0;
        int insertStatements = 0;
        String jobId = "none";

        SqlStatementReader reader = new SqlStatementReader(script, parser);
        int index = 0;
        while (reader.hasNext()) {
            SqlStatement statement = reader.next();
            Operation operation = statement.operation();
            String handling;
            if (operation instanceof SetOperation setOperation) {
                applySet(tableEnv, setOperation, statement.sql());
                setStatements++;
                handling = "TableConfig";
            } else if (operation instanceof SinkModifyOperation sinkModifyOperation
                    && !sinkModifyOperation.isDelete()) {
                // 普通 INSERT
                modifyOperations.add(sinkModifyOperation);
                insertStatements++;
                handling = "StatementSet";
            } else if (operation instanceof StatementSetOperation statementSetOperation) {
                // EXECUTE STATEMENT SET BEGIN ... END：把它内部的 INSERT 也并进同一个作业，
                // 否则会和后面的普通 INSERT 抢同一个 rest 端口（LocalExecutor 是 per-job 集群）
                for (ModifyOperation modifyOperation : statementSetOperation.getOperations()) {
                    if (modifyOperation instanceof SinkModifyOperation sink
                            && sink.isDelete()) {
                        throw new IllegalArgumentException(
                                "EXECUTE STATEMENT SET 内暂不支持 DELETE: " + abbreviate(statement.sql()));
                    }
                    modifyOperations.add(modifyOperation);
                    insertStatements++;
                }
                handling = "StatementSet(EXECUTE块)";
            } else if (operation instanceof CreateTableASOperation createTableASOperation) {
                // CTAS：先立即建表（后面的语句可能引用这张表），只把 insert 部分并入统一提交，
                // 否则 executeSql 会立刻提交一个作业，和攒着的 INSERT 抢同一个 rest 端口
                internalEnv.executeInternal(createTableASOperation.getCreateTableOperation());
                modifyOperations.add(
                        createTableASOperation.toSinkModifyOperation(internalEnv.getCatalogManager()));
                insertStatements++;
                handling = "StatementSet(CTAS)";
            } else {
                // DELETE / CREATE TABLE / CTAS 等交给 TableEnvironment 原生执行
                TableResult result = tableEnv.executeSql(statement.sql());
                var optionalJobClient = result.getJobClient();
                if ("none".equals(jobId) && optionalJobClient.isPresent()) {
                    jobId = optionalJobClient.get().getJobID().toHexString();
                }
                executedStatements++;
                handling = "executeSql";
            }
            log.info(
                    "local script #{}: {} -> {}",
                    ++index,
                    operation.getClass().getSimpleName(),
                    handling);
        }

        if (!modifyOperations.isEmpty()) {
            // 同步提交：返回时作业已 RUNNING，jobId 立即可用；只起一个 MiniCluster
            TableResultInternal result = internalEnv.executeInternal(modifyOperations);
            var optionalJobClient = result.getJobClient();
            if (optionalJobClient.isPresent()) {
                jobId = optionalJobClient.get().getJobID().toHexString();
            }
        }

        return new Result(jobId, executedStatements, setStatements, insertStatements);
    }

    /**
     * 逐条产出「原始 SQL + 解析出的 Operation」，且是惰性的：
     * 调用方处理完一条再取一条，这样 DDL 可以先执行、后面的语句解析时表已存在。
     * （一次性 readAll 会让 INSERT 在 DDL 执行前就被 parse，导致 table not found）
     */
    public static SqlStatementReader statementIterator(String script, Parser parser) {
        return new SqlStatementReader(script, parser);
    }

    /**
     * 与官方 {@code OperationExecutor#callSetOperation} 的分支保持一致：
     * key + value 都有 → 设置属性；两者都为空 → 等价于 SET;（列出全部配置）；其他 → 非法。
     */
    private static void applySet(StreamTableEnvironment tableEnv, SetOperation operation, String sql) {
        if (operation.getKey().isPresent() && operation.getValue().isPresent()) {
            tableEnv.getConfig().set(operation.getKey().get().trim(), operation.getValue().get().trim());
        } else if (operation.getKey().isEmpty() && operation.getValue().isEmpty()) {
            // SET; 等价于列出全部配置（官方返回的是一个可查询的 ResultSet，这里直接打日志）
            tableEnv.getConfig()
                    .getConfiguration()
                    .toMap()
                    .forEach((key, value) -> log.info("[config] {} = {}", key, value));
        } else {
            throw new IllegalArgumentException("Illegal SetOperation: " + abbreviate(sql));
        }
    }

    private static String abbreviate(String sql) {
        String flat = sql.replaceAll("\\s+", " ").trim();
        return flat.length() <= 80 ? flat : flat.substring(0, 80) + "...";
    }

    /** 与官方 ScriptExecutor 的 State 保持一致 */
    private enum State {
        SINGLE_QUOTE,
        DOUBLE_QUOTE,
        BACK_QUOTE,
        SINGLE_COMMENT,
        MULTI_LINE_COMMENT,
        NORMAL
    }

    /**
     * 照搬 {@code ScriptExecutor.ResultIterator} 的切分逻辑（含 prefetch 与 SqlParserEOFException 续读），
     * 只把"执行"换成"解析成 Operation 后交给调用方"。
     */
    public static final class SqlStatementReader implements Iterator<SqlStatement> {

        private final String script;
        private final Parser parser;

        // 这三个 builder 用于把切出来的 SQL 补齐到原始行号、列号，保证 parse 的报错位置准确
        private final StringBuilder previousPaddingSqlBuilder = new StringBuilder();
        private final StringBuilder currentPaddingSqlBuilder = new StringBuilder();
        private final StringBuilder currentPaddingLineBuilder = new StringBuilder();

        private int position;
        private String statement;
        private Operation operation;
        private Throwable throwable;

        SqlStatementReader(String script, Parser parser) {
            this.script = script == null ? "" : script;
            this.parser = parser;
            this.position = 0;
        }

        @Override
        public boolean hasNext() {
            State state = State.NORMAL;
            StringBuilder currentSqlBuilder = new StringBuilder();
            char currentChar = 0;
            boolean hasNext = false;

            for (int i = position; i < script.length(); i++) {
                char lastChar = currentChar;
                currentChar = script.charAt(i);

                currentSqlBuilder.append(currentChar);
                currentPaddingLineBuilder.append(" ");

                switch (currentChar) {
                    case '\'':
                        if (state == State.SINGLE_QUOTE) {
                            state = State.NORMAL;
                        } else if (state == State.NORMAL) {
                            state = State.SINGLE_QUOTE;
                        }
                        break;
                    case '"':
                        if (state == State.DOUBLE_QUOTE) {
                            state = State.NORMAL;
                        } else if (state == State.NORMAL) {
                            state = State.DOUBLE_QUOTE;
                        }
                        break;
                    case '`':
                        if (state == State.BACK_QUOTE) {
                            state = State.NORMAL;
                        } else if (state == State.NORMAL) {
                            state = State.BACK_QUOTE;
                        }
                        break;
                    case '-':
                        if (lastChar == '-' && state == State.NORMAL) {
                            state = State.SINGLE_COMMENT;
                        }
                        break;
                    case '\n':
                        if (state == State.SINGLE_COMMENT) {
                            state = State.NORMAL;
                        }
                        currentPaddingLineBuilder.setLength(0);
                        currentPaddingSqlBuilder.append("\n");
                        break;
                    case '*':
                        if (lastChar == '/' && state == State.NORMAL) {
                            state = State.MULTI_LINE_COMMENT;
                        }
                        break;
                    case '/':
                        if (lastChar == '*' && state == State.MULTI_LINE_COMMENT) {
                            state = State.NORMAL;
                        }
                        break;
                    case ';':
                        if (state == State.NORMAL) {
                            i =
                                    prefetch(
                                            i + 1,
                                            currentSqlBuilder,
                                            currentPaddingSqlBuilder,
                                            currentPaddingLineBuilder);
                            statement = currentSqlBuilder.toString();
                            try {
                                position = i + 1;
                                parse(previousPaddingSqlBuilder + statement);
                            } catch (SqlParserEOFException e) {
                                if (i == script.length() - 1) {
                                    throwable = e;
                                } else {
                                    // EXECUTE STATEMENT SET 之类没结束的语句：继续往后读，把后续内容拼进来
                                    continue;
                                }
                            } catch (Throwable t) {
                                throwable = t;
                            }

                            hasNext = true;
                            previousPaddingSqlBuilder.append(currentPaddingSqlBuilder);
                            previousPaddingSqlBuilder.append(currentPaddingLineBuilder);
                            currentPaddingSqlBuilder.setLength(0);
                            currentPaddingLineBuilder.setLength(0);
                        }
                        break;
                    default:
                        break;
                }

                if (hasNext) {
                    return true;
                }
            }
            position = script.length();

            statement = currentSqlBuilder.toString();
            if (!StringUtils.isNullOrWhitespaceOnly(statement)) {
                parse(previousPaddingSqlBuilder + statement);
                return true;
            } else {
                return false;
            }
        }

        /** 当前（或最近一次解析失败的）语句原文，供调用方在异常时定位问题 SQL */
        public String currentStatement() {
            return statement;
        }

        @Override
        public SqlStatement next() {
            if (throwable != null) {
                Throwable t = throwable;
                throwable = null;
                throw new IllegalArgumentException(
                        "解析 SQL 失败: " + abbreviate(statement) + " -> " + t.getMessage(), t);
            }
            return new SqlStatement(statement, operation);
        }

        /**
         * Prefetch characters until the character is not semicolon or white space.
         *
         * <p>与官方实现保持一致（含块注释结束符的回填）。
         */
        private int prefetch(
                int begin,
                StringBuilder currentSqlBuilder,
                StringBuilder currentPaddingSqlBuilder,
                StringBuilder currentPaddingLineBuilder) {
            State state = State.NORMAL;
            char currentChar;
            for (int i = begin; i < script.length(); i++) {
                currentChar = script.charAt(i);
                char nextChar = i + 1 < script.length() ? script.charAt(i + 1) : currentChar;

                switch (currentChar) {
                    case '-':
                        if (nextChar == '-' && state == State.NORMAL) {
                            state = State.SINGLE_COMMENT;
                        }
                        break;
                    case '\n':
                        if (state == State.SINGLE_COMMENT) {
                            state = State.NORMAL;
                        }
                        break;
                    case '*':
                        if (nextChar == '/' && state == State.MULTI_LINE_COMMENT) {
                            state = State.NORMAL;
                            currentSqlBuilder.append("*/");
                            currentPaddingLineBuilder.append("  ");
                            i = i + 1;
                            continue;
                        }
                        break;
                    case '/':
                        if (nextChar == '*' && state == State.NORMAL) {
                            state = State.MULTI_LINE_COMMENT;
                        }
                        break;
                    default:
                        break;
                }

                if (state == State.NORMAL
                        && currentChar != ';'
                        && !Character.isWhitespace(currentChar)) {
                    return i - 1;
                }

                currentSqlBuilder.append(currentChar);
                if (currentChar == '\n') {
                    currentPaddingLineBuilder.setLength(0);
                    currentPaddingSqlBuilder.append("\n");
                } else {
                    currentPaddingLineBuilder.append(" ");
                }
            }
            return script.length() - 1;
        }

        private void parse(String sql) {
            List<Operation> operations = parser.parse(sql);
            if (operations.size() != 1) {
                throw new IllegalArgumentException(
                        "一条语句解析出 " + operations.size() + " 个操作，暂不支持: " + abbreviate(sql));
            }
            this.operation = operations.get(0);
        }
    }
}
