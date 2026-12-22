package com.commerce.support;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import org.testcontainers.utility.DockerImageName;

public final class TestcontainersSupport {

	// JMM 가시성 문제(오래된 null) 해결을 위한 volatile 사용 (double-checked locking)
	private static volatile MySQLContainer<?> mysql;
	private static volatile GenericContainer<?> redis;
	private static volatile ConfluentKafkaContainer kafka;

	private static final Object MYSQL_LOCK = new Object();
	private static final Object REDIS_LOCK = new Object();
	private static final Object KAFKA_LOCK = new Object();

	private TestcontainersSupport() {
	}

	// Lazy Loading (필요할 때만 컨테이너를 시작함)
	public static void registerMySql(DynamicPropertyRegistry registry) {
		// System.out.println("Registering MySQL container");
		if (mysql == null) {
			synchronized (MYSQL_LOCK) {
				if (mysql == null) {
					MySQLContainer<?> created = new MySQLContainer<>("mysql:8.0")
						.withDatabaseName("commerce_db")
						.withUsername("test")
						.withPassword("test")
						// 통합 테스트 컨텍스트가 저마다 커넥션 풀을 들고 한 컨테이너를 나눠 쓴다.
						// 기본 상한(151)에서는 컨텍스트가 늘 때 뒤엣것이 연결을 못 얻어 로딩부터 실패한다.
						.withCommand("mysqld", "--max-connections=500");
					created.start();
					// start()를 한 이후에 참조를 해야함!! -> 초기화 중인 객체를 아래에서 사용하다 문제가 생길 수 있음
					mysql = created;
				}
			}
		}

		registry.add("spring.datasource.url", mysql::getJdbcUrl);
		registry.add("spring.datasource.username", mysql::getUsername);
		registry.add("spring.datasource.password", mysql::getPassword);
		registry.add("spring.datasource.driver-class-name", mysql::getDriverClassName);
		// integrationTest는 Flyway가 V1 적용 — test profile의 flyway.enabled: false override 무효화
		registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
		registry.add("spring.flyway.enabled", () -> true);
	}

	/**
	 * 공유 MySQL 컨테이너에 root로 연결한다. 테스트 계정이 읽지 못하는 서버 상태(잠금 대기 등)를 볼 때만 쓴다.
	 * Testcontainers MySQL 모듈은 root 비밀번호를 테스트 계정 비밀번호와 같게 둔다.
	 */
	public static Connection openMySqlRootConnection() throws SQLException {
		MySQLContainer<?> container = mysql;
		if (container == null) {
			throw new IllegalStateException("MySQL 컨테이너가 아직 시작되지 않았다. registerMySql을 먼저 불러야 한다.");
		}
		return DriverManager.getConnection(container.getJdbcUrl(), "root", container.getPassword());
	}

	public static void registerRedis(DynamicPropertyRegistry registry) {
		// System.out.println("Registering Redis container");
		if (redis == null) {
			synchronized (REDIS_LOCK) {
				if (redis == null) {
					// 배포랑 버전 맞춰야 함
					GenericContainer<?> created = new GenericContainer<>("redis:7.4")
						.withExposedPorts(6379);
					created.start();
					redis = created;
				}
			}
		}

		registry.add("spring.data.redis.host", redis::getHost);
		registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
	}

	public static void registerKafka(DynamicPropertyRegistry registry) {
		System.out.println("Registering Kafka container");
		ensureKafkaStarted();

		registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
		registry.add("spring.kafka.producer.key-serializer",
			() -> "org.apache.kafka.common.serialization.StringSerializer");
		registry.add("spring.kafka.producer.value-serializer",
			() -> "org.apache.kafka.common.serialization.StringSerializer");
		registry.add("spring.kafka.consumer.key-deserializer",
			() -> "org.apache.kafka.common.serialization.StringDeserializer");
		registry.add("spring.kafka.consumer.value-deserializer",
			() -> "org.apache.kafka.common.serialization.StringDeserializer");
	}

	public static String getKafkaBootstrapServers() {
		ensureKafkaStarted();
		return kafka.getBootstrapServers();
	}

	public static void createKafkaTopics(String... topicNames) {
		ensureKafkaStarted();

		List<NewTopic> topics = Arrays.stream(topicNames)
			.map(topicName -> new NewTopic(topicName, 1, (short)1))
			.toList();

		try (AdminClient adminClient = AdminClient.create(Map.of(
			"bootstrap.servers", kafka.getBootstrapServers()
		))) {
			adminClient.createTopics(topics).all().get(10, TimeUnit.SECONDS);
		} catch (Exception ex) {
			throw new IllegalStateException("Failed to create Kafka test topics", ex);
		}
	}

	private static void ensureKafkaStarted() {
		if (kafka == null) {
			synchronized (KAFKA_LOCK) {
				if (kafka == null) {
					ConfluentKafkaContainer created =
						new ConfluentKafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.6.1"));
					created.start();
					kafka = created;
				}
			}
		}
	}
}
