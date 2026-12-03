package com.commerce.payment.infrastructure.pg.toss;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 토스 응답을 흉내 내는 HTTP/1.1 서버. 받은 요청을 모두 남기고, 미리 넣어 둔 답을 차례로 돌려준다.
 *
 * <p>소켓을 직접 다룬다. 응답 뒤에 연결을 닫거나, 요청을 읽고 답하지 않은 채 닫는 것처럼 keep-alive 연결이
 * 끊기는 경우를 만들려면 연결을 손에 쥐어야 한다.
 */
final class FakeTossServer implements AutoCloseable {

	private final ServerSocket serverSocket;
	private final ExecutorService executor = Executors.newCachedThreadPool();
	private final Queue<Reply> replies = new ConcurrentLinkedQueue<>();
	private final List<ReceivedRequest> received = new CopyOnWriteArrayList<>();

	FakeTossServer() throws IOException {
		serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
		executor.submit(this::acceptLoop);
	}

	String baseUrl() {
		return "http://127.0.0.1:" + serverSocket.getLocalPort();
	}

	void reply(Reply reply) {
		replies.add(reply);
	}

	List<ReceivedRequest> received() {
		return List.copyOf(received);
	}

	long receivedCount(String method, String path) {
		return received.stream().filter(request -> request.method().equals(method) && request.path().equals(path))
			.count();
	}

	@Override
	public void close() throws IOException {
		serverSocket.close();
		executor.shutdownNow();
	}

	private void acceptLoop() {
		while (!serverSocket.isClosed()) {
			try {
				Socket socket = serverSocket.accept();
				executor.submit(() -> serve(socket));
			} catch (IOException ex) {
				return;
			}
		}
	}

	private void serve(Socket socket) {
		try (socket) {
			InputStream in = new BufferedInputStream(socket.getInputStream());
			OutputStream out = socket.getOutputStream();
			while (true) {
				ReceivedRequest request = readRequest(in);
				if (request == null) {
					return;
				}
				received.add(request);
				Reply reply = replies.poll();
				if (reply == null) {
					reply = Reply.of(500, "");
				}
				if (reply.delayMillis() > 0) {
					Thread.sleep(reply.delayMillis());
				}
				if (reply.dropWithoutReply()) {
					return;
				}
				write(out, reply);
				if (reply.closeAfterReply()) {
					return;
				}
			}
		} catch (IOException | InterruptedException ex) {
			// 클라이언트가 먼저 끊었거나 서버를 닫았다.
		}
	}

	private static void write(OutputStream out, Reply reply) throws IOException {
		byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
		String head = "HTTP/1.1 " + reply.status() + " X\r\n"
			+ "Content-Type: application/json\r\n"
			+ "Content-Length: " + body.length + "\r\n"
			+ "\r\n";
		out.write(head.getBytes(StandardCharsets.US_ASCII));
		out.write(body);
		out.flush();
	}

	private static ReceivedRequest readRequest(InputStream in) throws IOException {
		String requestLine = readLine(in);
		if (requestLine == null || requestLine.isEmpty()) {
			return null;
		}
		Map<String, String> headers = new LinkedHashMap<>();
		String line;
		while ((line = readLine(in)) != null && !line.isEmpty()) {
			int colon = line.indexOf(':');
			headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT), line.substring(colon + 1).trim());
		}
		byte[] body = readBody(in, headers);
		String[] parts = requestLine.split(" ");
		return new ReceivedRequest(parts[0], parts[1], headers, new String(body, StandardCharsets.UTF_8));
	}

	private static byte[] readBody(InputStream in, Map<String, String> headers) throws IOException {
		if (headers.containsKey("content-length")) {
			return in.readNBytes(Integer.parseInt(headers.get("content-length")));
		}
		if ("chunked".equalsIgnoreCase(headers.get("transfer-encoding"))) {
			ByteArrayOutputStream body = new ByteArrayOutputStream();
			int size;
			while ((size = Integer.parseInt(readLine(in).trim(), 16)) > 0) {
				body.write(in.readNBytes(size));
				readLine(in);
			}
			readLine(in);
			return body.toByteArray();
		}
		return new byte[0];
	}

	private static String readLine(InputStream in) throws IOException {
		ByteArrayOutputStream line = new ByteArrayOutputStream();
		int b;
		while ((b = in.read()) != -1) {
			if (b == '\n') {
				String text = line.toString(StandardCharsets.US_ASCII);
				return text.endsWith("\r") ? text.substring(0, text.length() - 1) : text;
			}
			line.write(b);
		}
		return line.size() == 0 ? null : line.toString(StandardCharsets.US_ASCII);
	}

	/**
	 * @param delayMillis      답하기 전에 기다리는 시간
	 * @param closeAfterReply  답한 뒤 {@code Connection: close} 없이 연결을 닫는다
	 * @param dropWithoutReply 요청을 읽고 답하지 않은 채 연결을 닫는다
	 */
	record Reply(int status, String body, long delayMillis, boolean closeAfterReply, boolean dropWithoutReply) {

		static Reply of(int status, String body) {
			return new Reply(status, body, 0, false, false);
		}

		Reply delayed(long millis) {
			return new Reply(status, body, millis, closeAfterReply, dropWithoutReply);
		}

		Reply thenClose() {
			return new Reply(status, body, delayMillis, true, dropWithoutReply);
		}

		static Reply drop() {
			return new Reply(0, "", 0, false, true);
		}
	}

	record ReceivedRequest(String method, String path, Map<String, String> headers, String body) {
	}
}
