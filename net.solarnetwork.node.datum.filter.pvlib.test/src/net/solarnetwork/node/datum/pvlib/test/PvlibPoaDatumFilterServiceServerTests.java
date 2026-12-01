/* ==================================================================
 * PvlibPoaDatumFilterServiceServerTests.java - 1/12/2026 4:05:18 pm
 *
 * Copyright 2026 SolarNetwork.net Dev Team
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License as
 * published by the Free Software Foundation; either version 2 of
 * the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place, Suite 330, Boston, MA
 * 02111-1307 USA
 * ==================================================================
 */

package net.solarnetwork.node.datum.pvlib.test;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Collections.emptyMap;
import static java.util.Map.entry;
import static net.solarnetwork.domain.datum.DatumSamplesType.Instantaneous;
import static net.solarnetwork.node.datum.pvlib.PvlibPoaDatumFilterService.DEFAULT_GHI_PROPERTY_NAME;
import static net.solarnetwork.node.datum.pvlib.PvlibPoaDatumFilterService.DEFAULT_POA_PROPERTY_NAME;
import static org.assertj.core.api.BDDAssertions.and;
import static org.assertj.core.api.BDDAssertions.from;
import static org.assertj.core.api.InstanceOfAssertFactories.map;
import static org.mockito.Mockito.mock;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.IntPredicate;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.util.Callback;
import org.junit.Before;
import org.junit.Test;
import org.springframework.context.support.ResourceBundleMessageSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import net.solarnetwork.codec.JsonUtils;
import net.solarnetwork.domain.datum.DatumSamples;
import net.solarnetwork.domain.datum.DatumSamplesOperations;
import net.solarnetwork.node.datum.pvlib.BasePvlibDatumFilterService;
import net.solarnetwork.node.datum.pvlib.PvlibPoaDatumFilterService;
import net.solarnetwork.node.domain.datum.SimpleDatum;
import net.solarnetwork.node.service.DatumMetadataService;
import net.solarnetwork.node.service.MetadataService;
import net.solarnetwork.service.StaticOptionalService;
import net.solarnetwork.settings.KeyedSettingSpecifier;
import net.solarnetwork.settings.SettingSpecifier;
import net.solarnetwork.test.http.AbstractHttpServerTests;
import net.solarnetwork.test.http.TestHttpHandler;

/**
 * Test cases for the {@link PvlibPoaDatumFilterService} class, calculating with
 * the pvlib server.
 *
 * @author matt
 * @version 1.0
 */
@SuppressWarnings("static-access")
public class PvlibPoaDatumFilterServiceServerTests extends AbstractHttpServerTests {

	private static final String SOURCE_ID = "test.source";
	private static final Instant DATE = Instant.parse("2026-01-15T01:00:00Z");
	private static final int GHI = 800;

	/**
	 * Test filter that records the commands it is asked to run, without running
	 * them.
	 */
	private static class TestPvlibPoaDatumFilterService extends PvlibPoaDatumFilterService {

		private final List<List<String>> commands = new ArrayList<>(2);

		private TestPvlibPoaDatumFilterService() {
			super(InstantSource.fixed(DATE), new ObjectMapper(),
					new StaticOptionalService<>(mock(DatumMetadataService.class)),
					new StaticOptionalService<>(mock(MetadataService.class)));
		}

		@Override
		protected Map<String, ?> executeCommand(List<String> cmd) {
			commands.add(cmd);
			return Map.of("poa_global", 1);
		}

	}

	/**
	 * A request to the test pvlib server.
	 *
	 * @param method
	 *        the HTTP method
	 * @param path
	 *        the path
	 * @param contentType
	 *        the content type
	 * @param body
	 *        the JSON body
	 * @param clientPort
	 *        the client's port, which identifies its connection
	 */
	private record ServerRequest(String method, String path, String contentType,
			Map<String, Object> body, int clientPort) {

	}

	/**
	 * Test pvlib server, which records the requests it serves.
	 *
	 * <p>
	 * Each request is recorded before the response is sent, so it is recorded
	 * by the time the filter returns. {@link TestHttpHandler#isHandled()} is
	 * set only after the response is sent, so the tests do not use it.
	 * </p>
	 */
	private static class TestPvlibServer extends TestHttpHandler {

		private final int status;
		private final String json;
		private final long delayMillis;
		private final List<ServerRequest> requests = new CopyOnWriteArrayList<>();

		private TestPvlibServer(int status, String json) {
			this(status, json, 0);
		}

