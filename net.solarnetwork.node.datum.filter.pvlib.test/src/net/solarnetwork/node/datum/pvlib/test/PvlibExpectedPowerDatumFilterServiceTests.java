/* ==================================================================
 * PvlibExpectedPowerDatumFilterServiceTests.java - 1/12/2026 1:35:45 pm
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
import static java.util.Collections.singleton;
import static java.util.Map.entry;
import static net.solarnetwork.domain.datum.DatumSamplesType.Instantaneous;
import static net.solarnetwork.domain.datum.DatumSamplesType.Status;
import static net.solarnetwork.node.datum.pvlib.PvlibExpectedPowerDatumFilterService.DEFAULT_COMMAND;
import static net.solarnetwork.node.datum.pvlib.PvlibExpectedPowerDatumFilterService.DEFAULT_GHI_PROPERTY_NAME;
import static net.solarnetwork.node.datum.pvlib.PvlibExpectedPowerDatumFilterService.DEFAULT_POWER_PROPERTY_NAME;
import static net.solarnetwork.node.datum.pvlib.PvlibExpectedPowerDatumFilterService.DEFAULT_TEMP_AIR_PROPERTY_NAME;
import static net.solarnetwork.node.datum.pvlib.PvlibExpectedPowerDatumFilterService.DEFAULT_WIND_SPEED_PROPERTY_NAME;
import static org.assertj.core.api.BDDAssertions.and;
import static org.assertj.core.api.BDDAssertions.from;
import static org.assertj.core.groups.Tuple.tuple;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.context.support.ResourceBundleMessageSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import net.solarnetwork.common.expr.spel.SpelExpressionService;
import net.solarnetwork.domain.datum.DatumSamples;
import net.solarnetwork.domain.datum.DatumSamplesOperations;
import net.solarnetwork.domain.datum.GeneralDatumMetadata;
import net.solarnetwork.node.datum.pvlib.BasePvlibDatumFilterService;
import net.solarnetwork.node.datum.pvlib.InverterEfficiencyCurve;
import net.solarnetwork.node.datum.pvlib.PvlibExpectedPowerDatumFilterService;
import net.solarnetwork.node.datum.pvlib.Racking;
import net.solarnetwork.node.domain.datum.SimpleDatum;
import net.solarnetwork.node.service.DatumMetadataService;
import net.solarnetwork.node.service.MetadataService;
import net.solarnetwork.node.service.support.ExpressionConfig;
import net.solarnetwork.service.OptionalService;
import net.solarnetwork.service.OptionalService.OptionalFilterableService;
import net.solarnetwork.service.StaticOptionalService;
import net.solarnetwork.service.StaticOptionalServiceCollection;
import net.solarnetwork.settings.KeyedSettingSpecifier;
import net.solarnetwork.settings.MultiValueSettingSpecifier;
import net.solarnetwork.settings.SettingSpecifier;

/**
 * Test cases for the {@link PvlibExpectedPowerDatumFilterService} class,
 * running its command.
 *
 * @author matt
 * @version 1.0
 */
@SuppressWarnings("static-access")
public class PvlibExpectedPowerDatumFilterServiceTests {

	private static final String SOURCE_ID = "test.source";
	private static final String META_PATH = "/pm/pv-site";
	private static final String META_KEY = "pv-site";
	private static final String ALT_META_PATH = "/pm/pv-arrays/east";
	private static final String ALT_META_KEY = "pv-arrays";
	private static final Instant DATE = Instant.parse("2026-01-15T01:00:00Z");
	private static final int GHI = 800;
	private static final String POA_PROPERTY_NAME = "irradiance_poa";
	private static final BigDecimal POA = new BigDecimal("812.5");
	private static final String POA_BACK_PROPERTY_NAME = "irradiance_poa_back";
	private static final BigDecimal POA_BACK = new BigDecimal("96.5");

	/** The expected power options that have metadata keys. */
	private static final String[] EXPECTED_POWER_VALUE_OPTIONS = new String[] { "--poa-sensor-tilt",
			"--poa-sensor-azimuth", "--gamma-pdc", "--install-date", "--degradation-rate", "--ac-rating",
			"--inverter-efficiency", "--inverter-efficiency-curve", "--loss-percent",
			"--loss-low-light-percent", "--loss-wiring-percent" };

	/** An inverter efficiency curve, in its text form. */
	private static final String CURVE = "10=96.2,20=97.6,30=97.9,50=98.1,75=98.0,100=97.8";

	/**
	 * Test filter that captures the command instead of running it.
	 */
	private static class TestPvlibExpectedPowerDatumFilterService
			extends PvlibExpectedPowerDatumFilterService {

		private final List<List<String>> commands = new ArrayList<>(2);
		private Map<String, ?> result = Map.of("p_ac", 3729, "p_dc", 3876);

		private TestPvlibExpectedPowerDatumFilterService(InstantSource clock, ObjectMapper objectMapper,
				OptionalService<DatumMetadataService> datumMetadataService,
				OptionalFilterableService<MetadataService> characteristicsMetadataService) {
			super(clock, objectMapper, datumMetadataService, characteristicsMetadataService);
		}

		@Override
		protected Map<String, ?> executeCommand(List<String> cmd) {
			commands.add(cmd);
			return result;
		}

	}

	private DatumMetadataService datumMetadataService;
	private MetadataService metadataService;
	private TestPvlibExpectedPowerDatumFilterService service;

