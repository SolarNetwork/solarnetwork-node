/* ==================================================================
 * PvlibExpectedPowerDatumFilterServiceServerTests.java - 1/12/2026 1:35:45 pm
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

import static java.util.Collections.emptyMap;
import static java.util.Map.entry;
import static net.solarnetwork.domain.datum.DatumSamplesType.Instantaneous;
import static net.solarnetwork.node.datum.pvlib.PvlibExpectedPowerDatumFilterService.DEFAULT_COMMAND;
import static net.solarnetwork.node.datum.pvlib.PvlibExpectedPowerDatumFilterService.DEFAULT_GHI_PROPERTY_NAME;
import static net.solarnetwork.node.datum.pvlib.PvlibExpectedPowerDatumFilterService.DEFAULT_POWER_PROPERTY_NAME;
import static net.solarnetwork.node.datum.pvlib.PvlibExpectedPowerDatumFilterService.DEFAULT_TEMP_AIR_PROPERTY_NAME;
import static org.assertj.core.api.BDDAssertions.and;
import static org.assertj.core.api.BDDAssertions.from;
import static org.assertj.core.api.InstanceOfAssertFactories.map;
import static org.mockito.Mockito.mock;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.util.Callback;
import org.junit.Before;
import org.junit.Test;
import com.fasterxml.jackson.databind.ObjectMapper;
import net.solarnetwork.codec.JsonUtils;
import net.solarnetwork.domain.datum.DatumSamples;
import net.solarnetwork.domain.datum.DatumSamplesOperations;
import net.solarnetwork.node.datum.pvlib.PvlibExpectedPowerDatumFilterService;
import net.solarnetwork.node.domain.datum.SimpleDatum;
import net.solarnetwork.node.service.DatumMetadataService;
import net.solarnetwork.node.service.MetadataService;
import net.solarnetwork.service.StaticOptionalService;
import net.solarnetwork.test.http.AbstractHttpServerTests;
import net.solarnetwork.test.http.TestHttpHandler;

/**
 * Test cases for the {@link PvlibExpectedPowerDatumFilterService} class,
 * calculating with the pvlib server.
 *
 * <p>
 * The server client is shared with the POA filter, and tested in depth by
 * {@link PvlibPoaDatumFilterServiceServerTests}.
 * </p>
 *
 * @author matt
 * @version 1.0
 */
@SuppressWarnings("static-access")
public class PvlibExpectedPowerDatumFilterServiceServerTests extends AbstractHttpServerTests {

	private static final String SOURCE_ID = "test.source";
	private static final Instant DATE = Instant.parse("2026-01-15T01:00:00Z");
	private static final int GHI = 800;

	/**
	 * Test filter that records the commands it is asked to run, without running
	 * them.
	 */
	private static class TestPvlibExpectedPowerDatumFilterService
			extends PvlibExpectedPowerDatumFilterService {

		private final List<List<String>> commands = new ArrayList<>(2);

		private TestPvlibExpectedPowerDatumFilterService() {
			super(InstantSource.fixed(DATE), new ObjectMapper(),
					new StaticOptionalService<>(mock(DatumMetadataService.class)),
					new StaticOptionalService<>(mock(MetadataService.class)));
		}

		@Override
		protected Map<String, ?> executeCommand(List<String> cmd) {
			commands.add(cmd);
			return Map.of("p_ac", 1);
		}

	}

	/**
	 * A request to the test pvlib server.
	 *
	 * @param method
	 *        the HTTP method
	 * @param path
	 *        the path
	 * @param body
	 *        the JSON body
	 */
	private record ServerRequest(String method, String path, Map<String, Object> body) {

	}

	/**
	 * Test pvlib server, which records the requests it serves before it
	 * responds.
	 */
	private static class TestPvlibServer extends TestHttpHandler {

		private final int status;
		private final String json;
		private final List<ServerRequest> requests = new CopyOnWriteArrayList<>();

		private TestPvlibServer(int status, String json) {
			super();
			this.status = status;
			this.json = json;
		}

		@Override
		protected boolean handleInternal(Request request, Response response, Callback callback)
				throws Exception {
			requests.add(new ServerRequest(request.getMethod(), request.getHttpURI().getPath(),
					JsonUtils.getStringMap(getRequestBody(request))));
			response.setStatus(status);
			respondWithJson(request, response, json);
			return true;
		}

	}

	private TestPvlibExpectedPowerDatumFilterService service;

