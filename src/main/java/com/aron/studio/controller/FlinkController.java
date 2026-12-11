package com.aron.studio.controller;

import com.aron.studio.data.Response;
import com.aron.studio.data.dto.flink.DeployScriptDTO;
import com.aron.studio.data.flink.LocalSqlGrammarChecker;
import com.aron.studio.data.flink.LocalSqlScriptRunner;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.apache.flink.client.deployment.DefaultClusterClientServiceLoader;
import org.apache.flink.client.deployment.application.ApplicationConfiguration;
import org.apache.flink.client.deployment.application.cli.ApplicationClusterDeployer;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.configuration.YamlParserUtils;
import org.apache.flink.table.runtime.application.SqlDriver;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.yaml.snakeyaml.Yaml;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/flink")
public class FlinkController {

    // @PreAuthorize("hasAnyRole('ROLE_ADMIN')")
    @PostMapping("/deployScript")
    public Response<Map<String, String>> deployScript(@RequestBody DeployScriptDTO deployScriptDTO) {
        try {
            Configuration mergedConfig =
                    deployScriptDTO.getConfigYaml() == null
                            ? new Configuration()
                            : loadFromYamlString(deployScriptDTO.getConfigYaml());
            Configuration executionConfig = Configuration.fromMap(deployScriptDTO.getExecutionConfig());
            mergedConfig.addAll(executionConfig);

            // Set the execution.target kubernetes.cluster-id   kubernetes.config.file   kubernetes.namespace
            mergedConfig.setString("execution.target", "kubernetes-application");

            List<String> arguments = new ArrayList<>();
            arguments.add("--" + SqlDriver.OPTION_SQL_SCRIPT.getLongOpt());
            arguments.add(deployScriptDTO.getScript());

            ApplicationConfiguration applicationConfiguration = new ApplicationConfiguration(
                    arguments.toArray(new String[0]), SqlDriver.class.getName());

            // deploy
            Object clusterId = new ApplicationClusterDeployer(new DefaultClusterClientServiceLoader())
                    .run(mergedConfig, applicationConfiguration);
            return Response.success(Map.of("clusterId", clusterId.toString()));
        } catch (Throwable t) {
            log.error("Failed to deploy script to cluster.", t);
            return Response.fail("Failed to deploy script to cluster: " + t.getMessage());
        }
    }

    /**
     * 本地执行：SQL 切分沿用官方 ScriptExecutor 的逻辑（见 {@link LocalSqlScriptRunner}），
     * 执行按 Operation 类型分流，{@code StatementSet#execute()} 同步提交，返回即可拿到 jobId。
     */
    @PostMapping("/deployScriptLocal")
    public Response<Map<String, String>> deployScriptLocal(@RequestBody DeployScriptDTO deployScriptDTO) {
        try {
//            Configuration mergedConfig = new Configuration();
//            File configurationDir = new File("src/main/resources");
//            if (configurationDir.isDirectory()) {
//                mergedConfig.addAll(GlobalConfiguration.loadConfiguration(configurationDir.getAbsolutePath()));
//            }

            Configuration mergedConfig = loadFromYamlString(deployScriptDTO.getConfigYaml());
            Map<String, String> executionOptions = deployScriptDTO.getExecutionConfig();
            if (executionOptions != null) {
                mergedConfig.addAll(Configuration.fromMap(executionOptions));
            }
            mergedConfig.setString("execution.target", "local");

            // rest.bind-port / rest.port 覆盖（端口冲突时可写成 "8081-8090" 让 Flink 自己挑）
            boolean restPortConfigured = executionOptions != null && (executionOptions.containsKey("rest.bind-port") || executionOptions.containsKey("rest.port"));
            if (!restPortConfigured) {
                mergedConfig.setString("rest.bind-port", "8081");
            }
            if (executionOptions == null || !executionOptions.containsKey("rest.bind-address")) {
                mergedConfig.setString("rest.bind-address", "0.0.0.0");
            }
            // 本地调试默认 1 并行度，避免按 CPU 核数开一堆 slot
            if (executionOptions == null || !executionOptions.containsKey("parallelism.default")) {
                mergedConfig.setString("parallelism.default", "1");
            }
            // 日志路径兜底：TM/JM 的 Logs 页读这里，Stdout 页读同名 .out（print 输出被 tee 到该文件）
            if (executionOptions == null || !executionOptions.containsKey("taskmanager.log.path")) {
                mergedConfig.setString("taskmanager.log.path", "logs/studio.log");
            }
            if (executionOptions == null || !executionOptions.containsKey("web.log.path")) {
                mergedConfig.setString("web.log.path", "logs/studio.log");
            }
            String webUi = "http://" + localIp() + ":8081";

            LocalSqlScriptRunner.Result result = LocalSqlScriptRunner.run(deployScriptDTO.getScript(), mergedConfig);

            log.info("Executed sql script locally, jobId={}, webUi={}, executed={}, set={}, insert={}", result.jobId(), webUi, result.executedStatements(), result.setStatements(), result.insertStatements());

            Map<String, String> data = new LinkedHashMap<>();
            data.put("clusterId", "local");
            data.put("jobId", result.jobId());
            data.put("webUi", webUi);

            return Response.success(data);
        } catch (Throwable t) {
            log.error("Failed to deploy script to local cluster.", t);
            // 只取最外层 message 会丢失根因（如 "Failed to execute sql"），这里拼上根因
            return Response.fail("Failed to deploy script to local cluster: " + rootCauseMessage(t));
        }
    }

