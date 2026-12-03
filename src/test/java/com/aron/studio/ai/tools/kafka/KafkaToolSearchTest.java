package com.aron.studio.ai.tools.kafka;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * KafkaTool.searchMessage 端到端测试。
 * <p>
 * 使用 spring-kafka-test 内嵌的真实 Kafka broker（KRaft），
 * 通过 producer 写入受控时间戳的数据，覆盖时间边界、并发写入、脏数据、参数边界等场景。
 */
@SpringJUnitConfig(classes = KafkaToolSearchTest.Config.class)
@EmbeddedKafka(
        partitions = 1,
        topics = {},
        brokerProperties = {
                "auto.create.topics.enable=false",
                "offsets.topic.replication.factor=1",
                "transaction.state.log.replication.factor=1",
                "transaction.state.log.min.isr=1"
        })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class KafkaToolSearchTest {

    @Configuration
    static class Config {
    }

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 3 分区，用于验证多分区覆盖、关键词过滤、tombstone、超长 value */
    private static final String BASIC = "tool-test-basic";
    /** 1 分区，用于验证 beginTime / endTime 闭区间边界 */
    private static final String BOUNDARY = "tool-test-boundary";
    /** 1 分区，测试期间持续写入，用于验证不会空转到超时 */
    private static final String ACTIVE = "tool-test-active";
    /** 1 分区，含非法 UTF-8 字节，用于验证反序列化不会击穿整个搜索 */
    private static final String BINARY = "tool-test-binary";
    /** 无数据 */
    private static final String EMPTY = "tool-test-empty";
    /** 2100 条数据，用于验证 limitCount 上限钳制 */
    private static final String LARGE = "tool-test-large";

    private static final int BASIC_PER_PARTITION = 10;

    @Autowired
    private EmbeddedKafkaBroker broker;

    private KafkaTool kafkaTool;
    private KafkaProducer<String, String> stringProducer;
    private KafkaProducer<String, byte[]> bytesProducer;

    private long base;
    private long boundaryTs;

    private int basicExpected;
    private int basicKeywordExpected;

    @BeforeAll
    void setUp() {
        kafkaTool = new KafkaTool();
        broker.addTopics(
                new NewTopic(BASIC, 3, (short) 1),
                new NewTopic(BOUNDARY, 1, (short) 1),
                new NewTopic(ACTIVE, 1, (short) 1),
                new NewTopic(BINARY, 1, (short) 1),
                new NewTopic(EMPTY, 1, (short) 1),
                new NewTopic(LARGE, 3, (short) 1));

        Properties sp = new Properties();
        sp.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, broker.getBrokersAsString());
        sp.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        sp.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        sp.put(ProducerConfig.ACKS_CONFIG, "all");
        stringProducer = new KafkaProducer<>(sp);

        Properties bp = new Properties();
        bp.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, broker.getBrokersAsString());
        bp.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        bp.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        bp.put(ProducerConfig.ACKS_CONFIG, "all");
        bytesProducer = new KafkaProducer<>(bp);

        // 基准时间对齐到整秒，保证格式化成字符串后不丢精度
        base = (System.currentTimeMillis() - 300_000) / 1000 * 1000;
        boundaryTs = base + 3_000;

        seedBasic();
        seedBoundary();
        seedBinary();
        seedLarge();
    }

    @AfterAll
    void tearDown() {
        if (stringProducer != null) {
            stringProducer.close();
        }
        if (bytesProducer != null) {
            bytesProducer.close();
        }
    }

    // ==================== 数据准备 ====================

    private void seedBasic() {
        int searchable = 0;
        int keywordHits = 0;
        for (int p = 0; p < 3; p++) {
            for (int i = 0; i < BASIC_PER_PARTITION; i++) {
                long ts = base + i * 1000L;
                String value;
                if (i % 2 == 0) {
                    value = "order-" + p + "-" + i + " success paid amount=" + (100 + i);
                    keywordHits++;
                } else {
                    value = "order-" + p + "-" + i + " failed pending";
                }
                send(stringProducer, new ProducerRecord<>(BASIC, p, ts, "k-" + p + "-" + i, value));
                searchable++;
            }
        }
        // tombstone：value 为 null，不应出现在结果里
        send(stringProducer, new ProducerRecord<String, String>(BASIC, 0, base + 100, "k-tombstone", null));
        // 超长 value：验证截断
        String longValue = "LONGDATA-" + "x".repeat(20_000) + "-END";
        send(stringProducer, new ProducerRecord<>(BASIC, 1, base + 200, "k-long", longValue));
        searchable++;

        basicExpected = searchable;
        basicKeywordExpected = keywordHits;
        stringProducer.flush();
    }

    private void seedBoundary() {
        // 三条消息：B-1s、B、B+1s
        send(stringProducer, new ProducerRecord<>(BOUNDARY, 0, boundaryTs - 1000, "b-1", "before-boundary"));
        send(stringProducer, new ProducerRecord<>(BOUNDARY, 0, boundaryTs, "b0", "exact-boundary"));
        send(stringProducer, new ProducerRecord<>(BOUNDARY, 0, boundaryTs + 1000, "b1", "after-boundary"));
        stringProducer.flush();
    }

    private void seedBinary() {
        send(stringProducer, new ProducerRecord<>(BINARY, 0, base, "ok-1", "hello normal message"));
        // 非法 UTF-8 字节序列：旧实现用 StringDeserializer 会抛 SerializationException
        byte[] dirty = new byte[]{(byte) 0xFF, (byte) 0xFE, (byte) 0x00, (byte) 0xC3, (byte) 0x28, (byte) 0xA0, (byte) 0xA1};
        send(bytesProducer, new ProducerRecord<>(BINARY, 0, base + 1000, "bin-1", dirty));
        send(stringProducer, new ProducerRecord<>(BINARY, 0, base + 2000, "ok-2", "hello again"));
        bytesProducer.flush();
        stringProducer.flush();
    }

    private void seedLarge() {
        for (int p = 0; p < 3; p++) {
            for (int i = 0; i < 700; i++) {
                send(stringProducer, new ProducerRecord<>(LARGE, p, base + i * 10L, "big-" + p + "-" + i, "payload-" + p + "-" + i));
            }
        }
        stringProducer.flush();
    }

    private <K, V> void send(KafkaProducer<K, V> producer, ProducerRecord<K, V> record) {
        try {
            producer.send(record).get();
        } catch (Exception e) {
            throw new IllegalStateException("写入测试数据失败: " + record, e);
        }
    }

    private String brokers() {
        return broker.getBrokersAsString();
    }

    private String fmt(long epochMs) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMs), ZoneId.systemDefault()).format(FMT);
    }

    // ==================== 测试用例 ====================

    @Test
    @Order(1)
    @DisplayName("全量搜索：多分区全覆盖、tombstone 被跳过、超长 value 被截断、快速返回")
    void fullScan() {
        long start = System.nanoTime();
        // brokers 故意带首尾空格，验证参数 trim
        List<KafkaMessage> result = kafkaTool.searchMessage(
                "  " + brokers() + " ", BASIC, null, null, null, null, null);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        assertEquals(basicExpected, result.size(), "应返回全部非 tombstone 消息");

        Set<Integer> partitions = new HashSet<>();
        Set<String> identities = new HashSet<>();
        for (KafkaMessage m : result) {
            partitions.add(m.getPartition());
            assertTrue(identities.add(m.getPartition() + ":" + m.getOffset()), "结果不应重复");
            assertNotNull(m.getValue(), "tombstone 不应出现在结果中");
        }
        assertEquals(Set.of(0, 1, 2), partitions, "应覆盖全部 3 个分区");

        KafkaMessage longMsg = result.stream().filter(m -> "k-long".equals(m.getKey())).findFirst().orElseThrow();
        assertTrue(longMsg.getValue().length() < 8_500, "超长 value 应被截断");
        assertTrue(longMsg.getValue().endsWith("chars]"), "截断后应有标记");

        assertTrue(elapsedMs < 5_000, "静态 topic 全量搜索应在数秒内完成，实际 " + elapsedMs + "ms");
        System.out.printf("[fullScan] size=%d, partitions=%s, elapsed=%dms%n", result.size(), partitions, elapsedMs);
    }

    @Test
    @Order(2)
    @DisplayName("关键词 AND 过滤")
    void keywordAndFilter() {
        List<KafkaMessage> both = kafkaTool.searchMessage(brokers(), BASIC, "success,paid", null, null, null, null);
        assertEquals(basicKeywordExpected, both.size(), "AND 逻辑应只命中同时包含两个关键词的消息");

        List<KafkaMessage> sinceOnly = kafkaTool.searchMessage(brokers(), BASIC, "success", null, null, null, null);
        List<KafkaMessage> pendingOnly = kafkaTool.searchMessage(brokers(), BASIC, "pending", null, null, null, null);
        // 奇数下标的消息含 pending，每分区 5 条 × 3 分区
        assertEquals(15, pendingOnly.size(), "pending 命中数应为 15");
        // 本数据集里 success 的消息必然同时带 paid，故两者命中数相同
        assertEquals(both.size(), sinceOnly.size(), "本数据集里 success 与 success+paid 等价");

        List<KafkaMessage> none = kafkaTool.searchMessage(brokers(), BASIC, "不存在的关键词", null, null, null, null);
        assertTrue(none.isEmpty());
        System.out.printf("[keyword] both=%d, success=%d, pending=%d, none=%d%n",
                both.size(), sinceOnly.size(), pendingOnly.size(), none.size());
    }

    @Test
    @Order(3)
    @DisplayName("endTime 为闭区间：时间戳恰好等于 endTime 的消息必须被返回")
    void endTimeIsInclusive() {
        List<KafkaMessage> result = kafkaTool.searchMessage(
                brokers(), BOUNDARY, null, fmt(boundaryTs - 1000), fmt(boundaryTs), null, null);

        Set<String> keys = new HashSet<>();
        result.forEach(m -> keys.add(m.getKey()));
        assertEquals(Set.of("b-1", "b0"), keys,
                "endTime 闭区间应包含 exact-boundary，实际返回 " + keys);
        System.out.println("[endTimeInclusive] keys=" + keys);
    }

    @Test
    @Order(4)
    @DisplayName("beginTime 为闭区间：时间戳恰好等于 beginTime 的消息必须被返回")
    void beginTimeIsInclusive() {
        List<KafkaMessage> result = kafkaTool.searchMessage(
                brokers(), BOUNDARY, null, fmt(boundaryTs), null, null, null);

        Set<String> keys = new HashSet<>();
        result.forEach(m -> keys.add(m.getKey()));
        assertEquals(Set.of("b0", "b1"), keys, "beginTime 闭区间应包含 exact-boundary，实际返回 " + keys);
        System.out.println("[beginTimeInclusive] keys=" + keys);
    }

    @Test
    @Order(5)
    @DisplayName("活跃写入的 topic：搜索必须尽快返回，不能空转到超时")
    void activeTopicDoesNotSpinUntilTimeout() throws Exception {
        // 先写入一小段历史数据
        int history = 30;
        for (int i = 0; i < history; i++) {
            send(stringProducer, new ProducerRecord<>(ACTIVE, 0, base + i * 100L, "h-" + i, "history-" + i));
        }
        stringProducer.flush();

        AtomicBoolean running = new AtomicBoolean(true);
        AtomicInteger produced = new AtomicInteger();
        Thread writer = new Thread(() -> {
            int i = 0;
            while (running.get()) {
                try {
                    stringProducer.send(new ProducerRecord<>(ACTIVE, 0, "live-" + i, "live-message-" + i));
                    produced.incrementAndGet();
                    i++;
                    Thread.sleep(10);
                } catch (Exception e) {
                    return;
                }
            }
        }, "active-writer");
        writer.setDaemon(true);
        writer.start();

        long start = System.nanoTime();
        List<KafkaMessage> result;
        try {
            // timeout=1 分钟：旧实现会跑满 60s 才返回
            result = kafkaTool.searchMessage(brokers(), ACTIVE, null, null, null, 2000, 1);
        } finally {
            running.set(false);
            writer.join(5_000);
        }
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        int written = produced.get();

        // 允许包含极少数写入快照之前刚好落盘的消息（取决于 endOffsets 快照与写入的时序），
        // 核心断言是：不会持续追赶搜索开始后新写入的消息，且不会空转到超时。
        assertTrue(result.size() >= history, "草稿历史消息必须全部返回");
        assertTrue(result.size() < history + 50,
                "不应持续追赶新写入的消息，实际返回 " + result.size() + " 条，并发写入 " + written + " 条");
        assertTrue(elapsedMs < 15_000,
                "活跃 topic 上搜索必须快速返回（旧实现会跑满 60s 超时），实际 " + elapsedMs + "ms");
        System.out.printf("[activeTopic] elapsed=%dms, result=%d, 并发写入=%d 条%n", elapsedMs, result.size(), written);
    }

    @Test
    @Order(6)
    @DisplayName("含非法 UTF-8 的消息不会击穿整个搜索")
    void dirtyMessageDoesNotBreakSearch() {
        List<KafkaMessage> result = assertDoesNotThrow(
                () -> kafkaTool.searchMessage(brokers(), BINARY, "hello", null, null, null, null),
                "单条二进制/脏编码消息不应导致整个搜索抛异常");
        assertEquals(2, result.size(), "两条正常消息都应被检索到，脏消息被容忍");
        System.out.println("[dirtyMessage] size=" + result.size());
    }

    @Test
    @Order(7)
    @DisplayName("空 topic 返回空列表且快速返回")
    void emptyTopic() {
        long start = System.nanoTime();
        List<KafkaMessage> result = kafkaTool.searchMessage(brokers(), EMPTY, null, null, null, null, null);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertTrue(result.isEmpty());
        assertTrue(elapsedMs < 5_000, "空 topic 应立即返回，实际 " + elapsedMs + "ms");
        System.out.printf("[emptyTopic] size=0, elapsed=%dms%n", elapsedMs);
    }

    @Test
    @Order(8)
    @DisplayName("limitCount 生效，且超过上限被钳制到 2000")
    void limitCountClamp() {
        List<KafkaMessage> five = kafkaTool.searchMessage(brokers(), BASIC, null, null, null, 5, null);
        assertEquals(5, five.size(), "limitCount=5 应只返回 5 条");

        List<KafkaMessage> huge = kafkaTool.searchMessage(brokers(), LARGE, null, null, null, 999_999, null);
        assertEquals(2000, huge.size(), "limitCount 超过上限应被钳制为 2000，实际 " + huge.size());
        System.out.printf("[limitClamp] limit=5 -> %d, limit=999999 -> %d (总数据 2100)%n",
                five.size(), huge.size());
    }

    @Test
    @Order(9)
    @DisplayName("timeout 超过上限被钳制（不抛异常即可，行为验证靠日志）")
    void timeoutClamp() {
        long start = System.nanoTime();
        List<KafkaMessage> result = kafkaTool.searchMessage(brokers(), EMPTY, null, null, null, 10, 999_999);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertTrue(result.isEmpty());
        assertTrue(elapsedMs < 5_000, "钳制后不应因异常 timeout 值而长时间等待");
        System.out.printf("[timeoutClamp] elapsed=%dms%n", elapsedMs);
    }

    @Test
    @Order(10)
    @DisplayName("不存在的 topic：给出明确错误，耗时受 API 超时约束")
    void unknownTopicFailsFast() {
        long start = System.nanoTime();
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> kafkaTool.searchMessage(brokers(), "definitely-not-exists-topic", null, null, null, null, null));
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertTrue(ex.getMessage().contains("不存在"), "异常信息应说明 topic 不存在，实际: " + ex.getMessage());
        assertTrue(elapsedMs < 30_000, "应受 15s API 超时约束，实际 " + elapsedMs + "ms");
        System.out.printf("[unknownTopic] elapsed=%dms, msg=%s%n", elapsedMs, ex.getMessage());
    }

    @Test
    @Order(11)
    @DisplayName("参数校验：begin>end、时间格式错误、空 brokers/topic")
    void parameterValidation() {
        assertThrows(IllegalArgumentException.class, () -> kafkaTool.searchMessage(
                brokers(), BOUNDARY, null, fmt(boundaryTs), fmt(boundaryTs - 5000), null, null));

        assertThrows(IllegalArgumentException.class, () -> kafkaTool.searchMessage(
                brokers(), BOUNDARY, null, "2025/01/01 00:00:00", null, null, null));

        assertThrows(IllegalArgumentException.class, () -> kafkaTool.searchMessage(
                "   ", BOUNDARY, null, null, null, null, null));

        assertThrows(IllegalArgumentException.class, () -> kafkaTool.searchMessage(
                brokers(), "  ", null, null, null, null, null));
        System.out.println("[paramValidation] 4 类非法输入均被拒绝");
    }

    @Test
    @Order(12)
    @DisplayName("时间范围 + 关键词组合，且结果不重复")
    void timeRangeWithKeyword() {
        List<KafkaMessage> result = kafkaTool.searchMessage(
                brokers(), BASIC, "success,paid", fmt(base + 2000), fmt(base + 6000), null, null);

        // i ∈ {2,4,6} 为偶数（success+paid），ts = base + i*1000 ∈ [base+2000, base+6000]
        assertEquals(9, result.size(), "3 个分区 × 3 条( i=2,4,6 )，实际 " + result.size());
        for (KafkaMessage m : result) {
            assertTrue(m.getTimestamp() >= base + 2000 && m.getTimestamp() <= base + 6000);
            assertTrue(m.getValue().contains("success") && m.getValue().contains("paid"));
        }
        System.out.println("[timeRangeWithKeyword] size=" + result.size());
    }

    @Test
    @Order(14)
    @DisplayName("时间窗完全在数据范围之外：返回空且不进行无谓扫描")
    void outOfRangeTimeWindow() {
        long start = System.nanoTime();
        // beginTime 晚于全部数据：所有分区 offsetsForTimes 返回 null，应直接跳到末尾
        List<KafkaMessage> futureBegin = kafkaTool.searchMessage(
                brokers(), LARGE, null, fmt(base + 3_600_000L), null, null, null);
        // endTime 早于全部数据：截止 offset 为 0，起始位点即已越过边界
        List<KafkaMessage> pastEnd = kafkaTool.searchMessage(
                brokers(), LARGE, null, null, fmt(base - 3_600_000L), null, null);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        assertTrue(futureBegin.isEmpty(), "beginTime 晚于全部数据应返回空");
        assertTrue(pastEnd.isEmpty(), "endTime 早于全部数据应返回空");
        assertTrue(elapsedMs < 5_000, "越界时间窗应在秒级返回，实际 " + elapsedMs + "ms");
        System.out.printf("[outOfRange] futureBegin=%d, pastEnd=%d, elapsed=%dms%n",
                futureBegin.size(), pastEnd.size(), elapsedMs);
    }
}
