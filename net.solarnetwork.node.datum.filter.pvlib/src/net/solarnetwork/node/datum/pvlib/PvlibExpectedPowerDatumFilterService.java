/* ==================================================================
 * PvlibExpectedPowerDatumFilterService.java - 1/12/2026 1:35:45 pm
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

package net.solarnetwork.node.datum.pvlib;

import static net.solarnetwork.node.Constants.solarNodeHome;
import static net.solarnetwork.util.StringUtils.nonEmptyString;
import java.math.BigDecimal;
import java.time.InstantSource;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.context.MessageSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import net.solarnetwork.domain.datum.Datum;
import net.solarnetwork.domain.datum.DatumSamples;
import net.solarnetwork.domain.datum.DatumSamplesOperations;
import net.solarnetwork.node.service.DatumMetadataService;
import net.solarnetwork.node.service.MetadataService;
import net.solarnetwork.service.OptionalService;
import net.solarnetwork.service.OptionalService.OptionalFilterableService;
import net.solarnetwork.settings.SettingSpecifier;
import net.solarnetwork.settings.support.BasicMultiValueSettingSpecifier;
import net.solarnetwork.settings.support.BasicTextFieldSettingSpecifier;
import net.solarnetwork.util.CollectionUtils;
import net.solarnetwork.util.NumberUtils;

/**
 * Datum filter that calculates the expected power of a PV array from an
 * irradiance reading.
 *
 * <p>
 * This filter applies to a datum with a GHI or POA irradiance reading. It
 * calculates with the pvlib server's {@code /pv-expected-power} calculation, or
 * with an external OS command when no server URL is configured, and adds the
 * {@link #getPowerResultKey()} result to the datum as the
 * {@link #getPowerPropertyName()} property. It also uses the rear POA
 * irradiance, air temperature, wind speed and module temperature readings the
 * datum has. The array's DC rating is required, from {@link #getPdc0()} or
 * metadata.
 * </p>
 *
 * @author matt
 * @version 1.0
 * @since 2.5
 */
public class PvlibExpectedPowerDatumFilterService extends BasePvlibDatumFilterService {

	/** The {@code ghiPropertyName} property default value. */
	public static final String DEFAULT_GHI_PROPERTY_NAME = "irradiance";

	/** The {@code tempAirPropertyName} property default value. */
	public static final String DEFAULT_TEMP_AIR_PROPERTY_NAME = "temp";

	/** The {@code windSpeedPropertyName} property default value. */
	public static final String DEFAULT_WIND_SPEED_PROPERTY_NAME = "wspeed";

	/** The {@code racking} property default value. */
	public static final Racking DEFAULT_RACKING = Racking.OpenRackGlassPolymer;

	/** The {@code powerPropertyName} property default value. */
	public static final String DEFAULT_POWER_PROPERTY_NAME = "watts_expected";

	/** The {@code powerResultKey} property default value. */
	public static final String DEFAULT_POWER_RESULT_KEY = "p_ac";

	/** The {@code command} property default value. */
	public static final String DEFAULT_COMMAND = solarNodeHome() + "/bin/pv-expected-power";

	private @Nullable String ghiPropertyName = DEFAULT_GHI_PROPERTY_NAME;
	private @Nullable String poaPropertyName;
	private @Nullable BigDecimal poaSensorTilt;
	private @Nullable BigDecimal poaSensorAzimuth;
	private @Nullable String poaBackPropertyName;
	private @Nullable String tempAirPropertyName = DEFAULT_TEMP_AIR_PROPERTY_NAME;
	private @Nullable String windSpeedPropertyName = DEFAULT_WIND_SPEED_PROPERTY_NAME;
	private @Nullable String tempModulePropertyName;
	private @Nullable BigDecimal pdc0;
	private @Nullable BigDecimal gammaPdc;
	private Racking racking = DEFAULT_RACKING;
	private @Nullable String installDate;
	private @Nullable BigDecimal degradationRate;
	private @Nullable BigDecimal acRating;
	private @Nullable BigDecimal inverterEfficiency;
	private @Nullable InverterEfficiencyCurve inverterEfficiencyCurve;
	private @Nullable BigDecimal lossPercent;
	private @Nullable BigDecimal lossLowLightPercent;
	private @Nullable BigDecimal lossWiringPercent;
	private String powerPropertyName = DEFAULT_POWER_PROPERTY_NAME;
	private String powerResultKey = DEFAULT_POWER_RESULT_KEY;