	@Before
	public void setup() {
		datumMetadataService = mock(DatumMetadataService.class);
		metadataService = mock(MetadataService.class);
		service = new TestPvlibExpectedPowerDatumFilterService(InstantSource.fixed(DATE),
				new ObjectMapper(), new StaticOptionalService<>(datumMetadataService),
				new StaticOptionalService<>(metadataService));
		service.setLat(new BigDecimal("-36.8485"));
		service.setLon(new BigDecimal("174.7633"));
		service.setTimeZoneId("Pacific/Auckland");
		service.setTilt(new BigDecimal("15"));
		service.setAzimuth(new BigDecimal("90"));
		service.setPdc0(new BigDecimal("6000"));
		// no server, so the filter runs the command
		service.setServerUrl(null);
	}

	@After
	public void teardown() {
		then(datumMetadataService).shouldHaveNoMoreInteractions();
		then(metadataService).shouldHaveNoMoreInteractions();
	}

	private static SimpleDatum createTestDatum(Object... keyValuePairs) {
		DatumSamples s = new DatumSamples();
		for ( int i = 0; i < keyValuePairs.length; i += 2 ) {
			s.putInstantaneousSampleValue((String) keyValuePairs[i], (Number) keyValuePairs[i + 1]);
		}
		return SimpleDatum.nodeDatum(SOURCE_ID, DATE, s);
	}

	private static SimpleDatum createGhiDatum() {
		return createTestDatum(DEFAULT_GHI_PROPERTY_NAME, GHI);
	}

	private static Map<String, Object> pvCharacteristics(Object... keyValuePairs) {
		Map<String, Object> result = new LinkedHashMap<>(keyValuePairs.length / 2);
		for ( int i = 0; i < keyValuePairs.length; i += 2 ) {
			result.put((String) keyValuePairs[i], keyValuePairs[i + 1]);
		}
		return result;
	}

	private static GeneralDatumMetadata pvCharacteristicsMetadata(Map<String, Object> props) {
		GeneralDatumMetadata meta = new GeneralDatumMetadata();
		props.forEach((k, v) -> meta.putInfoValue(META_KEY, k, v));
		return meta;
	}

	/**
	 * Get the arguments of the one command executed by the service.
	 *
	 * @return the command arguments, as a map of option keys to values
	 */
	private Map<String, String> executedCommandArguments() {
		// @formatter:off
		and.then(service.commands)
			.as("Command executed once")
			.hasSize(1)
			;
		// @formatter:on
		final List<String> cmd = service.commands.get(0);
		// @formatter:off
		and.then(cmd)
			.as("Command is configured command")
			.first()
			.isEqualTo(service.getCommand())
			;
		and.then(cmd.size() - 1)
			.as("Command arguments are option/value pairs")
			.isEven()
			;
		// @formatter:on
		Map<String, String> args = new LinkedHashMap<>(cmd.size() / 2);
		for ( int i = 1; i < cmd.size(); i += 2 ) {
			args.put(cmd.get(i), cmd.get(i + 1));
		}
		return args;
	}

	@Test
	public void options_defaults() {
		// GIVEN
		final SimpleDatum datum = createGhiDatum();

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(service.getCommand())
			.as("Default command is the expected power command")
			.isEqualTo(DEFAULT_COMMAND)
			.endsWith("/bin/pv-expected-power")
			;
		and.then(executedCommandArguments())
			.as("Standard and expected power options provided")
			.containsOnly(
					entry("--latitude", "-36.8485"),
					entry("--longitude", "174.7633"),
					entry("--zone", "Pacific/Auckland"),
					entry("--array-tilt", "15"),
					entry("--array-azimuth", "90"),
					entry("--transpose", "haydavies"),
					entry("--pdc0", "6000"),
					entry("--racking", "open_rack_glass_polymer"),
					entry("--irradiance", "800"),
					entry("--date", "2026-01-15T14:00+13:00"))
			;
		// @formatter:on
	}

	@Test
	public void options_fromSettings() {
		// GIVEN
		service.setPoaSensorTilt(new BigDecimal("30"));
		service.setPoaSensorAzimuth(new BigDecimal("270"));
		service.setGammaPdc(new BigDecimal("-0.0035"));
		service.setRacking(Racking.CloseMountGlassGlass);
		service.setInstallDate("2021-03-01");
		service.setDegradationRate(new BigDecimal("0.006"));
		service.setAcRating(new BigDecimal("5000"));
		service.setInverterEfficiency(new BigDecimal("0.97"));
		service.setLossPercent(new BigDecimal("14.08"));
		service.setLossLowLightPercent(new BigDecimal("3"));
		service.setLossWiringPercent(new BigDecimal("1.5"));

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(executedCommandArguments())
			.as("Expected power options provided from settings")
			.contains(
					entry("--pdc0", "6000"),
					entry("--poa-sensor-tilt", "30"),
					entry("--poa-sensor-azimuth", "270"),
					entry("--gamma-pdc", "-0.0035"),
					entry("--racking", "close_mount_glass_glass"),
					entry("--install-date", "2021-03-01"),
					entry("--degradation-rate", "0.006"),
					entry("--ac-rating", "5000"),
					entry("--inverter-efficiency", "0.97"),
					entry("--loss-percent", "14.08"),
					entry("--loss-low-light-percent", "3"),
					entry("--loss-wiring-percent", "1.5"))
			;
		// @formatter:on
	}

