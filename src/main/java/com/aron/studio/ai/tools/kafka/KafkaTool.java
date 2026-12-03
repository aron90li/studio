package com.aron.studio.ai.tools.kafka;

import com.aron.studio.ai.config.KafkaPropertiesConfig;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.ListTopicsResult;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndTimestamp;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Kafka 管理工具 — 使用 Spring AI 2.0 @Tool 注解定义
 * <p>
 * 提供 Kafka 集群信息查看、Topic 列表查询、消息搜索等功能。
 * 所有 Kafka 操作通过 AdminClient / KafkaConsumer 原生 API 实现，
 * 无需依赖任何自定义 SDK，高效可靠。
 */
@Slf4j
@Component
public class KafkaTool {

    /** 默认返回条数 */
    private static final int DEFAULT_LIMIT = 1000;
    /** 返回条数上限，防止单次调用撑爆上下文 */
    private static final int MAX_LIMIT = 2000;
    /** 默认搜索超时（分钟） */
    private static final int DEFAULT_TIMEOUT_MINUTES = 10;
    /** 搜索超时上限（分钟），防止参数失控导致线程长期被占用 */
    private static final int MAX_TIMEOUT_MINUTES = 30;
    /** 单条 value 输出上限，超出部分截断（关键词过滤仍基于完整内容） */
    private static final int MAX_VALUE_CHARS = 8000;
    /** 元数据/offset 查询等同步 API 的硬超时 */
    private static final int API_TIMEOUT_MS = 15_000;
    /** 网络请求超时 */
    private static final int REQUEST_TIMEOUT_MS = 10_000;
    /** 单次 poll 的最长阻塞时间 */
    private static final Duration POLL_INTERVAL = Duration.ofSeconds(1);
    /** 关闭 consumer 的超时，避免无参 close() 在异常网络下长时间挂起 */
    private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(5);
    /** 时间格式，DateTimeFormatter 线程安全 */
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Autowired
    private KafkaPropertiesConfig kafkaPropertiesConfig;

    /**
     * 解析用户输入时间所使用的时区。默认取 JVM 时区；
     * 容器内通常是 UTC，跨时区部署时应显式配置 tools.kafka.time-zone=Asia/Shanghai。
     */
    @Value("${tools.kafka.time-zone:}")
    private String timeZone;

    /**
     * 列出所有已配置的 Kafka 集群
     * <p>
     * 从配置文件中读取 kafka.clusters 列表，包含集群名称、地址等信息。
     *
     * @return 集群列表
     */
    @Tool(description = "列出所有已配置的 Kafka 集群信息，返回每个集群的 name（集群名称）和 brokers（集群地址）。"
            + "调用此方法可获取可用的 Kafka 集群列表，以便后续操作（如 listTopic / searchMessage）使用。")
    public List<KafkaCluster> listCluster() {
        return kafkaPropertiesConfig.getClusters();
    }

