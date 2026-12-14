/* ==================================================================
 * PvlibPoaDatumFilterService.java - 16/11/2024 1:03:03 pm
 *
 * Copyright 2024 SolarNetwork.net Dev Team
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
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.fasterxml.jackson.databind.ObjectMapper;
import net.solarnetwork.domain.datum.DatumSamples;
import net.solarnetwork.domain.datum.DatumSamplesOperations;
import net.solarnetwork.node.service.DatumDataSource;
import net.solarnetwork.node.service.DatumMetadataService;
import net.solarnetwork.node.service.MetadataService;
import net.solarnetwork.service.OptionalService;
import net.solarnetwork.service.OptionalService.OptionalFilterableService;
import net.solarnetwork.settings.SettingSpecifier;
import net.solarnetwork.settings.support.BasicTextFieldSettingSpecifier;
import net.solarnetwork.util.CollectionUtils;

/**
 * {@link DatumDataSource} for POA data derived from GHI data.
 *
 * <p>
 * This filter performs the GHI to POA irradiance calculation with the pvlib
 * server's {@code /ghi-to-poa} calculation, or with an external OS command when
 * no server URL is configured. The calculation is expected to return a JSON
 * object with a {@link #getPoaResultKey()} property with the result. It will be
 * provided the options as defined in the {@link CommandOptions} enumeration.
 * </p>
 *
 * @author matt
 * @author elijah
 * @version 1.7
 */
public class PvlibPoaDatumFilterService extends BasePvlibDatumFilterService {

	/** The {@code ghiPropertyName} property default value. */
	public static final String DEFAULT_GHI_PROPERTY_NAME = "irradiance";

	/** The {@code poaPropertyName} property default value. */
	public static final String DEFAULT_POA_PROPERTY_NAME = "irradiance_poa";

	/** The {@code command} property default value. */
	public static final String DEFAULT_COMMAND = solarNodeHome() + "/bin/ghi-to-poa";

	/** The {@code poaResultKey} property default value. */
	public static final String DEFAULT_POA_RESULT_KEY = "poa_global";

	/** The options of the GHI to POA irradiance calculation. */
	private static final Set<CommandOptions> OPTIONS = EnumSet.of(CommandOptions.Latitude,
			CommandOptions.Lonitude, CommandOptions.Altitude, CommandOptions.TimeZone,
			CommandOptions.Tilt, CommandOptions.Azimuth, CommandOptions.MinCosZenith,
			CommandOptions.MaxZenith, CommandOptions.Date, CommandOptions.Ghi,
			CommandOptions.TranspositionModel, CommandOptions.Tracking, CommandOptions.AxisTilt,
			CommandOptions.AxisAzimuth, CommandOptions.MaxAngle, CommandOptions.Backtrack,
			CommandOptions.Gcr, CommandOptions.Bifacial, CommandOptions.Bifaciality,
			CommandOptions.Albedo, CommandOptions.RowHeight, CommandOptions.RowPitch,
			CommandOptions.ShadeFactor, CommandOptions.TransmissionFactor);

	private String ghiPropertyName = DEFAULT_GHI_PROPERTY_NAME;
	private String poaPropertyName = DEFAULT_POA_PROPERTY_NAME;
	private String poaResultKey = DEFAULT_POA_RESULT_KEY;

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
	public PvlibPoaDatumFilterService(ObjectMapper objectMapper,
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
	 * @since 1.5
	 */
	public PvlibPoaDatumFilterService(InstantSource clock, ObjectMapper objectMapper,
			OptionalService<DatumMetadataService> datumMetadataService,
			OptionalFilterableService<MetadataService> characteristicsMetadataService) {
		super(clock, objectMapper, datumMetadataService, characteristicsMetadataService,
				"GHI -> POA irradiance", DEFAULT_COMMAND, "/ghi-to-poa", OPTIONS);
	}

	@Override
	protected boolean hasReadings(DatumSamplesOperations samples) {
		return samples.hasSampleValue(ghiPropertyName);
	}

	@Override
	protected void putReadingOptions(Map<String, String> options, DatumSamplesOperations samples) {
		final Object ghiVal = samples.findSampleValue(ghiPropertyName);
		if ( ghiVal instanceof BigDecimal d ) {
			options.put(CommandOptions.Ghi.getOption(), d.toPlainString());
		} else if ( ghiVal != null ) {
			options.put(CommandOptions.Ghi.getOption(), ghiVal.toString());
		}
	}

	@Override
	protected void putResultProperties(DatumSamples samples, Map<String, ?> result) {
		// if poaResultKey defined, extract that
		final String poaKey = nonEmptyString(poaResultKey);
		if ( poaKey != null ) {
			BigDecimal poa = CollectionUtils.getMapBigDecimal(poaKey, result);
			if ( poa != null ) {
				samples.putInstantaneousSampleValue(poaPropertyName, poa);
			}
		}
	}

	@Override
	public String getSettingUid() {
		return "net.solarnetwork.node.datum.filter.pvlib.poa";
	}

	@Override
	public String getDisplayName() {
		return "pvlib POA datum filter";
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
		results.add(new BasicTextFieldSettingSpecifier("poaPropertyName", DEFAULT_POA_PROPERTY_NAME));

		populateArraySettings(results);
		populateCalculationSettings(results);
		results.add(new BasicTextFieldSettingSpecifier("poaResultKey", DEFAULT_POA_RESULT_KEY));
		populateExpressionSettings(results, template);

		return results;
	}

	/**
	 * Get the input GHI datum stream property name to read.
	 *
	 * @return the property name
	 */
	public final String getGhiPropertyName() {
		return ghiPropertyName;
	}

	/**
	 * Set the input GHI datum stream property name to read.
	 *
	 * @param ghiPropertyName
	 *        the property name to set
	 */
	public final void setGhiPropertyName(String ghiPropertyName) {
		this.ghiPropertyName = ghiPropertyName;
	}

	/**
	 * Get the output POA irradiance datum stream property to generate.
	 *
	 * @return the property name
	 */
	public final String getPoaPropertyName() {
		return poaPropertyName;
	}

	/**
	 * Set the output POA irradiance datum stream property to generate.
	 *
	 * @param poaPropertyName
	 *        the property name to set
	 */
	public final void setPoaPropertyName(String poaPropertyName) {
		this.poaPropertyName = poaPropertyName;
	}

	/**
	 * Get the POA irradiance result key.
	 *
	 * @return the key
	 */
	public final String getPoaResultKey() {
		return poaResultKey;
	}

	/**
	 * Set the POA irradiance result key.
	 *
	 * @param poaResultKey
	 *        the key to set
	 */
	public final void setPoaResultKey(String poaResultKey) {
		this.poaResultKey = poaResultKey;
	}

}