	@Test
	public void options_rangeBoundaries() {
		// GIVEN
		service.setPdc0(new BigDecimal("1000000000"));
		service.setPoaSensorTilt(new BigDecimal("-90"));
		service.setGammaPdc(new BigDecimal("-0.02"));
		service.setDegradationRate(BigDecimal.ZERO);
		service.setAcRating(new BigDecimal("1000000000"));
		service.setInverterEfficiency(BigDecimal.ONE);
		service.setLossPercent(new BigDecimal("100"));
		service.setLossLowLightPercent(new BigDecimal("20"));
		service.setLossWiringPercent(BigDecimal.ZERO);

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(executedCommandArguments())
			.as("Options at range boundaries provided")
			.contains(
					entry("--pdc0", "1000000000"),
					entry("--poa-sensor-tilt", "-90"),
					entry("--gamma-pdc", "-0.02"),
					entry("--degradation-rate", "0"),
					entry("--ac-rating", "1000000000"),
					entry("--inverter-efficiency", "1"),
					entry("--loss-percent", "100"),
					entry("--loss-low-light-percent", "20"),
					entry("--loss-wiring-percent", "0"))
			;
		// @formatter:on
	}

	@Test
	public void options_outOfRange_notProvided() {
		// GIVEN
		service.setPoaSensorTilt(new BigDecimal("90.5"));
		// a datasheet's %/C value, not a fraction
		service.setGammaPdc(new BigDecimal("-0.35"));
		service.setInstallDate("2021-02-30");
		service.setDegradationRate(new BigDecimal("0.11"));
		service.setAcRating(BigDecimal.ZERO);
		service.setInverterEfficiency(BigDecimal.ZERO);
		// fractions, not percentages
		service.setInverterEfficiencyCurveValue("10=0.962,50=0.981,100=0.978");
		service.setLossPercent(new BigDecimal("-1"));
		service.setLossLowLightPercent(new BigDecimal("20.5"));
		service.setLossWiringPercent(new BigDecimal("-0.5"));

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(executedCommandArguments())
			.as("Out of range settings not provided")
			.doesNotContainKeys(EXPECTED_POWER_VALUE_OPTIONS)
			.as("DC rating provided")
			.containsEntry("--pdc0", "6000")
			;
		// @formatter:on
	}

	@Test
	public void inverterEfficiencyCurve_fromSettings_replacesEfficiency() {
		// GIVEN
		service.setAcRating(new BigDecimal("5000"));
		service.setInverterEfficiency(new BigDecimal("0.97"));
		// out of order, with spaces
		service.setInverterEfficiencyCurveValue(
				" 100=97.8, 10=96.2, 20=97.6, 30=97.9, 50=98.1, 75=98.0 ");

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(service.getInverterEfficiencyCurveValue())
			.as("Curve setting parsed, in load order")
			.isEqualTo(CURVE)
			;
		and.then(executedCommandArguments())
			.as("Curve provided from settings")
			.contains(
					entry("--ac-rating", "5000"),
					entry("--inverter-efficiency-curve", CURVE))
			.as("Curve replaces inverter efficiency")
			.doesNotContainKey("--inverter-efficiency")
			;
		// @formatter:on
	}

	@Test
	public void inverterEfficiencyCurve_invalidSetting_ignored() {
		// GIVEN
		service.setInverterEfficiency(new BigDecimal("0.97"));
		service.setInverterEfficiencyCurveValue(CURVE);
		final InverterEfficiencyCurve valid = service.getInverterEfficiencyCurve();
		// a typo leaves out a load=efficiency separator
		service.setInverterEfficiencyCurveValue("10=96.2, 20 97.6, 30=97.9, 50=98.1");
		final InverterEfficiencyCurve invalid = service.getInverterEfficiencyCurve();
		service.setInverterEfficiencyCurveValue(CURVE);
		service.setInverterEfficiencyCurveValue("  ");

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(valid)
			.as("Valid curve setting parsed")
			.hasToString(CURVE)
			;
		and.then(invalid)
			.as("Invalid curve setting is no curve")
			.isNull()
			;
		and.then(service.getInverterEfficiencyCurve())
			.as("Blank curve setting is no curve")
			.isNull()
			;
		and.then(executedCommandArguments())
			.as("Inverter efficiency provided without a curve")
			.containsEntry("--inverter-efficiency", "0.97")
			.doesNotContainKey("--inverter-efficiency-curve")
			;
		// @formatter:on
	}

	@Test
	public void datumMetadata_inverterEfficiencyCurve_overridesSettings() {
		// GIVEN
		service.setMetadataPath(META_PATH);
		service.setInverterEfficiencyCurveValue(CURVE);

		// a JSON object of loads to efficiencies, and an inverter efficiency that
		// the curve replaces
		final Map<String, Object> curve = new LinkedHashMap<>(4);
		curve.put("100", "97.0");
		curve.put("10", 95.1);
		curve.put("50", 97.4);
		// @formatter:off
		final GeneralDatumMetadata meta = pvCharacteristicsMetadata(pvCharacteristics(
				"inverterEfficiency", 0.98,
				"inverterEfficiencyCurve", curve));
		// @formatter:on
		given(datumMetadataService.getSourceMetadata(SOURCE_ID)).willReturn(meta);

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		then(datumMetadataService).should().getSourceMetadata(SOURCE_ID);
		// @formatter:off
		and.then(executedCommandArguments())
			.as("Curve provided from datum metadata object")
			.containsEntry("--inverter-efficiency-curve", "10=95.1,50=97.4,100=97.0")
			.as("Curve replaces inverter efficiency from metadata")
			.doesNotContainKey("--inverter-efficiency")
			;
		// @formatter:on
	}