    /**
     * 测试 Kafka 集群连接
     * <p>
     * 通过 AdminClient 连接指定 brokers，验证网络可达性和 Kafka 服务可用性。10 秒内必须返回结果。
     *
     * @param brokers Kafka 集群地址，例如 "localhost:9092" 或 "kafka1:9092,kafka2:9092"
     * @return KafkaConnectionResult 结构化连接测试结果
     */
    @Tool(description = "测试 Kafka 集群连接是否可用。"
            + "在调用 listTopic、searchMessage 等任何需要 brokers 参数的 Kafka 操作之前，必须先调用此工具验证连接。"
            + "返回 KafkaConnectionResult，包含 connected（是否连接成功）、nodeCount（节点数）、"
            + "elapsedMs（耗时毫秒）、brokers（地址）、message（详细信息）。"
            + "注意：该方法仅验证连接可用性，不获取 topic 列表以节省 token，topic 数量固定返回 0，"
            + "需要 topic 列表时请调用 listTopic 工具。"
            + "如果 connected=false，则不应继续调用其他 Kafka 工具。"
            + "连接超时时间为 10 秒。")
    public KafkaConnectionResult testConnection(
            @ToolParam(description = "Kafka 集群的 brokers 地址，格式如 \"localhost:9092\" 或 \"kafka1:9092,kafka2:9092\"", required = true) String brokers) {

        Properties props = new Properties();
        props.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, brokers);
        // 关键：default.api.timeout.ms 是 AdminClient 所有内部操作的硬上限，默认 60000ms
        props.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 8000);
        props.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 5000);
        // 最大重试次数设为 0，连接错误立即失败不重试
        props.put(AdminClientConfig.RETRIES_CONFIG, 0);

        long startTime = System.currentTimeMillis();
        log.info("testConnection 开始：{}", brokers);
        try (AdminClient adminClient = AdminClient.create(props)) {
            int brokerCount = adminClient.describeCluster().nodes().get(8, TimeUnit.SECONDS).size();

            long elapsed = System.currentTimeMillis() - startTime;
            String message = String.format("集群连接正常，broker节点数=%d", brokerCount);
            log.info("testConnection 成功: brokers={}, nodeCount={}, elapsed={}ms",
                    brokers, brokerCount, elapsed);
            return KafkaConnectionResult.builder()
                    .connected(true)
                    .nodeCount(brokerCount)
                    .topicCount(0)
                    .elapsedMs(elapsed)
                    .brokers(brokers)
                    .message(message)
                    .build();
        } catch (Exception e) {
            long elapsed = System.currentTimeMillis() - startTime;
            String message = "连接失败: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            log.warn("testConnection 失败: brokers={}, elapsed={}ms, error={}", brokers, elapsed, e.getMessage());
            return KafkaConnectionResult.builder()
                    .connected(false)
                    .nodeCount(0)
                    .topicCount(0)
                    .elapsedMs(elapsed)
                    .brokers(brokers)
                    .message(message)
                    .build();
        }
    }

    /**
     * 列出指定 Kafka 集群的所有 Topic
     *
     * @param brokers Kafka 集群地址，例如 "localhost:9092" 或 "kafka1:9092,kafka2:9092"
     * @return Topic 信息列表，包含 name（Topic名称）、partitions（分区数）、replicationInfo（副本信息）
     */
    @Tool(description = "列出指定 Kafka 集群的所有 Topic 及其分区信息。"
            + "返回结果包含每个 Topic 的 name（Topic名称）、partitions（分区数）、replicationInfo（副本信息简要描述）。"
            + "调用此方法前必须先调用 testConnection 验证 brokers 连接可用。"
            + "需要先通过 listCluster 获取可用的 brokers 地址。")
    public List<KafkaTopicInfo> listTopic(
            @ToolParam(description = "Kafka 集群的 brokers 地址，格式如 \"localhost:9092\" 或 \"kafka1:9092,kafka2:9092\"", required = true) String brokers) {
        log.info("call listTopic begin, brokers: {}", brokers);
        Properties props = new Properties();
        props.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, brokers);
        props.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 10000);

        List<KafkaTopicInfo> topicInfoList = new ArrayList<>();

        try (AdminClient adminClient = AdminClient.create(props)) {
            // 排除 Kafka 内部 topic
            ListTopicsResult topicsResult = adminClient.listTopics();
            Set<String> topicNames = topicsResult.names().get();
            topicNames = topicNames.stream()
                    .filter(name -> !name.startsWith("__"))
                    .collect(Collectors.toSet());

            if (topicNames.isEmpty()) {
                return topicInfoList;
            }

            // 获取每个 topic 的描述信息
            Map<String, TopicDescription> descriptions = adminClient.describeTopics(topicNames)
                    .allTopicNames()
                    .get();

            for (Map.Entry<String, TopicDescription> entry : descriptions.entrySet()) {
                TopicDescription desc = entry.getValue();
                int partitionCount = desc.partitions().size();
                // 构建副本信息：取第一个分区的副本信息作为代表
                String replicationInfo = desc.partitions().stream()
                        .findFirst()
                        .map(p -> "replicas=" + p.replicas().size() + ", isr=" + p.isr().size())
                        .orElse("unknown");

                topicInfoList.add(KafkaTopicInfo.builder()
                        .name(entry.getKey())
                        .partitions(partitionCount)
                        .replicationInfo(replicationInfo)
                        .build());
            }
        } catch (ExecutionException e) {
            log.error("listTopic 执行失败: brokers={}", brokers, e);
            throw new RuntimeException("获取 Kafka Topic 列表失败: " + e.getCause().getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("获取 Kafka Topic 列表被中断");
        }
        log.info("call listTopic end, brokers: {}", brokers);

        return topicInfoList;
    }

    /**
     * 搜索指定 Topic 中的 Kafka 消息
     * <p>
     * 遍历指定 topic 的所有分区，按条件过滤消息：
     * <ul>
     *   <li>topic：必须指定要搜索的 Topic 名称</li>
     *   <li>searchValue：可指定多个关键词（逗号分隔），消息 value 需包含全部关键词（AND 逻辑），为空则匹配所有</li>
     *   <li>beginTime：起始时间（含），格式 yyyy-MM-dd HH:mm:ss，为空则不限制起始时间</li>
     *   <li>endTime：结束时间（含），格式 yyyy-MM-dd HH:mm:ss，为空则不限制结束时间</li>
     *   <li>limitCount：最多返回条数，默认 1000，上限 2000</li>
     *   <li>timeout：最长搜索时间（分钟），默认 10，上限 30</li>
     * </ul>
     * <p>
     * 实现要点：
     * <ol>
     *   <li>每个分区维护独立的"已完成"状态，越过截止 offset 即结束该分区，
     *       不再依赖"poll 返回空"判定结束（否则活跃 topic 会被新写入的消息拖到超时）。</li>
     *   <li>value 使用 ByteArrayDeserializer 拉取后按 UTF-8 解码，
     *       避免单条二进制/脏编码消息触发 SerializationException 导致整个搜索失败。</li>
     *   <li>endTime 的截止 offset 用 offsetsForTimes(endTime + 1ms) 计算，
     *       保证时间戳恰好等于 endTime 的消息被包含（endTime 为闭区间）。</li>
     * </ol>
     *
     * @param brokers     Kafka 集群地址
     * @param topic       要搜索的 Topic 名称（必填）
     * @param searchValue 搜索关键词，多个关键词用逗号分隔（AND 逻辑），按消息 value 匹配，可选
     * @param beginTime   起始时间（格式 yyyy-MM-dd HH:mm:ss），可选
     * @param endTime     结束时间（格式 yyyy-MM-dd HH:mm:ss），可选
     * @param limitCount  最多返回条数，默认 1000，上限 2000
     * @param timeout     最长搜索超时时间（分钟），默认 10，上限 30
     * @return 匹配的消息列表，每条包含 key、value、partition、offset、timestamp
     */
    @Tool(description = "在指定 Kafka Topic 中搜索消息。调用此方法前必须先调用 testConnection 验证 brokers 连接可用。"
            + "根据 searchValue（多个关键词逗号分隔，AND 匹配）、时间范围（beginTime/endTime，格式 yyyy-MM-dd HH:mm:ss）搜索消息。"
            + "参数说明："
            + "brokers（必填）: Kafka 集群地址；"
            + "topic（必填）: 要搜索的 Topic 名称，需先通过 listTopic 获取可用的 Topic 列表；"
            + "searchValue（可选）: 搜索的消息 value 关键词，多个用逗号分隔（AND 逻辑：消息 value 需同时包含所有关键词），不传则返回该 Topic 所有 value 的消息；"
            + "beginTime（可选）: 起始时间（含），格式 yyyy-MM-dd HH:mm:ss，例如 2025-01-01 00:00:00，不传则不限制起始时间；"
            + "endTime（可选）: 结束时间（含），格式同上，不传则不限制结束时间；"
            + "limitCount（可选）: 最多返回的消息条数，默认 1000，最大 2000；"
            + "timeout（可选）: 搜索超时时间（分钟），默认 10 分钟，最大 30 分钟。"
            + "注意：返回条数可能因 limitCount 或 timeout 被截断，日志会记录实际扫描量与截断原因；"
            + "单条 value 超过 8000 字符时会被截断并标注。"
            + "结果返回匹配消息列表，每条包含 key、value、partition、offset、timestamp。")
    public List<KafkaMessage> searchMessage(
            @ToolParam(description = "Kafka 集群的 brokers 地址，格式如 \"localhost:9092\" 或多个用逗号分隔", required = true) String brokers,
            @ToolParam(description = "要搜索的 Topic 名称，例如 \"order-topic\"。需先通过 listTopic 获取可用的 Topic 列表",
                    required = true) String topic,
            @ToolParam(description = "搜索的消息 value 关键词，多个关键词用逗号分隔（AND 逻辑：消息 value 需同时包含所有关键词）。"
                    + "例如 \"success,paid\" 表示搜索 value 中同时包含 success 和 paid 的消息。不传则匹配所有 value。", required = false) String searchValue,
            @ToolParam(description = "起始时间，格式 yyyy-MM-dd HH:mm:ss，例如 \"2025-01-01 00:00:00\"。"
                    + "只返回时间戳 >= beginTime 的消息。不传则不限制起始时间。", required = false) String beginTime,
            @ToolParam(description = "结束时间，格式 yyyy-MM-dd HH:mm:ss，例如 \"2025-12-31 23:59:59\"。"
                    + "只返回时间戳 <= endTime 的消息。不传则不限制结束时间。", required = false) String endTime,
            @ToolParam(description = "最多返回的消息条数，默认 1000，最大 2000", required = false) Integer limitCount,
            @ToolParam(description = "搜索超时时间（分钟），默认 10 分钟，最大 30 分钟", required = false) Integer timeout) {

        // === 参数规范化与边界约束 ===
        final String searchBrokers = requireText(brokers, "brokers");
        final String searchTopic = requireText(topic, "topic");
        final int maxResults = clamp(limitCount, DEFAULT_LIMIT, MAX_LIMIT);
        final int timeoutMinutes = clamp(timeout, DEFAULT_TIMEOUT_MINUTES, MAX_TIMEOUT_MINUTES);

        final ZoneId zone = resolveZone();
        final Long beginTimestamp = parseTime(beginTime, zone);
        final Long endTimestamp = parseTime(endTime, zone);

        if (beginTimestamp != null && endTimestamp != null && beginTimestamp > endTimestamp) {
            throw new IllegalArgumentException("beginTime 不能晚于 endTime: beginTime=" + beginTime + ", endTime=" + endTime);
        }

        // 解析搜索关键词（AND 逻辑，逗号分隔多个 value 关键词）
        final List<String> searchValues = parseSearchValues(searchValue);

        // === Consumer 配置 ===
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, searchBrokers);
        // 用 byte[] 拉取，避免非字符串/非法编码消息触发 SerializationException 击穿整个搜索
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "kafka-tool-search");
        props.put(ConsumerConfig.CLIENT_ID_CONFIG, "kafka-tool-search-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 1000);
        // 显式限制同步 API 的阻塞上限，否则默认 60s 会突破本方法的 timeout 契约
        props.put(ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, API_TIMEOUT_MS);
        props.put(ConsumerConfig.REQUEST_TIMEOUT_MS_CONFIG, REQUEST_TIMEOUT_MS);
        // 限制单次 fetch 的缓冲规模，控制大消息场景下的堆压力
        props.put(ConsumerConfig.FETCH_MAX_BYTES_CONFIG, 16 * 1024 * 1024);
        props.put(ConsumerConfig.MAX_PARTITION_FETCH_BYTES_CONFIG, 8 * 1024 * 1024);

        final long deadline = System.currentTimeMillis() + timeoutMinutes * 60_000L;
        final List<KafkaMessage> results = new ArrayList<>();

        log.info("开始搜索 Kafka 消息: brokers={}, topic={}, searchValue={}, beginTime={}, endTime={}, limitCount={}, timeout={}min, zone={}",
                searchBrokers, searchTopic, searchValue, beginTime, endTime, maxResults, timeoutMinutes, zone);

        long scanned = 0;
        boolean truncatedByLimit = false;
        boolean truncatedByTimeout = false;
        int finishedPartitions = 0;
        int totalPartitions = 0;

        KafkaConsumer<byte[], byte[]> consumer = new KafkaConsumer<>(props);
        try {
            // === 1. 解析分区 ===
            List<TopicPartition> allPartitions = resolvePartitions(consumer, searchTopic);
            totalPartitions = allPartitions.size();
            if (allPartitions.isEmpty()) {
                log.warn("Topic {} 未找到任何可用分区，返回空结果", searchTopic);
                return results;
            }
            consumer.assign(allPartitions);

            // === 2. 根据 beginTime 通过时间戳定位起始 offset ===
            if (beginTimestamp != null) {
                Map<TopicPartition, Long> timestampsToSearch = new HashMap<>();
                for (TopicPartition tp : allPartitions) {
                    timestampsToSearch.put(tp, beginTimestamp);
                }
                Map<TopicPartition, OffsetAndTimestamp> offsetTimestamps = consumer.offsetsForTimes(timestampsToSearch);

                int seekedCount = 0;
                int noOffsetCount = 0;
                for (TopicPartition tp : allPartitions) {
                    OffsetAndTimestamp oat = offsetTimestamps.get(tp);
                    if (oat != null) {
                        consumer.seek(tp, oat.offset());
                        seekedCount++;
                    } else {
                        // 该分区没有 >= beginTime 的消息，直接跳到末尾（后续会被判定为已完成）
                        consumer.seekToEnd(Collections.singletonList(tp));
                        noOffsetCount++;
                    }
                }
                log.info("根据 beginTime 定位 offset: {} 个分区已 seek，{} 个分区无匹配数据已跳过", seekedCount, noOffsetCount);
            } else {
                consumer.seekToBeginning(allPartitions);
                log.info("无 beginTime，共分配 {} 个分区，从 earliest offset 开始消费", allPartitions.size());
            }

            // === 3. 计算各分区的截止 offset（exclusive） ===
            Map<TopicPartition, Long> stopOffsets = resolveStopOffsets(consumer, allPartitions, endTimestamp);

            // === 4. 逐分区搜索 ===
            Set<TopicPartition> finished = new HashSet<>();
            for (TopicPartition tp : allPartitions) {
                Long stop = stopOffsets.get(tp);
                if (stop != null && consumer.position(tp) >= stop) {
                    finished.add(tp);
                }
            }
            if (!finished.isEmpty()) {
                consumer.pause(finished);
                log.info("{} 个分区的起始位点已到达截止 offset，无需扫描", finished.size());
            }

            while (true) {
                if (results.size() >= maxResults) {
                    truncatedByLimit = true;
                    break;
                }
                if (finished.size() >= allPartitions.size()) {
                    break;
                }
                long now = System.currentTimeMillis();
                if (now >= deadline) {
                    truncatedByTimeout = true;
                    break;
                }

                long remainMs = deadline - now;
                Duration pollTimeout = Duration.ofMillis(Math.max(1, Math.min(POLL_INTERVAL.toMillis(), remainMs)));
                ConsumerRecords<byte[], byte[]> records = consumer.poll(pollTimeout);

                for (ConsumerRecord<byte[], byte[]> record : records) {
                    if (results.size() >= maxResults) {
                        truncatedByLimit = true;
                        break;
                    }
                    TopicPartition tp = new TopicPartition(record.topic(), record.partition());
                    if (finished.contains(tp)) {
                        continue;
                    }

                    Long stop = stopOffsets.get(tp);
                    if (stop != null && record.offset() >= stop) {
                        // 越过截止 offset，该分区扫描完成
                        finished.add(tp);
                        continue;
                    }

                    scanned++;

                    // 时间过滤（兜底，应对分区内时间戳非严格单调的情况）
                    long ts = record.timestamp();
                    if (ts > 0) {
                        if (beginTimestamp != null && ts < beginTimestamp) {
                            continue;
                        }
                        if (endTimestamp != null && ts > endTimestamp) {
                            continue;
                        }
                    }

                    // tombstone（value 为空）无法参与内容检索，跳过
                    if (record.value() == null) {
                        continue;
                    }

                    String value = new String(record.value(), StandardCharsets.UTF_8);
                    // value 关键词过滤（AND 逻辑）
                    if (!searchValues.isEmpty() && !matchesAllKeywords(value, searchValues)) {
                        continue;
                    }

                    results.add(KafkaMessage.builder()
                            .key(record.key() == null ? null : new String(record.key(), StandardCharsets.UTF_8))
                            .value(truncate(value))
                            .partition(record.partition())
                            .offset(record.offset())
                            .timestamp(ts)
                            .build());
                }

                // 关键：每轮 poll 之后都推进分区完成状态。
                // 不能只在 records.isEmpty() 时检查，否则高写入 topic 上 poll 永远非空，只能空转到超时。
                for (TopicPartition tp : allPartitions) {
                    if (finished.contains(tp)) {
                        continue;
                    }
                    Long stop = stopOffsets.get(tp);
                    if (stop != null && consumer.position(tp) >= stop) {
                        finished.add(tp);
                    }
                }
                if (!finished.isEmpty()) {
                    consumer.pause(finished);
                }
            }
            finishedPartitions = finished.size();
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            log.error("搜索 Kafka 消息失败: brokers={}, topic={}", searchBrokers, searchTopic, e);
            throw new RuntimeException("搜索 Kafka 消息失败: " + rootMessage(e), e);
        } finally {
            try {
                consumer.close(CLOSE_TIMEOUT);
            } catch (Exception e) {
                log.warn("关闭 KafkaConsumer 异常: {}", e.getMessage());
            }
        }

        if (truncatedByLimit) {
            log.warn("结果达到 limitCount={} 上限被截断，共扫描 {} 条消息", maxResults, scanned);
        }
        if (truncatedByTimeout) {
            log.warn("搜索超时（{}分钟）被截断，已扫描 {} 条消息，返回 {} 条结果，结果可能不完整",
                    timeoutMinutes, scanned, results.size());
        }
        log.info("Kafka 消息搜索完成: topic={}, 分区={}/{}, 扫描={}, 命中={}, 截断(limit={}, timeout={})",
                searchTopic, finishedPartitions, totalPartitions, scanned, results.size(),
                truncatedByLimit, truncatedByTimeout);
        return results;
    }

    /**
     * 解析 topic 的分区列表；topic 不存在时给出可读的错误。
     */
    private List<TopicPartition> resolvePartitions(KafkaConsumer<byte[], byte[]> consumer, String topic) {
        List<org.apache.kafka.common.PartitionInfo> partitionInfos;
        try {
            partitionInfos = consumer.partitionsFor(topic);
        } catch (TimeoutException e) {
            throw new IllegalArgumentException("Topic 不存在或元数据获取超时（" + API_TIMEOUT_MS + "ms）: " + topic);
        } catch (Exception e) {
            throw new RuntimeException("获取 Topic 分区信息失败: " + topic + ", " + rootMessage(e), e);
        }
        if (partitionInfos == null || partitionInfos.isEmpty()) {
            throw new IllegalArgumentException("Topic 不存在或无分区: " + topic);
        }
        List<TopicPartition> partitions = new ArrayList<>(partitionInfos.size());
        for (org.apache.kafka.common.PartitionInfo pi : partitionInfos) {
            partitions.add(new TopicPartition(topic, pi.partition()));
        }
        return partitions;
    }

    /**
     * 计算各分区的截止 offset（exclusive）。
     * <p>
     * endTime 为闭区间，因此用 endTime + 1ms 查询"第一条严格晚于 endTime 的消息"的 offset，
     * 避免把时间戳恰好等于 endTime 的消息误排除。
     * 未指定 endTime 时以当前 endOffsets 快照为上界，保证搜索开始后新写入的消息不会无限拉长扫描。
     */
    private Map<TopicPartition, Long> resolveStopOffsets(KafkaConsumer<byte[], byte[]> consumer,
                                                         List<TopicPartition> allPartitions,
                                                         Long endTimestamp) {
        if (endTimestamp == null) {
            return new HashMap<>(consumer.endOffsets(allPartitions));
        }

        Map<TopicPartition, Long> timestampsToSearch = new HashMap<>();
        for (TopicPartition tp : allPartitions) {
            timestampsToSearch.put(tp, endTimestamp + 1);
        }
        Map<TopicPartition, OffsetAndTimestamp> endOffsetTimestamps = consumer.offsetsForTimes(timestampsToSearch);

        Map<TopicPartition, Long> stopOffsets = new HashMap<>();
        List<TopicPartition> needEndOffsets = new ArrayList<>();
        for (TopicPartition tp : allPartitions) {
            OffsetAndTimestamp oat = endOffsetTimestamps.get(tp);
            if (oat != null) {
                stopOffsets.put(tp, oat.offset());
            } else {
                // 该分区不存在晚于 endTime 的消息，截止位点取日志末尾
                needEndOffsets.add(tp);
            }
        }
        // 一次性批量查询，避免逐分区 RTT
        if (!needEndOffsets.isEmpty()) {
            stopOffsets.putAll(consumer.endOffsets(needEndOffsets));
        }
        log.info("根据 endTime 确定各分区截止 offset: {} 个分区有明确边界，{} 个分区取日志末尾",
                allPartitions.size() - needEndOffsets.size(), needEndOffsets.size());
        return stopOffsets;
    }

    private String requireText(String value, String name) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
        return value.trim();
    }

    private int clamp(Integer value, int defaultValue, int maxValue) {
        if (value == null || value <= 0) {
            return defaultValue;
        }
        return Math.min(value, maxValue);
    }

    private ZoneId resolveZone() {
        if (timeZone != null && !timeZone.trim().isEmpty()) {
            try {
                return ZoneId.of(timeZone.trim());
            } catch (Exception e) {
                log.warn("非法的时区配置 tools.kafka.time-zone={}，回退到系统默认时区", timeZone);
            }
        }
        return ZoneId.systemDefault();
    }

    private String truncate(String value) {
        if (value == null || value.length() <= MAX_VALUE_CHARS) {
            return value;
        }
        return value.substring(0, MAX_VALUE_CHARS) + "...[truncated, total " + value.length() + " chars]";
    }

    private String rootMessage(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String msg = cause.getMessage();
        return msg != null ? msg : cause.getClass().getSimpleName();
    }

    /**
     * 解析时间字符串为毫秒时间戳
     */
    private Long parseTime(String timeStr, ZoneId zone) {
        if (timeStr == null || timeStr.trim().isEmpty()) {
            return null;
        }
        try {
            LocalDateTime localDateTime = LocalDateTime.parse(timeStr.trim(), TIME_FORMATTER);
            return localDateTime.atZone(zone).toInstant().toEpochMilli();
        } catch (Exception e) {
            throw new IllegalArgumentException("时间格式错误，请使用 yyyy-MM-dd HH:mm:ss 格式，例如 2025-01-01 00:00:00。输入: " + timeStr);
        }
    }

    /**
     * 解析搜索关键词列表（逗号分隔，AND 逻辑）
     */
    private List<String> parseSearchValues(String searchValue) {
        if (searchValue == null || searchValue.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<String> values = new ArrayList<>();
        for (String part : searchValue.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                values.add(trimmed);
            }
        }
        return values;
    }

    /**
     * 检查消息内容是否包含所有关键词（AND 逻辑）
     */
    private boolean matchesAllKeywords(String msgContent, List<String> keywords) {
        for (String keyword : keywords) {
            if (!msgContent.contains(keyword)) {
                return false;
            }
        }
        return true;
    }
}