	@Before
	public void setupService() {
		service = new TestPvlibExpectedPowerDatumFilterService();
		service.setLat(new BigDecimal("-36.8485"));
		service.setLon(new BigDecimal("174.7633"));
		service.setTimeZoneId("Pacific/Auckland");
		service.setTilt(new BigDecimal("15"));
		service.setAzimuth(new BigDecimal("90"));
		service.setPdc0(new BigDecimal("6000"));
		service.setGammaPdc(new BigDecimal("-0.0035"));
		service.setServerUrl(getHttpServerBaseUrl());
		service.serviceDidStartup();
	}

	private static SimpleDatum createTestDatum() {
		DatumSamples s = new DatumSamples();
		s.putInstantaneousSampleValue(DEFAULT_GHI_PROPERTY_NAME, GHI);
		s.putInstantaneousSampleValue(DEFAULT_TEMP_AIR_PROPERTY_NAME, 17);
		return SimpleDatum.nodeDatum(SOURCE_ID, DATE, s);
	}

	@Test
	public void server_postsOptions() {
		// GIVEN
		final TestPvlibServer server = new TestPvlibServer(200, """
				{"p_ac": 3729.48, "p_dc": 3876.37, "irradiance_source": "ghi", "clipping": false}""");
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
			.as("To the expected power calculation")
			.returns("/pv-expected-power", from(ServerRequest::path))
			.extracting(ServerRequest::body, map(String.class, Object.class))
			.as("Options posted without their --")
			.containsOnly(
					entry("latitude", "-36.8485"),
					entry("longitude", "174.7633"),
					entry("zone", "Pacific/Auckland"),
					entry("array-tilt", "15"),
					entry("array-azimuth", "90"),
					entry("transpose", "haydavies"),
					entry("pdc0", "6000"),
					entry("gamma-pdc", "-0.0035"),
					entry("racking", "open_rack_glass_polymer"),
					entry("irradiance", "800"),
					entry("temp-air", "17"),
					entry("date", "2026-01-15T14:00+13:00"))
			;
		and.then(service.commands)
			.as("Command not run")
			.isEmpty()
			;
		and.then(result)
			.as("Result changed")
			.isNotSameAs(datum.getSamples())
			.as("Expected AC power result extracted")
			.returns(new BigDecimal("3729.48"),
					from(s -> s.getSampleBigDecimal(Instantaneous, DEFAULT_POWER_PROPERTY_NAME)))
			.as("GHI property preserved")
			.returns(GHI, from(s -> s.getSampleInteger(Instantaneous, DEFAULT_GHI_PROPERTY_NAME)))
			;
		// @formatter:on
	}

	@Test
	public void server_postsInverterEfficiencyCurve() {
		// GIVEN
		final TestPvlibServer server = new TestPvlibServer(200, """
				{"p_ac": 3729.48, "p_dc": 3876.37}""");
		addHandler(server);
		service.setAcRating(new BigDecimal("5000"));
		service.setInverterEfficiencyCurveValue("10=96.2, 20=97.6, 30=97.9, 50=98.1, 75=98.0, 100=97.8");

		final SimpleDatum datum = createTestDatum();

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(server.requests)
			.as("Server called once")
			.hasSize(1)
			.element(0)
			.extracting(ServerRequest::body, map(String.class, Object.class))
			.as("Curve posted as text")
			.contains(
					entry("ac-rating", "5000"),
					entry("inverter-efficiency-curve", "10=96.2,20=97.6,30=97.9,50=98.1,75=98.0,100=97.8"))
			;
		// @formatter:on
	}

	@Test
	public void server_error_datumUnchanged() {
		// GIVEN
		final TestPvlibServer server = new TestPvlibServer(400, """
				{"error": "--gamma-pdc: value '-0.35' not a number between -0.02 and 0"}""");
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
	public void blankServerUrl_runsCommand() {
		// GIVEN
		service.setServerUrl(null);
		service.configurationChanged(null);
		final TestPvlibServer server = new TestPvlibServer(200, """
				{"p_ac": 3729.48}""");
		addHandler(server);

		final SimpleDatum datum = createTestDatum();

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(server.requests)
			.as("Server not called")
			.isEmpty()
			;
		and.then(service.commands)
			.as("Command run")
			.hasSize(1)
			.element(0)
			.as("Command is the expected power command")
			.returns(DEFAULT_COMMAND, from(cmd -> cmd.get(0)))
			;
		and.then(result)
			.as("Command result extracted")
			.returns(new BigDecimal("1"),
					from(s -> s.getSampleBigDecimal(Instantaneous, DEFAULT_POWER_PROPERTY_NAME)))
			;
		// @formatter:on
	}

}