	@Test
	public void datumMetadata_inverterEfficiencyCurve_replacesSettingEfficiency() {
		// GIVEN
		service.setMetadataPath(META_PATH);
		service.setInverterEfficiency(new BigDecimal("0.97"));

		final GeneralDatumMetadata meta = pvCharacteristicsMetadata(
				pvCharacteristics("inverterEfficiencyCurve", "100=97.0, 10=95.1, 50=97.4"));
		given(datumMetadataService.getSourceMetadata(SOURCE_ID)).willReturn(meta);

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		then(datumMetadataService).should().getSourceMetadata(SOURCE_ID);
		// @formatter:off
		and.then(executedCommandArguments())
			.as("Curve provided from datum metadata text")
			.containsEntry("--inverter-efficiency-curve", "10=95.1,50=97.4,100=97.0")
			.as("Curve replaces inverter efficiency setting")
			.doesNotContainKey("--inverter-efficiency")
			;
		// @formatter:on
	}

	@Test
	public void datumMetadata_invalidInverterEfficiencyCurve_keepsSetting() {
		// GIVEN
		service.setMetadataPath(META_PATH);
		service.setInverterEfficiencyCurveValue(CURVE);

		final GeneralDatumMetadata meta = pvCharacteristicsMetadata(
				pvCharacteristics("inverterEfficiencyCurve", "10=95.1, 50=97.4"));
		given(datumMetadataService.getSourceMetadata(SOURCE_ID)).willReturn(meta);

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		then(datumMetadataService).should().getSourceMetadata(SOURCE_ID);
		// @formatter:off
		and.then(executedCommandArguments())
			.as("Invalid metadata curve ignored, keeping setting curve")
			.containsEntry("--inverter-efficiency-curve", CURVE)
			;
		// @formatter:on
	}

	@Test
	public void noDcRating_skipped() {
		// GIVEN
		service.setPdc0(null);

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(service.commands)
			.as("Command not executed without a DC rating")
			.isEmpty()
			;
		and.then(result)
			.as("Datum unchanged")
			.isSameAs(datum.getSamples())
			;
		// @formatter:on
	}

	@Test
	public void invalidDcRating_skipped() {
		// GIVEN
		service.setPdc0(BigDecimal.ZERO);

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(service.commands)
			.as("Command not executed with an invalid DC rating")
			.isEmpty()
			;
		and.then(result)
			.as("Datum unchanged")
			.isSameAs(datum.getSamples())
			;
		// @formatter:on
	}

	@Test
	public void datumMetadata_overridesSettings() {
		// GIVEN
		service.setMetadataPath(META_PATH);
		service.setGammaPdc(new BigDecimal("-0.004"));
		service.setRacking(Racking.CloseMountGlassGlass);
		service.setLossPercent(new BigDecimal("11"));
		service.setLossLowLightPercent(new BigDecimal("3"));
		service.setLossWiringPercent(new BigDecimal("2"));

		// @formatter:off
		final GeneralDatumMetadata meta = pvCharacteristicsMetadata(pvCharacteristics(
				"pdc0", 6600,
				"poaSensorTilt", 20,
				"poaSensorAzimuth", 0,
				"gammaPdc", -0.0035,
				"racking", "open_rack_glass_glass",
				"installDate", "2020-06-30",
				"degradationRate", "0.004",
				"acRating", 5000,
				"inverterEfficiency", 0.98,
				"lossPercent", 12.5,
				"lossLowLightPercent", 2.5,
				"lossWiringPercent", 1));
		// @formatter:on
		given(datumMetadataService.getSourceMetadata(SOURCE_ID)).willReturn(meta);

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		then(datumMetadataService).should().getSourceMetadata(SOURCE_ID);
		// @formatter:off
		and.then(executedCommandArguments())
			.as("Expected power options provided from datum metadata")
			.contains(
					entry("--pdc0", "6600"),
					entry("--poa-sensor-tilt", "20"),
					entry("--poa-sensor-azimuth", "0"),
					entry("--gamma-pdc", "-0.0035"),
					entry("--racking", "open_rack_glass_glass"),
					entry("--install-date", "2020-06-30"),
					entry("--degradation-rate", "0.004"),
					entry("--ac-rating", "5000"),
					entry("--inverter-efficiency", "0.98"),
					entry("--loss-percent", "12.5"),
					entry("--loss-low-light-percent", "2.5"),
					entry("--loss-wiring-percent", "1"))
			;
		// @formatter:on
	}

	@Test
	public void datumMetadata_dcRating_calculates() {
		// GIVEN
		service.setPdc0(null);
		service.setMetadataPath(META_PATH);

		final GeneralDatumMetadata meta = pvCharacteristicsMetadata(pvCharacteristics("pdc0", 4800));
		given(datumMetadataService.getSourceMetadata(SOURCE_ID)).willReturn(meta);

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		then(datumMetadataService).should().getSourceMetadata(SOURCE_ID);
		// @formatter:off
		and.then(executedCommandArguments())
			.as("DC rating provided from datum metadata, without a setting")
			.containsEntry("--pdc0", "4800")
			;
		// @formatter:on
	}

	@Test
	public void datumMetadata_alternatePath_overridesMetadataPath() {
		// GIVEN
		service.setMetadataPath(META_PATH);
		service.setAlternateMetadataPath(ALT_META_PATH);

		// a site shared by all arrays, and this filter's array
		// @formatter:off
		final GeneralDatumMetadata meta = pvCharacteristicsMetadata(pvCharacteristics(
				"albedo", 0.2,
				"lossPercent", 12,
				"pdc0", 5000,
				"pvArrayAzimuth", 0));
		meta.putInfoValue(ALT_META_KEY, "east", pvCharacteristics(
				"pdc0", 6600,
				"pvArrayAzimuth", 90,
				"installDate", "2021-03-01"));
		// @formatter:on
		given(datumMetadataService.getSourceMetadata(SOURCE_ID)).willReturn(meta);

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		then(datumMetadataService).should().getSourceMetadata(SOURCE_ID);
		// @formatter:off
		and.then(executedCommandArguments())
			.as("Array options override site options")
			.contains(
					entry("--pdc0", "6600"),
					entry("--array-azimuth", "90"),
					entry("--install-date", "2021-03-01"))
			.as("Site options apply where the array has none")
			.contains(
					entry("--albedo", "0.2"),
					entry("--loss-percent", "12"))
			;
		// @formatter:on
	}