	/**
	 * Constructor.
	 *
	 * @param objectMapper
	 *        the object mapper to use
	 * @param datumMetadataService
	 *        the datum metadata service to use
	 * @param characteristicsMetadataService
	 *        the metadata service to use
	 * @throws IllegalArgumentException
	 *         if any argument is {@code null}
	 */
	public PvlibExpectedPowerDatumFilterService(ObjectMapper objectMapper,
			OptionalService<DatumMetadataService> datumMetadataService,
			OptionalFilterableService<MetadataService> characteristicsMetadataService) {
		this(InstantSource.system(), objectMapper, datumMetadataService, characteristicsMetadataService);
	}

	/**
	 * Constructor.
	 *
	 * @param clock
	 *        the clock to use
	 * @param objectMapper
	 *        the object mapper to use
	 * @param datumMetadataService
	 *        the datum metadata service to use
	 * @param characteristicsMetadataService
	 *        the metadata service to use
	 * @throws IllegalArgumentException
	 *         if any argument is {@code null}
	 */
	public PvlibExpectedPowerDatumFilterService(InstantSource clock, ObjectMapper objectMapper,
			OptionalService<DatumMetadataService> datumMetadataService,
			OptionalFilterableService<MetadataService> characteristicsMetadataService) {
		// the expected power calculation accepts all the options
		super(clock, objectMapper, datumMetadataService, characteristicsMetadataService,
				"PV expected power", DEFAULT_COMMAND, "/pv-expected-power",
				EnumSet.allOf(CommandOptions.class));
	}

	@Override
	protected boolean hasReadings(DatumSamplesOperations samples) {
		return (reading(samples, ghiPropertyName) != null || reading(samples, poaPropertyName) != null);
	}

	@Override
	protected void putReadingOptions(Map<String, String> options, DatumSamplesOperations samples) {
		putReadingOption(options, CommandOptions.Ghi, samples, ghiPropertyName);
		putReadingOption(options, CommandOptions.Poa, samples, poaPropertyName);
		putReadingOption(options, CommandOptions.PoaBack, samples, poaBackPropertyName);
		putReadingOption(options, CommandOptions.TempAir, samples, tempAirPropertyName);
		putReadingOption(options, CommandOptions.WindSpeed, samples, windSpeedPropertyName);
		putReadingOption(options, CommandOptions.TempModule, samples, tempModulePropertyName);
	}

	private static void putReadingOption(Map<String, String> options, CommandOptions opt,
			DatumSamplesOperations samples, @Nullable String propertyName) {
		final BigDecimal val = reading(samples, propertyName);
		if ( val != null ) {
			options.put(opt.getOption(), val.toPlainString());
		}
	}

	/**
	 * Get a reading from a datum.
	 *
	 * @param samples
	 *        the datum samples
	 * @param propertyName
	 *        the name of the reading's property
	 * @return the reading, or {@code null} if the property name is empty or the
	 *         datum has no finite number for it
	 */
	private static @Nullable BigDecimal reading(DatumSamplesOperations samples,
			@Nullable String propertyName) {
		final String name = nonEmptyString(propertyName);
		if ( name == null ) {
			return null;
		}
		final Object val = samples.findSampleValue(name);
		if ( val instanceof Number n ) {
			if ( (n instanceof Double || n instanceof Float) && !Double.isFinite(n.doubleValue()) ) {
				return null;
			}
			return NumberUtils.bigDecimalForNumber(n);
		} else if ( val != null ) {
			try {
				return new BigDecimal(val.toString().trim());
			} catch ( NumberFormatException e ) {
				// not a number
			}
		}
		return null;
	}