		private TestPvlibServer(int status, String json, long delayMillis) {
			super();
			this.status = status;
			this.json = json;
			this.delayMillis = delayMillis;
		}

		@Override
		protected boolean handleInternal(Request request, Response response, Callback callback)
				throws Exception {
			requests.add(new ServerRequest(request.getMethod(), request.getHttpURI().getPath(),
					request.getHeaders().get("Content-Type"),
					JsonUtils.getStringMap(getRequestBody(request)), Request.getRemotePort(request)));
			if ( delayMillis > 0 ) {
				Thread.sleep(delayMillis);
			}
			response.setStatus(status);
			respondWithJson(request, response, json);
			return true;
		}

	}

	/**
	 * Test pvlib server on a plain socket, which serves one connection at a
	 * time, and can drop requests or stall its responses.
	 *
	 * <p>
	 * A dropped request is read, then its connection closed without a response.
	 * This is what the filter sees when the pvlib server closes a kept-alive
	 * connection, which has waited too long for its next request, as that
	 * request arrives.
	 * </p>
	 */
	private static class SocketPvlibServer implements AutoCloseable {

		private static final byte[] JSON = """
				{"poa_global": 812.5}""".getBytes(UTF_8);

		private final ServerSocket socket;
		private final IntPredicate drop;
		private final long stallMillis;
		private final List<Integer> requestConnections = new CopyOnWriteArrayList<>();

		/**
		 * Constructor.
		 *
		 * @param drop
		 *        whether to drop a request, given its number, from 1
		 * @param stallMillis
		 *        if more than 0, send the response headers and the first byte
		 *        of the body, then wait this long and close the connection
		 * @throws IOException
		 *         if the server socket cannot be opened
		 */
		private SocketPvlibServer(IntPredicate drop, long stallMillis) throws IOException {
			this.socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
			this.drop = drop;
			this.stallMillis = stallMillis;
			final Thread t = new Thread(this::serve, "SocketPvlibServer");
			t.setDaemon(true);
			t.start();
		}

		private String baseUrl() {
			return "http://127.0.0.1:" + socket.getLocalPort();
		}