	@Test
	public void datumMetadata_overridesCharacteristicsMetadata() {
		// GIVEN
		service.setMetadataPath(META_PATH);
		service.setCharacteristicsMetadataServiceUid("pv");

		// @formatter:off
		final GeneralDatumMetadata pvMeta = pvCharacteristicsMetadata(pvCharacteristics(
				"pdc0", 5000,
				"gammaPdc", -0.0035,
				"racking", "insulated_back_glass_polymer"));
		// @formatter:on
		given(metadataService.getAllMetadata()).willReturn(pvMeta);

		final GeneralDatumMetadata meta = pvCharacteristicsMetadata(pvCharacteristics("pdc0", 5200));
		given(datumMetadataService.getSourceMetadata(SOURCE_ID)).willReturn(meta);

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		then(metadataService).should().getAllMetadata();
		then(datumMetadataService).should().getSourceMetadata(SOURCE_ID);
		// @formatter:off
		and.then(executedCommandArguments())
			.as("Expected power options merged from metadata sources")
			.contains(
					entry("--pdc0", "5200"),
					entry("--gamma-pdc", "-0.0035"),
					entry("--racking", "insulated_back_glass_polymer"))
			;
		// @formatter:on
	}

	@Test
	public void datumMetadata_invalid_keepsSettings() {
		// GIVEN
		service.setMetadataPath(META_PATH);
		service.setPoaSensorTilt(new BigDecimal("20"));
		service.setGammaPdc(new BigDecimal("-0.0035"));
		service.setRacking(Racking.CloseMountGlassGlass);
		service.setInstallDate("2021-03-01");
		service.setDegradationRate(new BigDecimal("0.005"));
		service.setAcRating(new BigDecimal("5000"));
		service.setInverterEfficiency(new BigDecimal("0.96"));
		service.setLossPercent(new BigDecimal("11"));
		service.setLossLowLightPercent(new BigDecimal("3"));
		service.setLossWiringPercent(new BigDecimal("2"));

		// @formatter:off
		final GeneralDatumMetadata meta = pvCharacteristicsMetadata(pvCharacteristics(
				"pdc0", -1,
				"poaSensorTilt", 95,
				"poaSensorAzimuth", "east",
				"gammaPdc", -0.35,
				"racking", "flat roof",
				"installDate", "last year",
				"degradationRate", 0.2,
				"acRating", 0,
				"inverterEfficiency", 1.2,
				"lossPercent", 101,
				"lossLowLightPercent", 25,
				"lossWiringPercent", "two"));
		// @formatter:on
		given(datumMetadataService.getSourceMetadata(SOURCE_ID)).willReturn(meta);

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		then(datumMetadataService).should().getSourceMetadata(SOURCE_ID);
		// @formatter:off
		and.then(executedCommandArguments())
			.as("Invalid metadata values ignored, keeping setting values")
			.contains(
					entry("--pdc0", "6000"),
					entry("--poa-sensor-tilt", "20"),
					entry("--gamma-pdc", "-0.0035"),
					entry("--racking", "close_mount_glass_glass"),
					entry("--install-date", "2021-03-01"),
					entry("--degradation-rate", "0.005"),
					entry("--ac-rating", "5000"),
					entry("--inverter-efficiency", "0.96"),
					entry("--loss-percent", "11"),
					entry("--loss-low-light-percent", "3"),
					entry("--loss-wiring-percent", "2"))
			.as("Invalid metadata value without a setting not provided")
			.doesNotContainKey("--poa-sensor-azimuth")
			;
		// @formatter:on
	}

	@Test
	public void ghiReading() {
		// GIVEN
		service.setPoaPropertyName(POA_PROPERTY_NAME);

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(executedCommandArguments())
			.as("GHI reading provided")
			.containsEntry("--irradiance", "800")
			.as("POA reading not provided when datum has none")
			.doesNotContainKey("--poa")
			;
		// @formatter:on
	}

	@Test
	public void poaReading() {
		// GIVEN
		service.setPoaPropertyName(POA_PROPERTY_NAME);

		final SimpleDatum datum = createTestDatum(POA_PROPERTY_NAME, POA);

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(executedCommandArguments())
			.as("POA reading provided")
			.containsEntry("--poa", "812.5")
			.as("GHI reading not provided when datum has none")
			.doesNotContainKey("--irradiance")
			.as("POA sensor in the array plane")
			.doesNotContainKeys("--poa-sensor-tilt", "--poa-sensor-azimuth")
			;
		// @formatter:on
	}

	@Test
	public void ghiAndPoaReadings() {
		// GIVEN
		service.setPoaPropertyName(POA_PROPERTY_NAME);

		final SimpleDatum datum = createTestDatum(DEFAULT_GHI_PROPERTY_NAME, GHI, POA_PROPERTY_NAME,
				POA);

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(executedCommandArguments())
			.as("GHI and POA readings provided")
			.contains(
					entry("--irradiance", "800"),
					entry("--poa", "812.5"))
			;
		// @formatter:on
	}