	@Override
	protected void putSettingOptions(Map<String, String> options) {
		putCommandArgument(options, CommandOptions.PoaSensorTilt, poaSensorTilt);
		putCommandArgument(options, CommandOptions.PoaSensorAzimuth, poaSensorAzimuth);
		putCommandArgument(options, CommandOptions.Pdc0, pdc0);
		putCommandArgument(options, CommandOptions.GammaPdc, gammaPdc);
		putCommandArgument(options, CommandOptions.Racking, racking.getKey());
		putCommandArgument(options, CommandOptions.InstallDate, nonEmptyString(installDate));
		putCommandArgument(options, CommandOptions.DegradationRate, degradationRate);
		putCommandArgument(options, CommandOptions.AcRating, acRating);
		putCommandArgument(options, CommandOptions.InverterEfficiency, inverterEfficiency);
		putCommandArgument(options, CommandOptions.InverterEfficiencyCurve, inverterEfficiencyCurve);
		putCommandArgument(options, CommandOptions.LossPercent, lossPercent);
		putCommandArgument(options, CommandOptions.LossLowLightPercent, lossLowLightPercent);
		putCommandArgument(options, CommandOptions.LossWiringPercent, lossWiringPercent);
	}

	/**
	 * {@inheritDoc}
	 *
	 * <p>
	 * The options must include the DC rating, from {@link #getPdc0()} or
	 * metadata. An inverter efficiency curve, from
	 * {@link #getInverterEfficiencyCurve()} or metadata, replaces any inverter
	 * efficiency, from either.
	 * </p>
	 *
	 * @return the options, or {@code null} if no latitude and longitude, or no
	 *         DC rating, are available
	 */
	@Override
	protected @Nullable Map<String, String> calculationOptions(Datum datum) {
		final Map<String, String> options = super.calculationOptions(datum);
		if ( options == null ) {
			return null;
		}
		if ( !options.containsKey(CommandOptions.Pdc0.getOption()) ) {
			log.warn(
					"No DC rating available to perform PV expected power calculation; discovered options are: {}",
					options);
			return null;
		}
		if ( options.containsKey(CommandOptions.InverterEfficiencyCurve.getOption()) ) {
			options.remove(CommandOptions.InverterEfficiency.getOption());
		}
		return options;
	}

	@Override
	protected void putResultProperties(DatumSamples samples, Map<String, ?> result) {
		final String propName = nonEmptyString(powerPropertyName);
		final String key = nonEmptyString(powerResultKey);
		if ( propName == null || key == null ) {
			return;
		}
		final BigDecimal power = CollectionUtils.getMapBigDecimal(key, result);
		if ( power != null ) {
			samples.putInstantaneousSampleValue(propName, power);
		}
	}

	@Override
	public String getSettingUid() {
		return "net.solarnetwork.node.datum.filter.pvlib.expow";
	}

	@Override
	public String getDisplayName() {
		return "pvlib expected power datum filter";
	}

	@Override
	public List<SettingSpecifier> getSettingSpecifiers() {
		return settingSpecifiers(false);
	}

	@Override
	public List<SettingSpecifier> templateSettingSpecifiers() {
		return settingSpecifiers(true);
	}

	private List<SettingSpecifier> settingSpecifiers(final boolean template) {
		List<SettingSpecifier> results = baseIdentifiableSettings("");
		populateStatusSettings(results);
		populateBaseSampleTransformSupportSettings(results);
		populateParameterSourceSettings(results);

		results.add(new BasicTextFieldSettingSpecifier("ghiPropertyName", DEFAULT_GHI_PROPERTY_NAME));
		results.add(new BasicTextFieldSettingSpecifier("poaPropertyName", null));
		results.add(new BasicTextFieldSettingSpecifier("poaSensorTilt", null));
		results.add(new BasicTextFieldSettingSpecifier("poaSensorAzimuth", null));
		results.add(new BasicTextFieldSettingSpecifier("poaBackPropertyName", null));
		results.add(new BasicTextFieldSettingSpecifier("tempAirPropertyName",
				DEFAULT_TEMP_AIR_PROPERTY_NAME));
		results.add(new BasicTextFieldSettingSpecifier("windSpeedPropertyName",
				DEFAULT_WIND_SPEED_PROPERTY_NAME));
		results.add(new BasicTextFieldSettingSpecifier("tempModulePropertyName", null));
		results.add(
				new BasicTextFieldSettingSpecifier("powerPropertyName", DEFAULT_POWER_PROPERTY_NAME));

		populateArraySettings(results);

		results.add(new BasicTextFieldSettingSpecifier("pdc0", null));
		results.add(new BasicTextFieldSettingSpecifier("gammaPdc", null));

		// drop-down menu for rackingName
		final MessageSource messageSource = getMessageSource();
		BasicMultiValueSettingSpecifier rackingSpec = new BasicMultiValueSettingSpecifier("rackingName",
				DEFAULT_RACKING.getKey());
		Map<String, String> rackingTitles = new LinkedHashMap<>(4);
		for ( Racking e : Racking.values() ) {
			String title = e.name();
			if ( messageSource != null ) {
				title = messageSource.getMessage("racking." + e.getKey(), null, e.name(),
						Locale.getDefault());
			}
			rackingTitles.put(e.getKey(), title);
		}
		rackingSpec.setValueTitles(rackingTitles);
		results.add(rackingSpec);

		results.add(new BasicTextFieldSettingSpecifier("installDate", null));
		results.add(new BasicTextFieldSettingSpecifier("degradationRate", null));
		results.add(new BasicTextFieldSettingSpecifier("acRating", null));
		results.add(new BasicTextFieldSettingSpecifier("inverterEfficiency", null));
		results.add(new BasicTextFieldSettingSpecifier("inverterEfficiencyCurveValue", null));
		results.add(new BasicTextFieldSettingSpecifier("lossPercent", null));
		results.add(new BasicTextFieldSettingSpecifier("lossLowLightPercent", null));
		results.add(new BasicTextFieldSettingSpecifier("lossWiringPercent", null));

		populateCalculationSettings(results);
		results.add(new BasicTextFieldSettingSpecifier("powerResultKey", DEFAULT_POWER_RESULT_KEY));
		populateExpressionSettings(results, template);

		return results;
	}