		private void serve() {
			try {
				for ( int conn = 1;; conn++ ) {
					try (Socket s = socket.accept()) {
						final InputStream in = s.getInputStream();
						final OutputStream out = s.getOutputStream();
						while ( readRequest(in) ) {
							// recorded before the response, so recorded when the filter returns
							requestConnections.add(conn);
							if ( drop.test(requestConnections.size()) ) {
								break;
							}
							out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n"
									+ "Content-Length: " + JSON.length + "\r\n\r\n").getBytes(US_ASCII));
							if ( stallMillis > 0 ) {
								out.write(JSON, 0, 1);
								out.flush();
								Thread.sleep(stallMillis);
								break;
							}
							out.write(JSON);
							out.flush();
						}
					}
				}
			} catch ( IOException | InterruptedException e ) {
				// closed
			}
		}

		private static boolean readRequest(InputStream in) throws IOException {
			final ByteArrayOutputStream head = new ByteArrayOutputStream();
			int c;
			while ( (c = in.read()) >= 0 ) {
				head.write(c);
				final String h = head.toString(US_ASCII);
				if ( h.endsWith("\r\n\r\n") ) {
					int length = 0;
					for ( String line : h.split("\r\n") ) {
						if ( line.regionMatches(true, 0, "Content-Length:", 0, 15) ) {
							length = Integer.parseInt(line.substring(15).trim());
						}
					}
					in.readNBytes(length);
					return true;
				}
			}
			return false;
		}

		@Override
		public void close() throws IOException {
			socket.close();
		}

	}

	private TestPvlibPoaDatumFilterService service;

	@Before
	public void setupService() {
		service = createService();
		service.serviceDidStartup();
	}

	private TestPvlibPoaDatumFilterService createService() {
		final TestPvlibPoaDatumFilterService s = new TestPvlibPoaDatumFilterService();
		s.setLat(new BigDecimal("-36.8485"));
		s.setLon(new BigDecimal("174.7633"));
		s.setTimeZoneId("Pacific/Auckland");
		s.setTilt(new BigDecimal("20"));
		s.setAzimuth(BigDecimal.ZERO);
		s.setServerUrl(getHttpServerBaseUrl());
		return s;
	}

	private static SimpleDatum createTestDatum() {
		DatumSamples s = new DatumSamples();
		s.putInstantaneousSampleValue(DEFAULT_GHI_PROPERTY_NAME, GHI);
		return SimpleDatum.nodeDatum(SOURCE_ID, DATE, s);
	}

	@Test
	public void serverUrl_default() {
		// GIVEN
		final PvlibPoaDatumFilterService filter = new PvlibPoaDatumFilterService(new ObjectMapper(),
				new StaticOptionalService<>(mock(DatumMetadataService.class)),
				new StaticOptionalService<>(mock(MetadataService.class)));
		final ResourceBundleMessageSource messageSource = new ResourceBundleMessageSource();
		messageSource.setBasenames(PvlibPoaDatumFilterService.class.getName(),
				BasePvlibDatumFilterService.class.getName(),
				"net.solarnetwork.node.service.support.BaseDatumFilterSupport");
		filter.setMessageSource(messageSource);

		// WHEN
		final List<SettingSpecifier> settings = filter.getSettingSpecifiers();

		// THEN
		// @formatter:off
		and.then(filter.getServerUrl())
			.as("Server URL defaults to the node's pvlib server")
			.isEqualTo("http://127.0.0.1:8099")
			;
		and.then(settings)
			.filteredOn(KeyedSettingSpecifier.class::isInstance)
			.extracting(s -> (KeyedSettingSpecifier<?>) s)
			.as("Server URL setting comes before the command settings")
			.extracting(KeyedSettingSpecifier::getKey)
			.containsSequence("serverUrl", "command", "commandTimeoutSeconds")
			;
		and.then(settings)
			.filteredOn(KeyedSettingSpecifier.class::isInstance)
			.extracting(s -> (KeyedSettingSpecifier<?>) s)
			.filteredOn(s -> "serverUrl".equals(s.getKey()))
			.as("Server URL setting default is the node's pvlib server")
			.singleElement()
			.returns("http://127.0.0.1:8099", from(KeyedSettingSpecifier::getDefaultValue))
			;
		and.then(messageSource.getMessage("serverUrl.key", null, Locale.ENGLISH))
			.as("Server URL setting has a title")
			.isEqualTo("Server URL")
			;
		// @formatter:on
	}

	@Test
	public void server_postsOptions() {
		// GIVEN
		final TestPvlibServer server = new TestPvlibServer(200, """
				{"poa_global": 812.5, "poa_front": 790.1}""");
		addHandler(server);

		final SimpleDatum datum = createTestDatum();

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(server.requests)
			.as("Server called once")
			.hasSize(1)
			.element(0)
			.as("Options posted")
			.returns("POST", from(ServerRequest::method))
			.as("To the GHI to POA calculation")
			.returns("/ghi-to-poa", from(ServerRequest::path))
			.as("As JSON")
			.returns("application/json", from(ServerRequest::contentType))
			.extracting(ServerRequest::body, map(String.class, Object.class))
			.as("Options posted without their --, with the date's UTC offset")
			.containsOnly(
					entry("latitude", "-36.8485"),
					entry("longitude", "174.7633"),
					entry("zone", "Pacific/Auckland"),
					entry("array-tilt", "20"),
					entry("array-azimuth", "0"),
					entry("transpose", "haydavies"),
					entry("irradiance", "800"),
					entry("date", "2026-01-15T14:00+13:00"))
			;
		and.then(service.commands)
			.as("Command not run")
			.isEmpty()
			;
		and.then(result)
			.as("Result changed")
			.isNotSameAs(datum.getSamples())
			.as("POA global result extracted")
			.returns(new BigDecimal("812.5"),
					from(s -> s.getSampleBigDecimal(Instantaneous, DEFAULT_POA_PROPERTY_NAME)))
			.as("GHI property preserved")
			.returns(GHI, from(s -> s.getSampleInteger(Instantaneous, DEFAULT_GHI_PROPERTY_NAME)))
			;
		// @formatter:on
	}

	@Test
	public void server_trailingSlash() {
		// GIVEN
		service.setServerUrl(getHttpServerBaseUrl() + "/");
		service.configurationChanged(null);
		final TestPvlibServer server = new TestPvlibServer(200, """
				{"poa_global": 812.5}""");
		addHandler(server);

		final SimpleDatum datum = createTestDatum();

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(server.requests)
			.as("Server called once")
			.hasSize(1)
			.element(0)
			.as("Calculation path appended without a double slash")
			.returns("/ghi-to-poa", from(ServerRequest::path))
			;
		// @formatter:on
	}

	@Test
	public void server_keepsConnectionAlive() {
		// GIVEN
		final TestPvlibServer server = new TestPvlibServer(200, """
				{"poa_global": 812.5}""");
		addHandler(server);

		final SimpleDatum datum1 = createTestDatum();
		final SimpleDatum datum2 = createTestDatum();

		// WHEN
		service.filter(datum1, datum1.getSamples(), emptyMap());
		service.filter(datum2, datum2.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(server.requests)
			.as("Server called twice")
			.hasSize(2)
			.extracting(ServerRequest::clientPort)
			.as("Both requests sent on the same connection")
			.containsOnly(server.requests.get(0).clientPort())
			;
		// @formatter:on
	}

	@Test
	public void server_error_datumUnchanged() {
		// GIVEN
		final TestPvlibServer server = new TestPvlibServer(400, """
				{"error": "--latitude: value '95.0' not a number between -90 and 90"}""");
		addHandler(server);

		final SimpleDatum datum = createTestDatum();

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(server.requests)
			.as("Server called once")
			.hasSize(1)
			;
		and.then(result)
			.as("Datum unchanged")
			.isSameAs(datum.getSamples())
			;
		and.then(service.commands)
			.as("Command not run instead")
			.isEmpty()
			;
		// @formatter:on
	}

	@Test
	public void server_notJson_datumUnchanged() {
		// GIVEN
		final TestPvlibServer server = new TestPvlibServer(200, "[812.5]");
		addHandler(server);

		final SimpleDatum datum = createTestDatum();

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(server.requests)
			.as("Server called once")
			.hasSize(1)
			;
		and.then(result)
			.as("Datum unchanged")
			.isSameAs(datum.getSamples())
			;
		and.then(service.commands)
			.as("Command not run instead")
			.isEmpty()
			;
		// @formatter:on
	}

	@Test
	public void server_unreachable_datumUnchanged() {
		// GIVEN
		stopHttpServer();

		final SimpleDatum datum = createTestDatum();

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(result)
			.as("Datum unchanged")
			.isSameAs(datum.getSamples())
			;
		and.then(service.commands)
			.as("Command not run instead")
			.isEmpty()
			;
		// @formatter:on
	}

	@Test
	public void server_timeout_datumUnchanged() {
		// GIVEN
		service.setCommandTimeoutSeconds(1);
		service.configurationChanged(null);
		final TestPvlibServer server = new TestPvlibServer(200, """
				{"poa_global": 812.5}""", 2500);
		addHandler(server);

		final SimpleDatum datum = createTestDatum();

		// WHEN
		final long start = System.currentTimeMillis();
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());
		final long duration = System.currentTimeMillis() - start;

		// THEN
		// @formatter:off
		and.then(duration)
			.as("Filter waited for the timeout only")
			.isLessThan(2500L)
			;
		and.then(result)
			.as("Datum unchanged")
			.isSameAs(datum.getSamples())
			;
		and.then(service.commands)
			.as("Command not run instead")
			.isEmpty()
			;
		// @formatter:on
	}

	@Test
	public void server_stalledBody_datumUnchanged() throws IOException {
		try (SocketPvlibServer server = new SocketPvlibServer(n -> false, 2500)) {
			// GIVEN
			service.setServerUrl(server.baseUrl());
			service.setCommandTimeoutSeconds(1);
			service.configurationChanged(null);

			final SimpleDatum datum = createTestDatum();

			// WHEN
			final long start = System.currentTimeMillis();
			DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());
			final long duration = System.currentTimeMillis() - start;

			// THEN
			// @formatter:off
			and.then(duration)
				.as("Filter waited for the timeout only, though the response headers arrived")
				.isLessThan(2500L)
				;
			and.then(server.requestConnections)
				.as("Request not tried again after the timeout")
				.containsExactly(1)
				;
			and.then(result)
				.as("Datum unchanged")
				.isSameAs(datum.getSamples())
				;
			// @formatter:on
		}
	}

	@Test
	public void server_droppedConnection_retried() throws IOException {
		try (SocketPvlibServer server = new SocketPvlibServer(n -> n == 2, 0)) {
			// GIVEN
			service.setServerUrl(server.baseUrl());
			service.configurationChanged(null);

			final SimpleDatum datum1 = createTestDatum();
			final SimpleDatum datum2 = createTestDatum();

			// WHEN
			DatumSamplesOperations result1 = service.filter(datum1, datum1.getSamples(), emptyMap());
			DatumSamplesOperations result2 = service.filter(datum2, datum2.getSamples(), emptyMap());

			// THEN
			// @formatter:off
			and.then(server.requestConnections)
				.as("Second request sent on the kept-alive connection, dropped, then sent on a new one")
				.containsExactly(1, 1, 2)
				;
			and.then(List.of(result1, result2))
				.as("Both datums have the POA result")
				.allSatisfy(s -> and.then(s.getSampleBigDecimal(Instantaneous, DEFAULT_POA_PROPERTY_NAME))
						.isEqualTo(new BigDecimal("812.5")))
				;
			// @formatter:on
		}
	}

	@Test
	public void server_droppedTwice_datumUnchanged() throws IOException {
		try (SocketPvlibServer server = new SocketPvlibServer(n -> true, 0)) {
			// GIVEN
			service.setServerUrl(server.baseUrl());
			service.configurationChanged(null);

			final SimpleDatum datum = createTestDatum();

			// WHEN
			DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

			// THEN
			// @formatter:off
			and.then(server.requestConnections)
				.as("Dropped request tried once more, on a new connection, and no more")
				.containsExactly(1, 2)
				;
			and.then(result)
				.as("Datum unchanged")
				.isSameAs(datum.getSamples())
				;
			and.then(service.commands)
				.as("Command not run instead")
				.isEmpty()
				;
			// @formatter:on
		}
	}

	@Test
	public void server_notStarted_datumUnchanged() {
		// GIVEN
		final TestPvlibPoaDatumFilterService filter = createService();
		final TestPvlibServer server = new TestPvlibServer(200, """
				{"poa_global": 812.5}""");
		addHandler(server);

		final SimpleDatum datum = createTestDatum();

		// WHEN
		DatumSamplesOperations result = filter.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(server.requests)
			.as("Server not called before the filter starts")
			.isEmpty()
			;
		and.then(result)
			.as("Datum unchanged")
			.isSameAs(datum.getSamples())
			;
		and.then(filter.commands)
			.as("Command not run instead")
			.isEmpty()
			;
		// @formatter:on
	}

	@Test
	public void server_shutdown_datumUnchanged() {
		// GIVEN
		final TestPvlibServer server = new TestPvlibServer(200, """
				{"poa_global": 812.5}""");
		addHandler(server);
		service.serviceDidShutdown();

		final SimpleDatum datum = createTestDatum();

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(server.requests)
			.as("Server not called after the filter shuts down")
			.isEmpty()
			;
		and.then(result)
			.as("Datum unchanged")
			.isSameAs(datum.getSamples())
			;
		// @formatter:on
	}

	@Test
	public void configurationChanged_serverUrlSet() {
		// GIVEN
		service.setServerUrl(null);
		service.configurationChanged(null);
		final TestPvlibServer server = new TestPvlibServer(200, """
				{"poa_global": 812.5}""");
		addHandler(server);

		final SimpleDatum datum = createTestDatum();

		// WHEN
		service.setServerUrl(getHttpServerBaseUrl());
		service.configurationChanged(null);
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(server.requests)
			.as("Server called once its URL is configured")
			.hasSize(1)
			;
		and.then(service.commands)
			.as("Command not run")
			.isEmpty()
			;
		and.then(result)
			.as("POA global result extracted")
			.returns(new BigDecimal("812.5"),
					from(s -> s.getSampleBigDecimal(Instantaneous, DEFAULT_POA_PROPERTY_NAME)))
			;
		// @formatter:on
	}

	@Test
	public void server_notHttp_datumUnchanged() {
		// GIVEN
		service.setServerUrl("ftp://127.0.0.1:8099");
		service.configurationChanged(null);

		final SimpleDatum datum = createTestDatum();

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(result)
			.as("Datum unchanged")
			.isSameAs(datum.getSamples())
			;
		and.then(service.commands)
			.as("Command not run instead")
			.isEmpty()
			;
		// @formatter:on
	}

	@Test
	public void blankServerUrl_runsCommand() {
		// GIVEN
		service.setServerUrl(" ");
		service.configurationChanged(null);
		final TestPvlibServer server = new TestPvlibServer(200, """
				{"poa_global": 812.5}""");
		addHandler(server);

		final SimpleDatum datum = createTestDatum();

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(service.getServerUrl())
			.as("Blank server URL is no server URL")
			.isNull()
			;
		and.then(server.requests)
			.as("Server not called")
			.isEmpty()
			;
		and.then(service.commands)
			.as("Command run")
			.hasSize(1)
			.element(0)
			.as("Command is the configured command")
			.returns(service.getCommand(), from(cmd -> cmd.get(0)))
			;
		and.then(result)
			.as("Command result extracted")
			.returns(new BigDecimal("1"),
					from(s -> s.getSampleBigDecimal(Instantaneous, DEFAULT_POA_PROPERTY_NAME)))
			;
		// @formatter:on
	}

}