	@Test
	public void poaReading_sensorNotInArrayPlane() {
		// GIVEN
		service.setPoaPropertyName(POA_PROPERTY_NAME);
		service.setPoaSensorAzimuth(new BigDecimal("270"));

		final SimpleDatum datum = createTestDatum(POA_PROPERTY_NAME, POA);

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(executedCommandArguments())
			.as("POA reading provided with the sensor orientation")
			.contains(
					entry("--poa", "812.5"),
					entry("--poa-sensor-azimuth", "270"))
			.as("Array orientation provided")
			.contains(
					entry("--array-tilt", "15"),
					entry("--array-azimuth", "90"))
			;
		// @formatter:on
	}

	@Test
	public void poaReading_ghiPropertyEmpty() {
		// GIVEN
		service.setGhiPropertyName("");
		service.setPoaPropertyName(POA_PROPERTY_NAME);

		final SimpleDatum datum = createTestDatum(DEFAULT_GHI_PROPERTY_NAME, GHI, POA_PROPERTY_NAME,
				POA);

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(executedCommandArguments())
			.as("POA reading provided")
			.containsEntry("--poa", "812.5")
			.as("GHI reading not provided without a GHI property")
			.doesNotContainKey("--irradiance")
			;
		// @formatter:on
	}

	@Test
	public void poaBackReading() {
		// GIVEN
		service.setPoaPropertyName(POA_PROPERTY_NAME);
		service.setPoaBackPropertyName(POA_BACK_PROPERTY_NAME);

		final SimpleDatum datum = createTestDatum(POA_PROPERTY_NAME, POA, POA_BACK_PROPERTY_NAME,
				POA_BACK);

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(executedCommandArguments())
			.as("POA and rear POA readings provided")
			.contains(
					entry("--poa", "812.5"),
					entry("--poa-back", "96.5"))
			;
		// @formatter:on
	}

	@Test
	public void poaBackReading_notConfigured() {
		// GIVEN
		service.setPoaPropertyName(POA_PROPERTY_NAME);

		final SimpleDatum datum = createTestDatum(POA_PROPERTY_NAME, POA, POA_BACK_PROPERTY_NAME,
				POA_BACK);

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(executedCommandArguments())
			.as("POA reading provided")
			.containsEntry("--poa", "812.5")
			.as("Rear POA reading not provided without a rear POA property")
			.doesNotContainKey("--poa-back")
			;
		// @formatter:on
	}

	@Test
	public void poaBackReading_only_skipped() {
		// GIVEN
		service.setPoaPropertyName(POA_PROPERTY_NAME);
		service.setPoaBackPropertyName(POA_BACK_PROPERTY_NAME);

		final SimpleDatum datum = createTestDatum(POA_BACK_PROPERTY_NAME, POA_BACK);

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(service.commands)
			.as("Command not executed with only a rear POA reading")
			.isEmpty()
			;
		and.then(result)
			.as("Datum unchanged")
			.isSameAs(datum.getSamples())
			;
		// @formatter:on
	}

	@Test
	public void noIrradiance_skipped() {
		// GIVEN
		service.setPoaPropertyName(POA_PROPERTY_NAME);

		final SimpleDatum datum = createTestDatum(DEFAULT_TEMP_AIR_PROPERTY_NAME, 17);

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(service.commands)
			.as("Command not executed without an irradiance reading")
			.isEmpty()
			;
		and.then(result)
			.as("Datum unchanged")
			.isSameAs(datum.getSamples())
			;
		// @formatter:on
	}

	@Test
	public void poaReading_noPoaProperty_skipped() {
		// GIVEN
		final SimpleDatum datum = createTestDatum(POA_PROPERTY_NAME, POA);

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(service.commands)
			.as("Command not executed for a POA reading without a POA property")
			.isEmpty()
			;
		and.then(result)
			.as("Datum unchanged")
			.isSameAs(datum.getSamples())
			;
		// @formatter:on
	}

	@Test
	public void nonNumericGhi_poaReading() {
		// GIVEN
		service.setPoaPropertyName(POA_PROPERTY_NAME);

		final SimpleDatum datum = createTestDatum(POA_PROPERTY_NAME, POA);
		datum.getSamples().putSampleValue(Status, DEFAULT_GHI_PROPERTY_NAME, "n/a");

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(executedCommandArguments())
			.as("POA reading provided")
			.containsEntry("--poa", "812.5")
			.as("GHI that is not a number not provided")
			.doesNotContainKey("--irradiance")
			;
		// @formatter:on
	}

	@Test
	public void nonNumericGhi_skipped() {
		// GIVEN
		final SimpleDatum datum = createTestDatum();
		datum.getSamples().putSampleValue(Status, DEFAULT_GHI_PROPERTY_NAME, "n/a");

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(service.commands)
			.as("Command not executed for a GHI that is not a number")
			.isEmpty()
			;
		and.then(result)
			.as("Datum unchanged")
			.isSameAs(datum.getSamples())
			;
		// @formatter:on
	}

	@Test
	public void temperatureReadings() {
		// GIVEN
		service.setTempModulePropertyName("temp_module");

		// @formatter:off
		final SimpleDatum datum = createTestDatum(
				DEFAULT_GHI_PROPERTY_NAME, GHI,
				DEFAULT_TEMP_AIR_PROPERTY_NAME, new BigDecimal("17.5"),
				DEFAULT_WIND_SPEED_PROPERTY_NAME, 3.2,
				"temp_module", 41);
		// @formatter:on

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(executedCommandArguments())
			.as("Temperature and wind readings provided")
			.contains(
					entry("--temp-air", "17.5"),
					entry("--wind-speed", "3.2"),
					entry("--temp-module", "41"))
			;
		// @formatter:on
	}