	/**
	 * Get the input GHI datum stream property name to read.
	 *
	 * @return the property name
	 */
	public final @Nullable String getGhiPropertyName() {
		return ghiPropertyName;
	}

	/**
	 * Set the input GHI datum stream property name to read.
	 *
	 * @param ghiPropertyName
	 *        the property name to set, or {@code null} to use only the POA
	 *        reading
	 */
	public final void setGhiPropertyName(@Nullable String ghiPropertyName) {
		this.ghiPropertyName = ghiPropertyName;
	}

	/**
	 * Get the input POA irradiance datum stream property name to read.
	 *
	 * @return the property name
	 */
	public final @Nullable String getPoaPropertyName() {
		return poaPropertyName;
	}

	/**
	 * Set the input POA irradiance datum stream property name to read.
	 *
	 * <p>
	 * The POA reading is used for the front side of the array when its sensor
	 * is in the array plane. A sensor at another orientation, set by
	 * {@link #setPoaSensorTilt(BigDecimal)} or
	 * {@link #setPoaSensorAzimuth(BigDecimal)}, is used only when the datum has
	 * no GHI reading.
	 * </p>
	 *
	 * @param poaPropertyName
	 *        the property name to set, or {@code null} to use only the GHI
	 *        reading
	 */
	public final void setPoaPropertyName(@Nullable String poaPropertyName) {
		this.poaPropertyName = poaPropertyName;
	}

	/**
	 * Get the POA irradiance sensor tilt.
	 *
	 * @return the tilt, in degrees from horizontal, from {@code -90} to
	 *         {@code 90}, or {@code null} for a sensor in the array plane
	 */
	public final @Nullable BigDecimal getPoaSensorTilt() {
		return poaSensorTilt;
	}

	/**
	 * Set the POA irradiance sensor tilt.
	 *
	 * @param poaSensorTilt
	 *        the tilt to set, in degrees from horizontal, from {@code -90} to
	 *        {@code 90}, for a sensor that is not in the array plane, or
	 *        {@code null} for a sensor in the array plane
	 */
	public final void setPoaSensorTilt(@Nullable BigDecimal poaSensorTilt) {
		this.poaSensorTilt = poaSensorTilt;
	}

	/**
	 * Get the POA irradiance sensor azimuth.
	 *
	 * @return the angle, in degrees clockwise from north, or {@code null} for a
	 *         sensor in the array plane
	 */
	public final @Nullable BigDecimal getPoaSensorAzimuth() {
		return poaSensorAzimuth;
	}

