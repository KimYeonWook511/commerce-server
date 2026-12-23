package com.commerce.common.alert.slack;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Slack Incoming Webhook을 흉내 내는 로컬 HTTP 서버. 받은 요청을 남기고 정해 둔 상태 코드로 답한다.
 * 주소 경로에 {@link #SECRET}을 넣어, 로그·예외 메시지에 주소가 새는지 그 문자열로 본다.
 */
public final class FakeSlackWebhook implements AutoCloseable {

	public static final String SECRET = "secret-token";
	private static final String PATH = "/services/T000/B000/" + SECRET;

	private final HttpServer server;
	private final ExecutorService executor = Executors.newCachedThreadPool();
	private final List<ReceivedRequest> received = new CopyOnWriteArrayList<>();
	private final CountDownLatch released = new CountDownLatch(1);

	private volatile int status = 200;
	private volatile String body = "ok";
	private volatile boolean silent;

	public FakeSlackWebhook() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/", this::handle);
		server.setExecutor(executor);
		server.start();
	}

	public String url() {
		return "http://127.0.0.1:" + server.getAddress().getPort() + PATH;
	}

	public void respond(int status, String body) {
		this.status = status;
		this.body = body;
	}

	/** 요청을 받고 답하지 않는다 */
	public void neverRespond() {
		this.silent = true;
	}

	public List<ReceivedRequest> received() {
		return List.copyOf(received);
	}

	@Override
	public void close() {
		released.countDown();
		server.stop(0);
		executor.shutdownNow();
	}

	private void handle(HttpExchange exchange) throws IOException {
		try (exchange) {
			String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			received.add(new ReceivedRequest(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
				headers(exchange), requestBody));
			if (silent) {
				released.await();
				return;
			}
			byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(status, bytes.length);
			exchange.getResponseBody().write(bytes);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	private static Map<String, String> headers(HttpExchange exchange) {
		return exchange.getRequestHeaders().entrySet().stream()
			.collect(Collectors.toMap(entry -> entry.getKey().toLowerCase(Locale.ROOT),
				entry -> String.join(",", entry.getValue())));
	}

	public record ReceivedRequest(String method, String path, Map<String, String> headers, String body) {
	}
}