	@Test
	public void temperatureReadings_notConfigured() {
		// GIVEN
		service.setTempAirPropertyName("");
		service.setWindSpeedPropertyName(null);

		// @formatter:off
		final SimpleDatum datum = createTestDatum(
				DEFAULT_GHI_PROPERTY_NAME, GHI,
				DEFAULT_TEMP_AIR_PROPERTY_NAME, 17,
				DEFAULT_WIND_SPEED_PROPERTY_NAME, 3,
				"temp_module", 41);
		// @formatter:on

		// WHEN
		service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(executedCommandArguments())
			.as("Readings without a property not provided")
			.doesNotContainKeys("--temp-air", "--wind-speed", "--temp-module")
			;
		// @formatter:on
	}

	@Test
	public void powerResult() {
		// GIVEN
		service.result = Map.of("p_ac", 3729.48, "p_dc", 3876.37, "clipping", false);

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(result)
			.as("Result changed")
			.isNotSameAs(datum.getSamples())
			.as("Expected AC power result extracted")
			.returns(new BigDecimal("3729.48"),
					from(s -> s.getSampleBigDecimal(Instantaneous, DEFAULT_POWER_PROPERTY_NAME)))
			.as("GHI property preserved")
			.returns(GHI, from(s -> s.getSampleInteger(Instantaneous, DEFAULT_GHI_PROPERTY_NAME)))
			.as("Other result values not added without expressions")
			.returns(null, from(s -> s.findSampleValue("p_dc")))
			.returns(null, from(s -> s.findSampleValue("clipping")))
			;
		and.then(datum.getSamples())
			.as("Input samples unchanged")
			.returns(null, from(s -> s.findSampleValue(DEFAULT_POWER_PROPERTY_NAME)))
			;
		// @formatter:on
	}

	@Test
	public void powerResult_customKeyAndProperty() {
		// GIVEN
		service.setPowerResultKey("p_dc");
		service.setPowerPropertyName("watts_dc_expected");
		service.result = Map.of("p_ac", 3729.48, "p_dc", 3876.37);

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(result)
			.as("Expected DC power result extracted to the configured property")
			.returns(new BigDecimal("3876.37"),
					from(s -> s.getSampleBigDecimal(Instantaneous, "watts_dc_expected")))
			.as("Default property not added")
			.returns(null, from(s -> s.findSampleValue(DEFAULT_POWER_PROPERTY_NAME)))
			;
		// @formatter:on
	}

	@Test
	public void powerResult_night() {
		// GIVEN
		service.result = Map.of("p_ac", 0.0, "p_dc", 0.0);

		final SimpleDatum datum = createTestDatum(DEFAULT_GHI_PROPERTY_NAME, 0);

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(result)
			.as("Zero expected power added, so a meter accumulates nothing")
			.returns(0, from(s -> s.getSampleBigDecimal(Instantaneous, DEFAULT_POWER_PROPERTY_NAME)
					.compareTo(BigDecimal.ZERO)))
			;
		// @formatter:on
	}

	@Test
	public void powerResult_missingKey() {
		// GIVEN
		service.result = Map.of("p_dc", 3876.37);

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(result)
			.as("Property not added when result has no value for the key")
			.returns(null, from(s -> s.findSampleValue(DEFAULT_POWER_PROPERTY_NAME)))
			.as("GHI property preserved")
			.returns(GHI, from(s -> s.getSampleInteger(Instantaneous, DEFAULT_GHI_PROPERTY_NAME)))
			;
		// @formatter:on
	}

	@Test
	public void expressions_resultValues() {
		// GIVEN
		final SpelExpressionService exprService = new SpelExpressionService();
		service.setExpressionServices(new StaticOptionalServiceCollection<>(singleton(exprService)));

		// @formatter:off
		service.result = Map.of(
				"p_ac", 3729,
				"p_dc", 3876,
				"effective_irradiance", 793.5,
				"temp_cell", 40.5,
				"irradiance_source", "ghi",
				"clipping", true);
		service.setExpressionConfigs(new ExpressionConfig[] {
				new ExpressionConfig("watts_dc_expected", Instantaneous, "p_dc", exprService.getUid()),
				new ExpressionConfig("dc_loss", Instantaneous, "p_dc - p_ac", exprService.getUid()),
				new ExpressionConfig("irradiance_eff", Instantaneous, "effective_irradiance",
						exprService.getUid()),
				new ExpressionConfig("temp_cell", Instantaneous, "temp_cell", exprService.getUid()),
				new ExpressionConfig("clipped", Instantaneous, "clipping ? 1 : 0",
						exprService.getUid()),
				new ExpressionConfig("source", Status, "irradiance_source", exprService.getUid()),
				new ExpressionConfig("watts_expected_2", Instantaneous, "watts_expected * 2",
						exprService.getUid()),
		});
		// @formatter:on

		final SimpleDatum datum = createGhiDatum();

		// WHEN
		DatumSamplesOperations result = service.filter(datum, datum.getSamples(), emptyMap());

		// THEN
		// @formatter:off
		and.then(result)
			.as("Power property added")
			.returns(3729, from(s -> s.getSampleInteger(Instantaneous, DEFAULT_POWER_PROPERTY_NAME)))
			.as("Result value available to expression")
			.returns(3876, from(s -> s.getSampleInteger(Instantaneous, "watts_dc_expected")))
			.as("Result values combined by expression")
			.returns(147, from(s -> s.getSampleInteger(Instantaneous, "dc_loss")))
			.as("Decimal result values available to expressions")
			.returns(new BigDecimal("793.5"),
					from(s -> s.getSampleBigDecimal(Instantaneous, "irradiance_eff")))
			.returns(new BigDecimal("40.5"),
					from(s -> s.getSampleBigDecimal(Instantaneous, "temp_cell")))
			.as("Boolean result value available to expression")
			.returns(1, from(s -> s.getSampleInteger(Instantaneous, "clipped")))
			.as("String result value available to expression")
			.returns("ghi", from(s -> s.getSampleString(Status, "source")))
			.as("Power property available to expression")
			.returns(7458, from(s -> s.getSampleInteger(Instantaneous, "watts_expected_2")))
			;
		// @formatter:on
	}