    /**
     * 取本机网卡上的 IPv4 地址（优先站点本地地址，排除回环），给 Web UI 用。
     * 取不到时回退到主机地址，再不行用 localhost。
     */
    private static String localIp() {
        // 优先取默认路由所在网卡的地址（UDP connect 不实际发包，只用来让内核选出口网卡），
        // 避免拿到 Windows 连接共享/虚拟网卡的 192.168.137.1 这类地址
        try (java.net.DatagramSocket socket = new java.net.DatagramSocket()) {
            socket.connect(InetAddress.getByName("8.8.8.8"), 53);
            InetAddress address = socket.getLocalAddress();
            if (address instanceof Inet4Address && !address.isLoopbackAddress()) {
                return address.getHostAddress();
            }
        } catch (Exception ignored) {
            // 没有默认路由时走下面的网卡遍历
        }
        try {
            Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces();
            while (nics != null && nics.hasMoreElements()) {
                NetworkInterface nic = nics.nextElement();
                if (!nic.isUp() || nic.isLoopback() || nic.isVirtual()) {
                    continue;
                }
                Enumeration<InetAddress> addresses = nic.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress address = addresses.nextElement();
                    if (address instanceof Inet4Address && address.isSiteLocalAddress()) {
                        return address.getHostAddress();
                    }
                }
            }
            return InetAddress.getLocalHost().getHostAddress();
        } catch (Exception e) {
            return "localhost";
        }
    }

    /**
     * 取异常链最底层的原因，避免只返回 "Failed to execute sql" 这种没有信息量的外层消息。
     * 例：Failed to execute sql -> Could not start rest endpoint on any port in port range 8081
     */
    private static String rootCauseMessage(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String rootMessage = root.getMessage() == null || root.getMessage().isBlank()
                ? root.toString()
                : root.getMessage();
        String outerMessage = t.getMessage();
        if (root != t && outerMessage != null && !outerMessage.isBlank() && !rootMessage.contains(outerMessage)) {
            return outerMessage + " -> " + rootMessage;
        }
        return rootMessage;
    }

    /**
     * SQL 语法/语义校验：只校验，不提交作业、不启动 MiniCluster。
     * <p>DDL/SET 就地执行（只改内存 catalog，保证后续语句能引用前面的表），
     * INSERT/CTAS/EXECUTE STATEMENT SET 只编译出执行计划。
     */
    @PostMapping("/grammarCheck")
    public Response<Map<String, String>> grammarCheck(@RequestBody DeployScriptDTO deployScriptDTO) {
        try {
            Configuration mergedConfig =
                    deployScriptDTO.getConfigYaml() == null
                            ? new Configuration()
                            : loadFromYamlString(deployScriptDTO.getConfigYaml());
            Map<String, String> executionOptions = deployScriptDTO.getExecutionConfig();
            if (executionOptions != null) {
                mergedConfig.addAll(Configuration.fromMap(executionOptions));
            }
            mergedConfig.setString("execution.target", "local");
            if (executionOptions == null || !executionOptions.containsKey("parallelism.default")) {
                mergedConfig.setString("parallelism.default", "1");
            }

            LocalSqlGrammarChecker.Result result =
                    LocalSqlGrammarChecker.check(deployScriptDTO.getScript(), mergedConfig);

            Map<String, String> data = new LinkedHashMap<>();
            data.put("status", result.passed() ? "OK" : "FAILED");
            data.put("statements", String.valueOf(result.statements()));
            data.put("executed", String.valueOf(result.executed()));
            data.put("explained", String.valueOf(result.explained()));

            if (!result.passed()) {
                LocalSqlGrammarChecker.Failure failure = result.failure();
                data.put("failedIndex", String.valueOf(failure.index()));
                data.put("failedSql", failure.sql());
                data.put("errorType", failure.errorType());
                data.put("reason", failure.reason());
                data.put("rawError", failure.errorType() + ": " + failure.reason());

                // 完整堆栈打日志（含 Flink 原始异常链）
                log.error(
                        "grammarCheck FAILED at statement #{}/{}, errorType={}\n--- failed sql ---\n{}\n--- reason ---\n{}",
                        failure.index(),
                        result.statements(),
                        failure.errorType(),
                        failure.sql(),
                        failure.reason(),
                        failure.cause());


                Response<Map<String, String>> response =
                        Response.fail(
                                "grammarCheck failed at statement #"
                                        + failure.index()
                                        + ": "
                                        + failure.reason());
                response.setData(data);
                return response;
            }

            log.info(
                    "grammarCheck passed, statements={}, executed={}, explained={}",
                    result.statements(),
                    result.executed(),
                    result.explained());
            return Response.success(data);
        } catch (Exception e) {
            log.error("Failed to grammarCheck.", e);
            return Response.fail("Failed to grammarCheck: " + e.getMessage());
        }
    }

    public static Configuration loadFromYamlString(String yaml) throws Exception {
        Map<String, Object> root;
        try (InputStream in = new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8))) {
            Object loaded = new Yaml().load(in);
            root = loaded == null ? Map.of() : castMap(loaded);
        }

        Map<String, Object> flat = new LinkedHashMap<>();
        flatten(root, "", flat);

        Configuration conf = new Configuration();
        flat.forEach((key, value) -> conf.setString(key, String.valueOf(value)));
        return conf;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }

    /**
     * 照抄 GlobalConfiguration#flatten（它是 private，只能复制）
     */
    private static void flatten(Map<String, Object> config, String keyPrefix, Map<String, Object> flattened) {
        config.forEach((key, value) -> {
            String flattenedKey = keyPrefix + key;
            if (value instanceof Map) {
                flatten(castMap(value), flattenedKey + ".", flattened);
            } else if (value instanceof List) {
                // 官方也是用这个工具把 List 转成 [a, b] 的形式
                flattened.put(flattenedKey, YamlParserUtils.toYAMLString(value));
            } else {
                flattened.put(flattenedKey, value);
            }
        });
    }

    public static void main(String[] args) throws Exception {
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
    }


}