	/**
	 * Set the POA irradiance sensor azimuth.
	 *
	 * @param poaSensorAzimuth
	 *        the angle to set, in degrees clockwise from north, for a sensor
	 *        that is not in the array plane, or {@code null} for a sensor in
	 *        the array plane
	 */
	public final void setPoaSensorAzimuth(@Nullable BigDecimal poaSensorAzimuth) {
		this.poaSensorAzimuth = poaSensorAzimuth;
	}

	/**
	 * Get the input rear POA irradiance datum stream property name to read.
	 *
	 * @return the property name
	 */
	public final @Nullable String getPoaBackPropertyName() {
		return poaBackPropertyName;
	}

	/**
	 * Set the input rear POA irradiance datum stream property name to read.
	 *
	 * <p>
	 * The reading is used for a bifacial array, in place of the modelled rear
	 * irradiance.
	 * </p>
	 *
	 * @param poaBackPropertyName
	 *        the property name to set, or {@code null} to model the rear
	 *        irradiance
	 */
	public final void setPoaBackPropertyName(@Nullable String poaBackPropertyName) {
		this.poaBackPropertyName = poaBackPropertyName;
	}

	/**
	 * Get the input air temperature datum stream property name to read.
	 *
	 * @return the property name
	 */
	public final @Nullable String getTempAirPropertyName() {
		return tempAirPropertyName;
	}

	/**
	 * Set the input air temperature datum stream property name to read.
	 *
	 * @param tempAirPropertyName
	 *        the property name to set, or {@code null} for the command default
	 */
	public final void setTempAirPropertyName(@Nullable String tempAirPropertyName) {
		this.tempAirPropertyName = tempAirPropertyName;
	}

	/**
	 * Get the input wind speed datum stream property name to read.
	 *
	 * @return the property name
	 */
	public final @Nullable String getWindSpeedPropertyName() {
		return windSpeedPropertyName;
	}

	/**
	 * Set the input wind speed datum stream property name to read.
	 *
	 * @param windSpeedPropertyName
	 *        the property name to set, or {@code null} for the command default
	 */
	public final void setWindSpeedPropertyName(@Nullable String windSpeedPropertyName) {
		this.windSpeedPropertyName = windSpeedPropertyName;
	}

	/**
	 * Get the input module temperature datum stream property name to read.
	 *
	 * @return the property name
	 */
	public final @Nullable String getTempModulePropertyName() {
		return tempModulePropertyName;
	}

	/**
	 * Set the input module temperature datum stream property name to read.
	 *
	 * <p>
	 * When the datum has a module temperature reading, the cell temperature is
	 * calculated from it, and the air temperature and wind speed are not used.
	 * </p>
	 *
	 * @param tempModulePropertyName
	 *        the property name to set, or {@code null} to calculate the cell
	 *        temperature from the air temperature and wind speed
	 */
	public final void setTempModulePropertyName(@Nullable String tempModulePropertyName) {
		this.tempModulePropertyName = tempModulePropertyName;
	}

	/**
	 * Get the PV array DC rating.
	 *
	 * @return the DC nameplate rating, in watts
	 */
	public final @Nullable BigDecimal getPdc0() {
		return pdc0;
	}

	/**
	 * Set the PV array DC rating.
	 *
	 * @param pdc0
	 *        the DC nameplate rating to set, in watts, or {@code null} to use
	 *        only metadata
	 */
	public final void setPdc0(@Nullable BigDecimal pdc0) {
		this.pdc0 = pdc0;
	}

	/**
	 * Get the power temperature coefficient.
	 *
	 * @return the coefficient, as a fraction per degree Celsius, from
	 *         {@code -0.02} to {@code 0}, or {@code null} for the command
	 *         default
	 */
	public final @Nullable BigDecimal getGammaPdc() {
		return gammaPdc;
	}

	/**
	 * Set the power temperature coefficient.
	 *
	 * @param gammaPdc
	 *        the coefficient to set, as a fraction per degree Celsius, from
	 *        {@code -0.02} to {@code 0}, for example {@code -0.0035} for -0.35%
	 *        per degree, or {@code null} for the command default
	 */
	public final void setGammaPdc(@Nullable BigDecimal gammaPdc) {
		this.gammaPdc = gammaPdc;
	}

	/**
	 * Get the racking type.
	 *
	 * @return the racking type, never {@code null}
	 */
	public final Racking getRacking() {
		return racking;
	}