	@Test
	public void settings() {
		// GIVEN
		final ResourceBundleMessageSource messageSource = new ResourceBundleMessageSource();
		messageSource.setBasenames(PvlibExpectedPowerDatumFilterService.class.getName(),
				BasePvlibDatumFilterService.class.getName(),
				"net.solarnetwork.node.service.support.BaseDatumFilterSupport",
				"net.solarnetwork.service.support.BasicIdentifiable");
		service.setMessageSource(messageSource);

		// WHEN
		final List<SettingSpecifier> settings = service.getSettingSpecifiers();

		// THEN
		// @formatter:off
		and.then(service.getSettingUid())
			.as("Setting UID")
			.isEqualTo("net.solarnetwork.node.datum.filter.pvlib.expow")
			;
		final List<KeyedSettingSpecifier<?>> keyed = settings.stream()
				.filter(KeyedSettingSpecifier.class::isInstance)
				.<KeyedSettingSpecifier<?>> map(s -> (KeyedSettingSpecifier<?>) s)
				.toList();
		and.then(keyed)
			.as("Reading and output property settings in order")
			.extracting(KeyedSettingSpecifier::getKey)
			.containsSubsequence("ghiPropertyName", "poaPropertyName", "poaSensorTilt",
					"poaSensorAzimuth", "poaBackPropertyName", "tempAirPropertyName",
					"windSpeedPropertyName", "tempModulePropertyName", "powerPropertyName", "lat",
					"pdc0", "gammaPdc", "rackingName", "installDate", "degradationRate", "acRating",
					"inverterEfficiency", "inverterEfficiencyCurveValue", "lossPercent",
					"lossLowLightPercent", "lossWiringPercent", "serverUrl", "command",
					"commandTimeoutSeconds", "powerResultKey")
			;
		and.then(keyed)
			.as("Setting defaults")
			.filteredOn(s -> List.of("ghiPropertyName", "tempAirPropertyName",
					"windSpeedPropertyName", "powerPropertyName", "powerResultKey", "rackingName",
					"command").contains(s.getKey()))
			.extracting(KeyedSettingSpecifier::getKey, KeyedSettingSpecifier::getDefaultValue)
			.containsExactly(
					tuple("ghiPropertyName", "irradiance"),
					tuple("tempAirPropertyName", "temp"),
					tuple("windSpeedPropertyName", "wspeed"),
					tuple("powerPropertyName", "watts_expected"),
					tuple("rackingName", "open_rack_glass_polymer"),
					tuple("command", DEFAULT_COMMAND),
					tuple("powerResultKey", "p_ac"))
			;
		and.then(keyed)
			.as("Racking menu has each racking type, with its title")
			.filteredOn(MultiValueSettingSpecifier.class::isInstance)
			.filteredOn(s -> "rackingName".equals(s.getKey()))
			.singleElement()
			.extracting(s -> ((MultiValueSettingSpecifier) s).getValueTitles())
			.isEqualTo(Map.of(
					"open_rack_glass_polymer", "Open rack, glass-polymer modules",
					"open_rack_glass_glass", "Open rack, glass-glass modules",
					"close_mount_glass_glass", "Close roof mount, glass-glass modules",
					"insulated_back_glass_polymer", "Insulated back, glass-polymer modules"))
			;
		and.then(keyed)
			.as("Every setting has a title")
			.allSatisfy(s -> and.then(messageSource.getMessage(s.getKey() + ".key", null, null,
					Locale.ENGLISH)).as("Title of %s", s.getKey()).isNotBlank())
			;
		and.then(messageSource.getMessage("gammaPdc.key", null, Locale.ENGLISH))
			.as("Temperature coefficient title gives its unit")
			.isEqualTo("Temperature Coefficient (1/\u00B0C)")
			;
		// @formatter:on
	}

	@Test
	public void settings_noMessageSource() {
		// WHEN
		final List<SettingSpecifier> settings = service.getSettingSpecifiers();

		// THEN
		// @formatter:off
		and.then(settings)
			.as("Racking menu has each racking type, titled with its name")
			.filteredOn(MultiValueSettingSpecifier.class::isInstance)
			.map(MultiValueSettingSpecifier.class::cast)
			.filteredOn(s -> "rackingName".equals(s.getKey()))
			.singleElement()
			.extracting(MultiValueSettingSpecifier::getValueTitles)
			.isEqualTo(Map.of(
					"open_rack_glass_polymer", "OpenRackGlassPolymer",
					"open_rack_glass_glass", "OpenRackGlassGlass",
					"close_mount_glass_glass", "CloseMountGlassGlass",
					"insulated_back_glass_polymer", "InsulatedBackGlassPolymer"))
			;
		// @formatter:on
	}

}