	/**
	 * Set the racking type.
	 *
	 * @param racking
	 *        the racking type to set; if {@code null} then
	 *        {@link #DEFAULT_RACKING} will be set
	 */
	public final void setRacking(@Nullable Racking racking) {
		this.racking = (racking != null ? racking : DEFAULT_RACKING);
	}

	/**
	 * Get the racking type as a key name.
	 *
	 * @return the racking type, never {@code null}
	 */
	public final String getRackingName() {
		return getRacking().getKey();
	}

	/**
	 * Set the racking type as a key name.
	 *
	 * @param racking
	 *        the racking type to set; if {@code null} or not valid then
	 *        {@link #DEFAULT_RACKING} will be set
	 */
	public final void setRackingName(@Nullable String racking) {
		Racking r = null;
		try {
			r = Racking.forKey(racking);
		} catch ( IllegalArgumentException e ) {
			// ignore, use default
		}
		setRacking(r);
	}

	/**
	 * Get the PV array install date.
	 *
	 * @return the date, like {@code YYYY-MM-DD}
	 */
	public final @Nullable String getInstallDate() {
		return installDate;
	}

	/**
	 * Set the PV array install date.
	 *
	 * @param installDate
	 *        the date to set, like {@code YYYY-MM-DD}, to derate the DC rating
	 *        for age, or {@code null} for no derating
	 */
	public final void setInstallDate(@Nullable String installDate) {
		this.installDate = installDate;
	}

	/**
	 * Get the DC rating annual degradation rate.
	 *
	 * @return the rate, as a fraction from {@code 0} to {@code 0.1}, or
	 *         {@code null} for the command default
	 */
	public final @Nullable BigDecimal getDegradationRate() {
		return degradationRate;
	}

	/**
	 * Set the DC rating annual degradation rate.
	 *
	 * @param degradationRate
	 *        the rate to set, as a fraction from {@code 0} to {@code 0.1}, used
	 *        with the install date, or {@code null} for the command default
	 */
	public final void setDegradationRate(@Nullable BigDecimal degradationRate) {
		this.degradationRate = degradationRate;
	}

	/**
	 * Get the inverter AC rating.
	 *
	 * @return the rating, in watts, or {@code null} for the command default
	 */
	public final @Nullable BigDecimal getAcRating() {
		return acRating;
	}

	/**
	 * Set the inverter AC rating.
	 *
	 * @param acRating
	 *        the rating to set, in watts, where the output clips, or
	 *        {@code null} for the command default, the DC rating times the
	 *        inverter efficiency
	 */
	public final void setAcRating(@Nullable BigDecimal acRating) {
		this.acRating = acRating;
	}

	/**
	 * Get the nominal inverter efficiency.
	 *
	 * @return the efficiency, from {@code 0} (exclusive) to {@code 1}, or
	 *         {@code null} for the command default
	 */
	public final @Nullable BigDecimal getInverterEfficiency() {
		return inverterEfficiency;
	}

	/**
	 * Set the nominal inverter efficiency.
	 *
	 * @param inverterEfficiency
	 *        the efficiency to set, from {@code 0} (exclusive) to {@code 1}, or
	 *        {@code null} for the command default
	 */
	public final void setInverterEfficiency(@Nullable BigDecimal inverterEfficiency) {
		this.inverterEfficiency = inverterEfficiency;
	}

	/**
	 * Get the inverter efficiency curve.
	 *
	 * @return the curve, used in place of the inverter efficiency, or
	 *         {@code null} for none
	 */
	public final @Nullable InverterEfficiencyCurve getInverterEfficiencyCurve() {
		return inverterEfficiencyCurve;
	}

	/**
	 * Set the inverter efficiency curve.
	 *
	 * @param inverterEfficiencyCurve
	 *        the curve to set, used in place of the inverter efficiency, or
	 *        {@code null} for none
	 */
	public final void setInverterEfficiencyCurve(
			@Nullable InverterEfficiencyCurve inverterEfficiencyCurve) {
		this.inverterEfficiencyCurve = inverterEfficiencyCurve;
	}

	/**
	 * Get the inverter efficiency curve, as text.
	 *
	 * @return the curve, in the text form of {@link InverterEfficiencyCurve},
	 *         or {@code null} for none
	 */
	public final @Nullable String getInverterEfficiencyCurveValue() {
		return (inverterEfficiencyCurve != null ? inverterEfficiencyCurve.toString() : null);
	}

	/**
	 * Set the inverter efficiency curve, as text.
	 *
	 * <p>
	 * An invalid curve is logged and treated as none.
	 * </p>
	 *
	 * @param value
	 *        the curve to set, in the text form of
	 *        {@link InverterEfficiencyCurve}, or {@code null} or blank for none
	 * @see InverterEfficiencyCurve#parse(String)
	 */
	public final void setInverterEfficiencyCurveValue(@Nullable String value) {
		InverterEfficiencyCurve curve = null;
		if ( value != null && !value.isBlank() ) {
			try {
				curve = InverterEfficiencyCurve.parse(value);
			} catch ( IllegalArgumentException e ) {
				log.warn("Ignoring invalid inverter efficiency curve [{}]: {}", value, e.getMessage());
			}
		}
		setInverterEfficiencyCurve(curve);
	}

	/**
	 * Get the total DC losses.
	 *
	 * @return the losses, in percent, from {@code 0} to {@code 100}, or
	 *         {@code null} for the command default
	 */
	public final @Nullable BigDecimal getLossPercent() {
		return lossPercent;
	}

	/**
	 * Set the total DC losses.
	 *
	 * @param lossPercent
	 *        the losses to set, in percent, from {@code 0} to {@code 100}, or
	 *        {@code null} for the command default
	 */
	public final void setLossPercent(@Nullable BigDecimal lossPercent) {
		this.lossPercent = lossPercent;
	}

	/**
	 * Get the low-light loss.
	 *
	 * @return how much lower the module efficiency is at 200 W/m<sup>2</sup>
	 *         than at 1000 W/m<sup>2</sup>, in percent, from {@code 0} to
	 *         {@code 20}, or {@code null} for the same efficiency at any
	 *         irradiance
	 */
	public final @Nullable BigDecimal getLossLowLightPercent() {
		return lossLowLightPercent;
	}

	/**
	 * Set the low-light loss.
	 *
	 * @param lossLowLightPercent
	 *        how much lower the module efficiency is at 200 W/m<sup>2</sup>
	 *        than at 1000 W/m<sup>2</sup>, in percent, from {@code 0} to
	 *        {@code 20}, or {@code null} for the same efficiency at any
	 *        irradiance
	 */
	public final void setLossLowLightPercent(@Nullable BigDecimal lossLowLightPercent) {
		this.lossLowLightPercent = lossLowLightPercent;
	}

	/**
	 * Get the DC wiring loss.
	 *
	 * @return the loss at the DC rating, in percent, from {@code 0} to
	 *         {@code 20}, or {@code null} for none apart from the total DC
	 *         losses
	 */
	public final @Nullable BigDecimal getLossWiringPercent() {
		return lossWiringPercent;
	}

	/**
	 * Set the DC wiring loss.
	 *
	 * <p>
	 * As a resistive loss, it falls in proportion to the power below the DC
	 * rating.
	 * </p>
	 *
	 * @param lossWiringPercent
	 *        the loss to set at the DC rating, in percent, from {@code 0} to
	 *        {@code 20}, or {@code null} for none apart from the total DC
	 *        losses
	 */
	public final void setLossWiringPercent(@Nullable BigDecimal lossWiringPercent) {
		this.lossWiringPercent = lossWiringPercent;
	}

	/**
	 * Get the output expected power datum stream property to generate.
	 *
	 * @return the property name
	 */
	public final String getPowerPropertyName() {
		return powerPropertyName;
	}

	/**
	 * Set the output expected power datum stream property to generate.
	 *
	 * @param powerPropertyName
	 *        the property name to set
	 */
	public final void setPowerPropertyName(String powerPropertyName) {
		this.powerPropertyName = powerPropertyName;
	}

	/**
	 * Get the expected power result key.
	 *
	 * @return the key
	 */
	public final String getPowerResultKey() {
		return powerResultKey;
	}

	/**
	 * Set the expected power result key.
	 *
	 * @param powerResultKey
	 *        the key to set, such as {@code p_ac} for the expected AC power or
	 *        {@code p_dc} for the expected DC power
	 */
	public final void setPowerResultKey(String powerResultKey) {
		this.powerResultKey = powerResultKey;
	}

}
