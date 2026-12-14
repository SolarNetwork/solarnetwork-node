/* ==================================================================
 * BasePvlibDatumFilterService.java - 1/12/2026 3:12:41 pm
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

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Arrays.asList;
import static java.util.Collections.emptyList;
import static java.util.Collections.singletonList;
import static java.util.Collections.unmodifiableSet;
import static java.util.Objects.requireNonNullElseGet;
import static net.solarnetwork.codec.JsonUtils.STRING_MAP_TYPE;
import static net.solarnetwork.service.OptionalService.service;
import static net.solarnetwork.service.OptionalServiceCollection.services;
import static net.solarnetwork.util.ObjectUtils.requireNonNullArgument;
import static net.solarnetwork.util.StringUtils.nonEmptyString;
import static org.springframework.util.FileCopyUtils.copyToString;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import java.time.Instant;
import java.time.InstantSource;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;
import org.springframework.context.MessageSource;
import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.ObjectMapper;
import net.solarnetwork.domain.Location;
import net.solarnetwork.domain.datum.Datum;
import net.solarnetwork.domain.datum.DatumSamples;
import net.solarnetwork.domain.datum.DatumSamplesOperations;
import net.solarnetwork.domain.datum.GeneralDatumMetadata;
import net.solarnetwork.domain.datum.MapSampleOperations;
import net.solarnetwork.node.domain.ExpressionRoot;
import net.solarnetwork.node.service.DatumMetadataService;
import net.solarnetwork.node.service.LocationService;
import net.solarnetwork.node.service.MetadataService;
import net.solarnetwork.node.service.support.BaseDatumFilterSupport;
import net.solarnetwork.node.service.support.ExpressionConfig;
import net.solarnetwork.service.DatumFilterService;
import net.solarnetwork.service.ExpressionService;
import net.solarnetwork.service.OptionalService;
import net.solarnetwork.service.OptionalService.OptionalFilterableService;
import net.solarnetwork.service.ServiceLifecycleObserver;
import net.solarnetwork.settings.SettingSpecifier;
import net.solarnetwork.settings.SettingSpecifierProvider;
import net.solarnetwork.settings.SettingsChangeObserver;
import net.solarnetwork.settings.support.BasicGroupSettingSpecifier;
import net.solarnetwork.settings.support.BasicMultiValueSettingSpecifier;
import net.solarnetwork.settings.support.BasicTextFieldSettingSpecifier;
import net.solarnetwork.settings.support.BasicToggleSettingSpecifier;
import net.solarnetwork.settings.support.SettingUtils;
import net.solarnetwork.util.ArrayUtils;

/**
 * Base class for datum filters that calculate with pvlib.
 *
 * <p>
 * A filter applies to a datum that has the readings its calculation needs. It
 * resolves the PV array parameters from its settings, then any metadata, then
 * the node location, and calculates with them and the readings, as the options
 * defined in the {@link CommandOptions} enumeration. The calculation returns a
 * JSON object of results, which the filter adds to the datum and makes
 * available to its expressions.
 * </p>
 *
 * <p>
 * The filter posts its calculations to the pvlib server at
 * {@link #getServerUrl()}, as a JSON object of the options without the
 * {@code --} of their names. If the server cannot be reached, or returns an
 * error, the filter logs it and leaves the datum unchanged. When no server URL
 * is configured, the filter runs an external OS command instead, with the
 * options as its arguments.
 * </p>
 *
 * <p>
 * The filter creates its client for the server in {@link #serviceDidStartup()},
 * and again in {@link #configurationChanged(Map)}, so it must be started once
 * it is configured. Until then the server calculations fail, as they do after
 * {@link #serviceDidShutdown()}.
 * </p>
 *
 * @author matt
 * @author elijah
 * @version 1.0
 * @since 2.5
 */
public abstract class BasePvlibDatumFilterService extends BaseDatumFilterSupport implements
		DatumFilterService, SettingSpecifierProvider, SettingsChangeObserver, ServiceLifecycleObserver {

	/**
	 * The {@code serverUrl} property default value: the pvlib server the
	 * {@code sn-pvlib} package runs on the node.
	 */
	public static final String DEFAULT_SERVER_URL = "http://127.0.0.1:8099";

	/** The {@code commandTimeoutSeconds} property default value. */
	public static final int DEFAULT_COMMAND_TIMEOUT_SECONDS = 60;

	/** The {@code transpositionModel} property default value. */
	public static final TranspositionModel DEFAULT_TRANSPOSITION_MODEL = TranspositionModel.HayDavies;

	private static final BigDecimal DEGREES_90 = new BigDecimal(90);
	private static final BigDecimal DEGREES_180 = new BigDecimal(180);
	private static final BigDecimal DEGREES_360 = new BigDecimal(360);
	private static final BigDecimal NEGATIVE_ONE = BigDecimal.ONE.negate();
	private static final BigDecimal MAX_ROW_HEIGHT = new BigDecimal(100);
	private static final BigDecimal MAX_ROW_PITCH = new BigDecimal(1000);
	private static final BigDecimal NEGATIVE_DEGREES_90 = DEGREES_90.negate();
	private static final BigDecimal MAX_POWER = new BigDecimal(1_000_000_000);
	private static final BigDecimal MIN_GAMMA_PDC = new BigDecimal("-0.02");
	private static final BigDecimal MAX_DEGRADATION_RATE = new BigDecimal("0.1");
	private static final BigDecimal MAX_LOSS_PERCENT = new BigDecimal(100);

	/** The maximum low-light and wiring loss percent. */
	private static final BigDecimal MAX_MODELLED_LOSS_PERCENT = new BigDecimal(20);

	private final OptionalService<DatumMetadataService> datumMetadataService;
	private final OptionalFilterableService<MetadataService> characteristicsMetadataService;
	private final ObjectMapper objectMapper;
	private final String calculationName;
	private final String defaultCommand;
	private final String serverPath;
	private final Set<CommandOptions> acceptedOptions;

	private @Nullable String metadataPath;
	private @Nullable String alternateMetadataPath;
	private boolean useNodeLocation;

	private @Nullable BigDecimal lat;
	private @Nullable BigDecimal lon;
	private @Nullable BigDecimal altitude;
	private ZoneId timeZone = ZoneId.systemDefault();
	private @Nullable BigDecimal azimuth;
	private @Nullable BigDecimal tilt;
	private @Nullable BigDecimal minCosZenith;
	private @Nullable BigDecimal maxZenith;
	private TranspositionModel transpositionModel = DEFAULT_TRANSPOSITION_MODEL;
	private boolean tracking;
	private @Nullable BigDecimal axisTilt;
	private @Nullable BigDecimal axisAzimuth;
	private @Nullable BigDecimal maxAngle;
	private boolean backtrack;
	private @Nullable BigDecimal gcr;
	private boolean bifacial;
	private @Nullable BigDecimal bifaciality;
	private @Nullable BigDecimal albedo;
	private @Nullable BigDecimal rowHeight;
	private @Nullable BigDecimal rowPitch;
	private @Nullable BigDecimal shadeFactor;
	private @Nullable BigDecimal transmissionFactor;

	private @Nullable String serverUrl = DEFAULT_SERVER_URL;
	private String command;
	private int commandTimeoutSeconds = DEFAULT_COMMAND_TIMEOUT_SECONDS;

	private ExpressionConfig @Nullable [] expressionConfigs;

	private volatile @Nullable HttpClient httpClient;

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
	 * @param calculationName
	 *        the name of the calculation, for log and error messages, for
	 *        example {@code GHI -> POA irradiance}
	 * @param defaultCommand
	 *        the {@code command} property default value
	 * @param serverPath
	 *        the path of the calculation on the pvlib server, for example
	 *        {@code /ghi-to-poa}
	 * @param acceptedOptions
	 *        the options the calculation accepts: only these are read from
	 *        metadata
	 * @throws IllegalArgumentException
	 *         if any argument is {@code null}
	 */
	protected BasePvlibDatumFilterService(InstantSource clock, ObjectMapper objectMapper,
			OptionalService<DatumMetadataService> datumMetadataService,
			OptionalFilterableService<MetadataService> characteristicsMetadataService,
			String calculationName, String defaultCommand, String serverPath,
			Set<CommandOptions> acceptedOptions) {
		super(clock);
		this.objectMapper = requireNonNullArgument(objectMapper, "objectMapper");
		this.datumMetadataService = requireNonNullArgument(datumMetadataService, "datumMetadataService");
		this.characteristicsMetadataService = requireNonNullArgument(characteristicsMetadataService,
				"characteristicsMetadataService");
		this.calculationName = requireNonNullArgument(calculationName, "calculationName");
		this.defaultCommand = requireNonNullArgument(defaultCommand, "defaultCommand");
		this.serverPath = requireNonNullArgument(serverPath, "serverPath");
		final Set<CommandOptions> opts = EnumSet.noneOf(CommandOptions.class);
		opts.addAll(requireNonNullArgument(acceptedOptions, "acceptedOptions"));
		this.acceptedOptions = unmodifiableSet(opts);
		this.command = defaultCommand;
	}

	/**
	 * Create the client for the pvlib server, if a server URL is configured.
	 */
	@Override
	public void serviceDidStartup() {
		configurationChanged(null);
	}

	/**
	 * Release the client for the pvlib server.
	 */
	@Override
	public void serviceDidShutdown() {
		// Java 17 has no HttpClient.close(): a client closes its connections
		// and stops its thread once it is garbage collected
		httpClient = null;
	}

	/**
	 * Create a new client for the pvlib server, or release the client if no
	 * server URL is configured.
	 */
	@Override
	public void configurationChanged(@Nullable Map<String, Object> properties) {
		// HTTP/1.1, which the server speaks, so the client does not try an
		// HTTP/2 upgrade
		httpClient = (serverUrl != null
				? HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
						.followRedirects(HttpClient.Redirect.NEVER).build()
				: null);
	}

	@Override
	public DatumSamplesOperations filter(Datum datum, DatumSamplesOperations samples,
			@Nullable Map<String, Object> parameters) {
		final long start = incrementInputStats();
		if ( !conditionsMatch(datum, samples, parameters) || !hasReadings(samples) ) {
			incrementIgnoredStats(start);
			return samples;
		}

		DatumSamplesOperations s = samples;

		final Map<String, String> options = calculationOptions(datum);
		if ( options != null ) {
			putReadingOptions(options, samples);
			Map<String, ?> result = calculate(datum, options);
			if ( result != null ) {
				log.debug("{} options {} returned {}", calculationName, options, result);
				DatumSamples samplesCopy = new DatumSamples(samples);
				s = samplesCopy;
				putResultProperties(samplesCopy, result);
				evaluateExpressions(datum, samplesCopy, parameters, result);
			}
		}
		incrementStats(start, samples, s);
		return s;
	}

	/**
	 * Test if a datum has the readings the calculation needs.
	 *
	 * <p>
	 * The filter does not apply to a datum without them.
	 * </p>
	 *
	 * @param samples
	 *        the datum samples
	 * @return {@code true} if the samples have the readings
	 */
	protected abstract boolean hasReadings(DatumSamplesOperations samples);

	/**
	 * Add the readings from a datum to the calculation options.
	 *
	 * @param options
	 *        the calculation options to add to
	 * @param samples
	 *        the datum samples, for which
	 *        {@link #hasReadings(DatumSamplesOperations)} returned {@code true}
	 */
	protected abstract void putReadingOptions(Map<String, String> options,
			DatumSamplesOperations samples);

	/**
	 * Add the calculation options from this filter's own settings, other than
	 * those this class has.
	 *
	 * <p>
	 * These are added after the settings this class has, and before any
	 * metadata parameters, which override them. This implementation does
	 * nothing.
	 * </p>
	 *
	 * @param options
	 *        the calculation options to add to
	 */
	protected void putSettingOptions(Map<String, String> options) {
		// no other settings
	}

	/**
	 * Add datum properties from a calculation result.
	 *
	 * <p>
	 * The configured expressions are evaluated afterwards.
	 * </p>
	 *
	 * @param samples
	 *        the samples to add the properties to
	 * @param result
	 *        the calculation result
	 */
	protected abstract void putResultProperties(DatumSamples samples, Map<String, ?> result);

	/**
	 * Get the calculation options for a datum, except its readings.
	 *
	 * <p>
	 * The options are resolved from this filter's settings, then any metadata
	 * parameters, then the node location if {@link #isUseNodeLocation()} is
	 * {@code true}. The datum date, or the current time if the datum has none,
	 * is added last, as a local time in {@link #getTimeZone()} with its UTC
	 * offset, so that each local time repeated when daylight saving time ends
	 * is a distinct date.
	 * </p>
	 *
	 * @param datum
	 *        the datum to calculate for
	 * @return the options, as a mutable map of command options to values, or
	 *         {@code null} if no latitude and longitude are available
	 */
	protected @Nullable Map<String, String> calculationOptions(Datum datum) {
		final String sourceId = datum.getSourceId();

		final Map<String, String> cmdArguments = new HashMap<>(24);
		if ( lat != null ) {
			cmdArguments.put(CommandOptions.Latitude.getOption(), lat.toPlainString());
		}
		if ( lon != null ) {
			cmdArguments.put(CommandOptions.Lonitude.getOption(), lon.toPlainString());
		}
		if ( altitude != null ) {
			cmdArguments.put(CommandOptions.Altitude.getOption(), altitude.toPlainString());
		}
		if ( timeZone != null ) {
			cmdArguments.put(CommandOptions.TimeZone.getOption(), timeZone.getId());
		}
		if ( tilt != null ) {
			cmdArguments.put(CommandOptions.Tilt.getOption(), tilt.toPlainString());
		}
		if ( azimuth != null ) {
			cmdArguments.put(CommandOptions.Azimuth.getOption(), azimuth.toPlainString());
		}
		if ( minCosZenith != null ) {
			cmdArguments.put(CommandOptions.MinCosZenith.getOption(), minCosZenith.toPlainString());
		}
		if ( maxZenith != null ) {
			cmdArguments.put(CommandOptions.MaxZenith.getOption(), maxZenith.toPlainString());
		}
		if ( transpositionModel != null ) {
			cmdArguments.put(CommandOptions.TranspositionModel.getOption(), transpositionModel.getKey());
		}
		if ( tracking ) {
			cmdArguments.put(CommandOptions.Tracking.getOption(), Boolean.TRUE.toString());
		}
		if ( backtrack ) {
			cmdArguments.put(CommandOptions.Backtrack.getOption(), Boolean.TRUE.toString());
		}
		putCommandArgument(cmdArguments, CommandOptions.AxisTilt, axisTilt);
		putCommandArgument(cmdArguments, CommandOptions.AxisAzimuth, axisAzimuth);
		putCommandArgument(cmdArguments, CommandOptions.MaxAngle, maxAngle);
		putCommandArgument(cmdArguments, CommandOptions.Gcr, gcr);
		if ( bifacial ) {
			cmdArguments.put(CommandOptions.Bifacial.getOption(), Boolean.TRUE.toString());
		}
		putCommandArgument(cmdArguments, CommandOptions.Bifaciality, bifaciality);
		putCommandArgument(cmdArguments, CommandOptions.Albedo, albedo);
		putCommandArgument(cmdArguments, CommandOptions.RowHeight, rowHeight);
		putCommandArgument(cmdArguments, CommandOptions.RowPitch, rowPitch);
		putCommandArgument(cmdArguments, CommandOptions.ShadeFactor, shadeFactor);
		putCommandArgument(cmdArguments, CommandOptions.TransmissionFactor, transmissionFactor);
		putSettingOptions(cmdArguments);

		final String metaPath = nonEmptyString(metadataPath);
		final String altMetaPath = nonEmptyString(alternateMetadataPath);
		if ( metaPath != null || altMetaPath != null ) {
			// first try the configured MetadataService
			if ( isCharacteristicsMetadataServiceUidConfigured() ) {
				MetadataService metaService = service(characteristicsMetadataService);
				if ( metaService != null ) {
					GeneralDatumMetadata meta = metaService.getAllMetadata();
					populateArguments(cmdArguments, meta, metaPath);
					populateArguments(cmdArguments, meta, altMetaPath);
				}
			}
			// then look for more specific datum stream metadata (specific to this source ID)
			DatumMetadataService metaService = service(datumMetadataService);
			if ( metaService != null && sourceId != null ) {
				GeneralDatumMetadata meta = metaService.getSourceMetadata(sourceId);
				populateArguments(cmdArguments, meta, metaPath);
				populateArguments(cmdArguments, meta, altMetaPath);
			}
		}

		// use node location, if configured to do so
		if ( useNodeLocation ) {
			LocationService locService = service(getLocationService());
			if ( locService != null ) {
				Location loc = locService.getNodeLocation();
				if ( loc != null ) {
					if ( loc.getLatitude() != null ) {
						cmdArguments.put(CommandOptions.Latitude.getOption(),
								loc.getLatitude().toPlainString());
					}
					if ( loc.getLongitude() != null ) {
						cmdArguments.put(CommandOptions.Lonitude.getOption(),
								loc.getLongitude().toPlainString());
					}
					if ( loc.getElevation() != null ) {
						cmdArguments.put(CommandOptions.Altitude.getOption(),
								loc.getElevation().toPlainString());
					}
				}
			}
		}

		if ( !(cmdArguments.containsKey(CommandOptions.Latitude.getOption())
				&& cmdArguments.containsKey(CommandOptions.Lonitude.getOption())) ) {
			log.warn("No lat/lon available to perform {} calculation; discovered options are: {}",
					calculationName, cmdArguments);
			return null;
		}

		final Instant ts = requireNonNullElseGet(datum.getTimestamp(), getClock()::instant);
		cmdArguments.put(CommandOptions.Date.getOption(),
				ts.atZone(timeZone).truncatedTo(ChronoUnit.SECONDS).toOffsetDateTime().toString());

		return cmdArguments;
	}

	private void populateArguments(Map<String, String> cmdArguments, @Nullable GeneralDatumMetadata meta,
			@Nullable String metaPath) {
		if ( meta == null || metaPath == null ) {
			return;
		}

		Map<?, ?> params = meta.metadataAtPath(metaPath, Map.class);
		if ( params == null ) {
			return;
		}
		for ( CommandOptions opt : acceptedOptions ) {
			String metaKey = opt.getMetadataKey();
			if ( metaKey == null ) {
				continue;
			}
			putCommandArgument(cmdArguments, opt, params.get(metaKey));
		}
	}

	/**
	 * Add a command argument value, if the value is valid.
	 *
	 * <p>
	 * An invalid value is not added, preserving any previously resolved value
	 * for the same option, and a warning is logged.
	 * </p>
	 *
	 * @param cmdArguments
	 *        the arguments to add the value to
	 * @param opt
	 *        the command option
	 * @param val
	 *        the proposed option value; {@code null} is ignored
	 */
	protected void putCommandArgument(Map<String, String> cmdArguments, CommandOptions opt,
			@Nullable Object val) {
		if ( val == null ) {
			return;
		}
		String argVal = commandArgumentValue(opt, val);
		if ( argVal != null ) {
			cmdArguments.put(opt.getOption(), argVal);
		} else {
			log.warn("Ignoring invalid {} command option [{}] value [{}]", calculationName,
					opt.getOption(), val);
		}
	}

	/**
	 * Validate and normalize a command option value.
	 *
	 * <p>
	 * Tracker options are validated against the value ranges supported by pvlib
	 * {@code tracking.singleaxis()}, and bifacial and expected power options
	 * against the values supported by the command; other options are normalized
	 * without validation.
	 * </p>
	 *
	 * @param opt
	 *        the command option
	 * @param val
	 *        the proposed option value
	 * @return the normalized argument value, or {@code null} if the value is
	 *         not valid for the given option
	 */
	private static @Nullable String commandArgumentValue(CommandOptions opt, Object val) {
		switch (opt) {
			case Tracking:
			case Backtrack:
			case Bifacial: {
				if ( val instanceof Boolean ) {
					return val.toString();
				}
				String s = val.toString().trim();
				return ("true".equalsIgnoreCase(s) || "false".equalsIgnoreCase(s)
						? s.toLowerCase(Locale.ROOT)
						: null);
			}

			case AxisTilt:
				return rangedDecimalArgumentValue(val, BigDecimal.ZERO, false, DEGREES_90);

			case AxisAzimuth:
				return rangedDecimalArgumentValue(val, BigDecimal.ZERO, false, DEGREES_360);

			case MaxAngle:
				return rangedDecimalArgumentValue(val, BigDecimal.ZERO, true, DEGREES_180);

			case Gcr:
				return rangedDecimalArgumentValue(val, BigDecimal.ZERO, true, BigDecimal.ONE);

			case Bifaciality:
			case Albedo:
				return rangedDecimalArgumentValue(val, BigDecimal.ZERO, false, BigDecimal.ONE);

			case RowHeight:
				return rangedDecimalArgumentValue(val, BigDecimal.ZERO, true, MAX_ROW_HEIGHT);

			case RowPitch:
				return rangedDecimalArgumentValue(val, BigDecimal.ZERO, true, MAX_ROW_PITCH);

			case ShadeFactor:
			case TransmissionFactor:
				return rangedDecimalArgumentValue(val, NEGATIVE_ONE, false, BigDecimal.ZERO);

			case PoaSensorTilt:
				return rangedDecimalArgumentValue(val, NEGATIVE_DEGREES_90, false, DEGREES_90);

			case PoaSensorAzimuth: {
				BigDecimal n = decimalValue(val);
				return (n != null ? n.toPlainString() : null);
			}

			case Pdc0:
			case AcRating:
				return rangedDecimalArgumentValue(val, BigDecimal.ZERO, true, MAX_POWER);

			case GammaPdc:
				return rangedDecimalArgumentValue(val, MIN_GAMMA_PDC, false, BigDecimal.ZERO);

			case DegradationRate:
				return rangedDecimalArgumentValue(val, BigDecimal.ZERO, false, MAX_DEGRADATION_RATE);

			case LossPercent:
				return rangedDecimalArgumentValue(val, BigDecimal.ZERO, false, MAX_LOSS_PERCENT);

			case LossLowLightPercent:
			case LossWiringPercent:
				return rangedDecimalArgumentValue(val, BigDecimal.ZERO, false,
						MAX_MODELLED_LOSS_PERCENT);

			case InverterEfficiency:
				return rangedDecimalArgumentValue(val, BigDecimal.ZERO, true, BigDecimal.ONE);

			case InverterEfficiencyCurve:
				try {
					return InverterEfficiencyCurve.from(val).toString();
				} catch ( IllegalArgumentException e ) {
					return null;
				}

			case Racking:
				try {
					return Racking.forKey(val.toString().trim()).getKey();
				} catch ( IllegalArgumentException e ) {
					return null;
				}

			case InstallDate:
				try {
					return LocalDate.parse(val.toString().trim()).toString();
				} catch ( DateTimeParseException e ) {
					return null;
				}

			default:
				return (val instanceof BigDecimal n ? n.toPlainString() : val.toString());
		}
	}

	private static @Nullable String rangedDecimalArgumentValue(Object val, BigDecimal min,
			boolean minExclusive, BigDecimal max) {
		final BigDecimal n = decimalValue(val);
		if ( n == null ) {
			return null;
		}
		final int minCompare = n.compareTo(min);
		if ( (minExclusive ? minCompare <= 0 : minCompare < 0) || n.compareTo(max) > 0 ) {
			return null;
		}
		return n.toPlainString();
	}

	private static @Nullable BigDecimal decimalValue(Object val) {
		try {
			return (val instanceof BigDecimal d ? d : new BigDecimal(val.toString().trim()));
		} catch ( NumberFormatException e ) {
			return null;
		}
	}

	/**
	 * Run the calculation.
	 *
	 * <p>
	 * If a {@link #getServerUrl()} is configured, the options are posted to the
	 * pvlib server, and if that fails the error is logged. Otherwise the
	 * command is run.
	 * </p>
	 *
	 * @param datum
	 *        the datum being filtered
	 * @param options
	 *        the calculation options
	 * @return the result, or {@code null} if the server failed to return one
	 * @throws RuntimeException
	 *         if the command fails, as described in
	 *         {@link #executeCommand(List)}
	 */
	protected @Nullable Map<String, ?> calculate(Datum datum, Map<String, String> options) {
		final String url = serverCalculationUrl();
		if ( url == null ) {
			return executeCommand(options);
		}
		try {
			return postToServer(url, options);
		} catch ( IOException e ) {
			log.error("{} server [{}] error for datum [{}]: {}", calculationName, url,
					datum.getSourceId(), e.getMessage());
			return null;
		}
	}

	/**
	 * Get the URL of the calculation on the pvlib server.
	 *
	 * @return the URL, or {@code null} if no server URL is configured
	 */
	private @Nullable String serverCalculationUrl() {
		final String url = serverUrl;
		if ( url == null ) {
			return null;
		}
		int end = url.length();
		while ( end > 0 && url.charAt(end - 1) == '/' ) {
			end--;
		}
		return url.substring(0, end) + serverPath;
	}

	/**
	 * Post the calculation options to the pvlib server.
	 *
	 * <p>
	 * A request that fails on a kept-alive connection, which the server can
	 * close as the request is sent, is tried once more on a new connection, as
	 * the JDK does not retry a POST. The calculation has no side effects, so
	 * this is safe even if the server ran it.
	 * </p>
	 *
	 * @param url
	 *        the URL of the calculation on the server
	 * @param options
	 *        the calculation options
	 * @return the result
	 * @throws IOException
	 *         if the filter has not started, or the server cannot be reached,
	 *         does not respond within {@link #getCommandTimeoutSeconds()},
	 *         returns an error, or does not return a JSON object, with a
	 *         message saying which
	 */
	private Map<String, ?> postToServer(String url, Map<String, String> options) throws IOException {
		final HttpClient client = httpClient;
		if ( client == null ) {
			throw new IOException("the filter has not started");
		}
		final Map<String, String> body = new LinkedHashMap<>(options.size());
		for ( Entry<String, String> e : options.entrySet() ) {
			final String option = e.getKey();
			body.put(option.startsWith("--") ? option.substring(2) : option, e.getValue());
		}
		final byte[] json = objectMapper.writeValueAsBytes(body);
		if ( log.isDebugEnabled() ) {
			log.debug("Posting {} options to server [{}]: {}", calculationName, url,
					new String(json, UTF_8));
		}

		final HttpRequest req = httpRequest(url, json);
		final int timeout = commandTimeoutSeconds;
		final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout);
		HttpResponse<byte[]> res;
		try {
			res = send(client, req, timeout, deadline);
		} catch ( HttpTimeoutException | ConnectException | InterruptedIOException e ) {
			// not a dropped connection, so not tried again
			throw e;
		} catch ( IOException e ) {
			log.debug("Retrying {} server [{}] request after error: {}", calculationName, url,
					e.getMessage());
			res = send(client, req, timeout, deadline);
		}
		final int status = res.statusCode();
		if ( status != 200 ) {
			throw new IOException(serverErrorMessage(status, res.body()));
		}
		try {
			return objectMapper.readValue(res.body(), STRING_MAP_TYPE);
		} catch ( JacksonException e ) {
			throw new IOException("response is not a JSON object: " + e.getOriginalMessage(), e);
		}
	}

	/**
	 * Create a request that posts JSON to the pvlib server.
	 *
	 * @param url
	 *        the URL to post to
	 * @param json
	 *        the JSON to post
	 * @return the request
	 * @throws MalformedURLException
	 *         if the URL is not an HTTP URL
	 */
	private static HttpRequest httpRequest(String url, byte[] json) throws MalformedURLException {
		final URI uri;
		try {
			uri = new URI(url);
		} catch ( URISyntaxException e ) {
			throw new MalformedURLException(e.getMessage());
		}
		final String scheme = uri.getScheme();
		if ( !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) ) {
			throw new MalformedURLException("not an HTTP URL");
		}
		try {
			return HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
					.header("Accept", "application/json").POST(BodyPublishers.ofByteArray(json)).build();
		} catch ( IllegalArgumentException e ) {
			// such as a URL without a host
			throw new MalformedURLException(e.getMessage());
		}
	}

	/**
	 * Send a request to the pvlib server.
	 *
	 * @param client
	 *        the client to send with
	 * @param req
	 *        the request
	 * @param timeout
	 *        the timeout, in seconds, or {@code 0} for none
	 * @param deadline
	 *        the {@link System#nanoTime()} to receive the response by, if
	 *        {@code timeout} is not {@code 0}
	 * @return the response
	 * @throws IOException
	 *         if the request fails, with a message saying why: a
	 *         {@link ConnectException} if the server cannot be reached, an
	 *         {@link HttpTimeoutException} if it does not respond in time, or
	 *         an {@link InterruptedIOException} if the thread is interrupted
	 */
	private static HttpResponse<byte[]> send(HttpClient client, HttpRequest req, int timeout,
			long deadline) throws IOException {
		final CompletableFuture<HttpResponse<byte[]>> f = client.sendAsync(req,
				BodyHandlers.ofByteArray());
		try {
			// wait for all of the response: a request timeout would end once the
			// response headers are received
			return (timeout > 0 ? f.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS) : f.get());
		} catch ( TimeoutException e ) {
			f.cancel(true);
			throw new HttpTimeoutException(String.format("no response within %ds", timeout));
		} catch ( InterruptedException e ) {
			f.cancel(true);
			Thread.currentThread().interrupt();
			throw new InterruptedIOException("interrupted");
		} catch ( ExecutionException e ) {
			final Throwable cause = e.getCause();
			final Throwable t = (cause != null ? cause : e);
			if ( t instanceof ConnectException ) {
				// the JDK gives no message, such as connection refused
				ConnectException ce = new ConnectException("cannot connect");
				ce.initCause(t);
				throw ce;
			}
			throw new IOException(t.toString(), t);
		}
	}

	/**
	 * Get the message of a server error response.
	 *
	 * @param status
	 *        the HTTP status code
	 * @param response
	 *        the response body
	 * @return the status, with the {@code error} of a JSON object response,
	 *         which the pvlib server returns
	 */
	private String serverErrorMessage(int status, byte[] response) {
		if ( response.length > 0 ) {
			try {
				Object error = objectMapper.readValue(response, STRING_MAP_TYPE).get("error");
				if ( error != null ) {
					return String.format("status %d: %s", status, error);
				}
			} catch ( IOException e ) {
				// not a JSON object
			}
		}
		return String.format("status %d", status);
	}

	private Map<String, ?> executeCommand(final Map<String, String> args) {
		List<String> cmd = new ArrayList<>(args.size() * 2 + 1);
		cmd.add(command);
		for ( Entry<String, String> e : args.entrySet() ) {
			cmd.add(e.getKey());
			cmd.add(e.getValue());
		}
		if ( log.isDebugEnabled() ) {
			log.debug("Executing {} command: {} ", calculationName, String.join(" ", cmd));
		}
		return executeCommand(cmd);
	}

	/**
	 * Execute the calculation command.
	 *
	 * <p>
	 * The command must write a JSON object to its standard output, and nothing
	 * to its standard error. It is stopped if it does not finish within
	 * {@link #getCommandTimeoutSeconds()}.
	 * </p>
	 *
	 * @param cmd
	 *        the command and its arguments
	 * @return the command result
	 * @throws RuntimeException
	 *         if the command cannot run, does not finish in time, writes to its
	 *         standard error, or does not write a JSON object
	 */
	protected Map<String, ?> executeCommand(List<String> cmd) {
		final String cmdName = cmd.get(0);
		final Process pr;
		try {
			pr = new ProcessBuilder(cmd).start();
		} catch ( IOException e ) {
			throw new RuntimeException(e);
		}
		final CompletableFuture<String> out = readAsync(pr.getInputStream());
		final CompletableFuture<String> err = readAsync(pr.getErrorStream());
		try {
			final int timeout = commandTimeoutSeconds;
			if ( timeout > 0 && !pr.waitFor(timeout, TimeUnit.SECONDS) ) {
				pr.destroyForcibly();
				throw new RuntimeException(String.format("%s command [%s] did not finish within %ds",
						calculationName, cmdName, timeout));
			}

			String json = nonEmptyString(out.get());
			String errMsg = nonEmptyString(err.get());
			if ( errMsg != null ) {
				throw new RuntimeException(
						String.format("%s command [%s] error: %s", calculationName, cmdName, errMsg));
			} else if ( json == null ) {
				throw new RuntimeException(
						String.format("%s command [%s] produced no output", calculationName, cmdName));
			}

			return objectMapper.readValue(json, STRING_MAP_TYPE);
		} catch ( JacksonException e ) {
			throw new RuntimeException(String.format("Error parsing %s command [%s] output: %s",
					calculationName, cmdName, e.getMessage()));
		} catch ( InterruptedException e ) {
			pr.destroyForcibly();
			Thread.currentThread().interrupt();
			throw new RuntimeException(
					String.format("Interrupted waiting for %s command [%s]", calculationName, cmdName));
		} catch ( ExecutionException e ) {
			throw new RuntimeException(e.getCause());
		}
	}

	/**
	 * Read a command output stream as a string, on another thread.
	 *
	 * <p>
	 * Both output streams are read at the same time, so a command that writes a
	 * lot to one of them cannot block on the other.
	 * </p>
	 *
	 * @param in
	 *        the stream to read
	 * @return the future stream content
	 */
	private static CompletableFuture<String> readAsync(InputStream in) {
		CompletableFuture<String> result = new CompletableFuture<>();
		Thread t = new Thread(() -> {
			try {
				result.complete(copyToString(new InputStreamReader(in, UTF_8)));
			} catch ( IOException e ) {
				result.completeExceptionally(e);
			}
		}, "pvlib-command-output");
		t.setDaemon(true);
		t.start();
		return result;
	}

	/**
	 * Evaluate the configured expressions, with the calculation result
	 * available to them.
	 *
	 * @param datum
	 *        the datum being filtered
	 * @param samples
	 *        the samples to add the expression results to
	 * @param parameters
	 *        the filter parameters
	 * @param result
	 *        the calculation result
	 */
	private void evaluateExpressions(Datum datum, DatumSamples samples,
			@Nullable Map<String, Object> parameters, Map<String, ?> result) {
		ExpressionConfig[] exprConfs = getExpressionConfigs();
		if ( exprConfs != null && exprConfs.length > 0 ) {
			Map<String, Object> params = smartPlaceholders(parameters);
			Map<String, Object> exprData = new LinkedHashMap<>(result);
			MapSampleOperations mapSamples = new MapSampleOperations(exprData, samples);
			ExpressionRoot root = new ExpressionRoot(getClock(), datum, mapSamples, params,
					service(getDatumService()), getOpModesService(), service(getMetadataService()),
					service(getLocationService()));
			root.setTariffScheduleProviders(getTariffScheduleProviders());
			root.setLocalStateDao(getLocalStateDao());
			populateExpressionDatumProperties(samples, getExpressionConfigs(), root);
		}
	}

	/**
	 * Add the settings for the PV parameter sources other than this filter's
	 * settings: the metadata service and paths, and the node location.
	 *
	 * @param results
	 *        the list to add the settings to
	 */
	protected void populateParameterSourceSettings(List<SettingSpecifier> results) {
		results.add(new BasicTextFieldSettingSpecifier("characteristicsMetadataServiceUid", null, false,
				"(objectClass=net.solarnetwork.node.service.MetadataService)"));
		results.add(new BasicTextFieldSettingSpecifier("metadataPath", null));
		results.add(new BasicTextFieldSettingSpecifier("alternateMetadataPath", null));
		results.add(new BasicToggleSettingSpecifier("useNodeLocation", Boolean.FALSE));
	}

	/**
	 * Add the PV array settings: location, orientation, tracker, bifacial and
	 * irradiance models.
	 *
	 * @param results
	 *        the list to add the settings to
	 */
	protected void populateArraySettings(List<SettingSpecifier> results) {
		results.add(new BasicTextFieldSettingSpecifier("lat", null));
		results.add(new BasicTextFieldSettingSpecifier("lon", null));
		results.add(new BasicTextFieldSettingSpecifier("altitude", null));
		results.add(new BasicTextFieldSettingSpecifier("timeZoneId", null));
		results.add(new BasicTextFieldSettingSpecifier("azimuth", null));
		results.add(new BasicTextFieldSettingSpecifier("tilt", null));
		results.add(new BasicTextFieldSettingSpecifier("minCosZenith", null));
		results.add(new BasicTextFieldSettingSpecifier("maxZenith", null));

		results.add(new BasicToggleSettingSpecifier("tracking", Boolean.FALSE));
		results.add(new BasicTextFieldSettingSpecifier("axisTilt", null));
		results.add(new BasicTextFieldSettingSpecifier("axisAzimuth", null));
		results.add(new BasicTextFieldSettingSpecifier("maxAngle", null));
		results.add(new BasicToggleSettingSpecifier("backtrack", Boolean.FALSE));
		results.add(new BasicTextFieldSettingSpecifier("gcr", null));

		results.add(new BasicToggleSettingSpecifier("bifacial", Boolean.FALSE));
		results.add(new BasicTextFieldSettingSpecifier("bifaciality", null));
		results.add(new BasicTextFieldSettingSpecifier("albedo", null));
		results.add(new BasicTextFieldSettingSpecifier("rowHeight", null));
		results.add(new BasicTextFieldSettingSpecifier("rowPitch", null));
		results.add(new BasicTextFieldSettingSpecifier("shadeFactor", null));
		results.add(new BasicTextFieldSettingSpecifier("transmissionFactor", null));

		final MessageSource messageSource = getMessageSource();

		// drop-down menu for transpositionModelName
		BasicMultiValueSettingSpecifier modelSpec = new BasicMultiValueSettingSpecifier(
				"transpositionModelName", DEFAULT_TRANSPOSITION_MODEL.getKey());
		Map<String, String> modelSpecTitles = new LinkedHashMap<>(2);
		for ( TranspositionModel e : TranspositionModel.values() ) {
			String title = e.name();
			if ( messageSource != null ) {
				title = messageSource.getMessage("transpositionModel." + e.getKey(), null, e.name(),
						Locale.getDefault());
			}
			modelSpecTitles.put(e.getKey(), title);
		}
		modelSpec.setValueTitles(modelSpecTitles);
		results.add(modelSpec);
	}

	/**
	 * Add the settings for how the calculation runs.
	 *
	 * @param results
	 *        the list to add the settings to
	 */
	protected void populateCalculationSettings(List<SettingSpecifier> results) {
		results.add(new BasicTextFieldSettingSpecifier("serverUrl", DEFAULT_SERVER_URL));
		results.add(new BasicTextFieldSettingSpecifier("command", defaultCommand));
		results.add(new BasicTextFieldSettingSpecifier("commandTimeoutSeconds",
				String.valueOf(DEFAULT_COMMAND_TIMEOUT_SECONDS)));
	}

	/**
	 * Add the expression settings.
	 *
	 * @param results
	 *        the list to add the settings to
	 * @param template
	 *        {@code true} for the template settings
	 */
	protected void populateExpressionSettings(List<SettingSpecifier> results, boolean template) {
		Iterable<ExpressionService> exprServices = services(getExpressionServices());
		if ( exprServices != null ) {
			ExpressionConfig[] exprConfs = getExpressionConfigs();
			List<ExpressionConfig> exprConfsList = (template ? singletonList(new ExpressionConfig())
					: (exprConfs != null ? asList(exprConfs) : emptyList()));
			results.add(SettingUtils.dynamicListSettingSpecifier("expressionConfigs", exprConfsList,
					new SettingUtils.KeyedListCallback<ExpressionConfig>() {

						@Override
						public Collection<SettingSpecifier> mapListSettingKey(
								@Nullable ExpressionConfig value, int index, String key) {
							List<SettingSpecifier> exprSettings = ExpressionConfig.settings(
									BasePvlibDatumFilterService.class, key + ".", exprServices);
							SettingSpecifier configGroup = new BasicGroupSettingSpecifier(exprSettings);
							return singletonList(configGroup);
						}
					}));
		}
	}

	/**
	 * Test if a PV characteristics {@code MetadataService} UID filter is
	 * configured.
	 *
	 * @return {@code true} if {@link #getCharacteristicsMetadataServiceUid()}
	 *         is not {@code null} or empty
	 */
	private final boolean isCharacteristicsMetadataServiceUidConfigured() {
		String uid = getCharacteristicsMetadataServiceUid();
		return (uid != null && !uid.isEmpty());
	}

	/**
	 * Get the PV characteristics {@link MetadataService} service filter UID.
	 *
	 * @return the service UID
	 */
	public final @Nullable String getCharacteristicsMetadataServiceUid() {
		return characteristicsMetadataService.getPropertyValue(UID_PROPERTY);
	}

	/**
	 * Set the PV characteristics {@link MetadataService} service filter UID.
	 *
	 * @param uid
	 *        the service UID
	 */
	public final void setCharacteristicsMetadataServiceUid(@Nullable String uid) {
		characteristicsMetadataService.setPropertyFilter(UID_PROPERTY, uid);
	}

	/**
	 * Get the metadata path to extract parameters from.
	 *
	 * @return the metadata path
	 */
	public final @Nullable String getMetadataPath() {
		return metadataPath;
	}

	/**
	 * Set the metadata path to extract parameters from.
	 *
	 * @param metadataPath
	 *        the metadata path to set
	 */
	public final void setMetadataPath(@Nullable String metadataPath) {
		this.metadataPath = metadataPath;
	}

	/**
	 * Get the alternate metadata path to extract parameters from.
	 *
	 * @return the metadata path
	 */
	public final @Nullable String getAlternateMetadataPath() {
		return alternateMetadataPath;
	}

	/**
	 * Set the alternate metadata path to extract parameters from.
	 *
	 * @param alternateMetadataPath
	 *        the metadata path to set
	 */
	public final void setAlternateMetadataPath(@Nullable String alternateMetadataPath) {
		this.alternateMetadataPath = alternateMetadataPath;
	}

	/**
	 * Get the "use node location" mode.
	 *
	 * @return {@code true} if the {@link LocationService} should be used for
	 *         the latitude, longitude, and altitude parameters
	 */
	public final boolean isUseNodeLocation() {
		return useNodeLocation;
	}

	/**
	 * Set the "use node location" mode.
	 *
	 * @param useNodeLocation
	 *        {@code true} if the {@link LocationService} should be used for the
	 *        latitude, longitude, and altitude parameters
	 */
	public final void setUseNodeLocation(boolean useNodeLocation) {
		this.useNodeLocation = useNodeLocation;
	}

	/**
	 * Get the GPS latitude to use.
	 *
	 * @return the latitude
	 */
	public final @Nullable BigDecimal getLat() {
		return lat;
	}

	/**
	 * Set the GPS latitude to use.
	 *
	 * @param lat
	 *        the latitude to set
	 */
	public final void setLat(@Nullable BigDecimal lat) {
		this.lat = lat;
	}

	/**
	 * Get the GPS longitude to use.
	 *
	 * @return the longitude
	 */
	public final @Nullable BigDecimal getLon() {
		return lon;
	}

	/**
	 * Set the GPS longitude to use.
	 *
	 * @param lon
	 *        the longitude to set
	 */
	public void setLon(@Nullable BigDecimal lon) {
		this.lon = lon;
	}

	/**
	 * Get the altitude.
	 *
	 * @return the altitude
	 */
	public final @Nullable BigDecimal getAltitude() {
		return altitude;
	}

	/**
	 * Set the altitude.
	 *
	 * @param altitude
	 *        the altitude to set
	 */
	public final void setAltitude(@Nullable BigDecimal altitude) {
		this.altitude = altitude;
	}

	/**
	 * Get the time zone.
	 *
	 * @return the zone, never {@code null}
	 */
	public final ZoneId getTimeZone() {
		return timeZone;
	}

	/**
	 * Set the time zone.
	 *
	 * @param timeZone
	 *        the zone to set; if {@code null} then the system default will be
	 *        used
	 */
	public final void setTimeZone(@Nullable ZoneId timeZone) {
		this.timeZone = (timeZone != null ? timeZone : ZoneId.systemDefault());
	}

	/**
	 * Get the time zone.
	 *
	 * @return the zone, never {@code null}
	 */
	public final String getTimeZoneId() {
		return getTimeZone().getId();
	}

	/**
	 * Set the time zone.
	 *
	 * @param timeZoneId
	 *        the zone to set; if {@code null} then the system default will be
	 *        used
	 */
	public final void setTimeZoneId(@Nullable String timeZoneId) {
		setTimeZone(timeZoneId == null || timeZoneId.isEmpty() ? ZoneId.systemDefault()
				: ZoneId.of(timeZoneId));
	}

	/**
	 * Get the PV array azimuth.
	 *
	 * @return the azimuth, between -180 and 180
	 */
	public final @Nullable BigDecimal getAzimuth() {
		return azimuth;
	}

	/**
	 * Set the PV array azimuth.
	 *
	 * @param azimuth
	 *        the azimuth to set, between -180 and 180
	 */
	public final void setAzimuth(@Nullable BigDecimal azimuth) {
		this.azimuth = azimuth;
	}

	/**
	 * Get the PV array tilt, for GTI calculations.
	 *
	 * @return the tilt, between 0 and 90
	 */
	public final @Nullable BigDecimal getTilt() {
		return tilt;
	}

	/**
	 * Set the PV tilt, for GTI calculations.
	 *
	 * @param tilt
	 *        the tilt to set, between 0 and 90
	 */
	public final void setTilt(@Nullable BigDecimal tilt) {
		this.tilt = tilt;
	}

	/**
	 * Get the minimum cos(zenith) value to use when calculating global
	 * clearness index.
	 *
	 * @return the minimum value
	 */
	public final @Nullable BigDecimal getMinCosZenith() {
		return minCosZenith;
	}

	/**
	 * Set the minimum cos(zenith) value to use when calculating global
	 * clearness index.
	 *
	 * @param minCosZenith
	 *        the value to set
	 */
	public final void setMinCosZenith(@Nullable BigDecimal minCosZenith) {
		this.minCosZenith = minCosZenith;
	}

	/**
	 * Get the maximum zenith value to allow in DNI calculation.
	 *
	 * @return the value
	 */
	public final @Nullable BigDecimal getMaxZenith() {
		return maxZenith;
	}

	/**
	 * Set the maximum zenith value to allow in DNI calculation.
	 *
	 * @param maxZenith
	 *        the value
	 */
	public final void setMaxZenith(@Nullable BigDecimal maxZenith) {
		this.maxZenith = maxZenith;
	}

	/**
	 * Get the pvlib server URL.
	 *
	 * @return the URL, or {@code null} to run the command instead
	 */
	public final @Nullable String getServerUrl() {
		return serverUrl;
	}

	/**
	 * Set the pvlib server URL.
	 *
	 * <p>
	 * The filter posts its calculations to the server at this URL, at the path
	 * of the calculation, such as {@code /ghi-to-poa}.
	 * </p>
	 *
	 * @param serverUrl
	 *        the URL to set, or {@code null} or empty to run the command
	 *        instead; defaults to {@link #DEFAULT_SERVER_URL}
	 */
	public final void setServerUrl(@Nullable String serverUrl) {
		final String url = (serverUrl != null ? serverUrl.strip() : null);
		this.serverUrl = (url != null && !url.isEmpty() ? url : null);
	}

	/**
	 * Get the OS command to run.
	 *
	 * @return the command
	 */
	public final String getCommand() {
		return command;
	}

	/**
	 * Set the OS command to run.
	 *
	 * @param command
	 *        the command to set; if {@code null} or empty then the default
	 *        command will be used
	 */
	public final void setCommand(@Nullable String command) {
		this.command = (command != null && !command.isEmpty() ? command : defaultCommand);
	}

	/**
	 * Get the calculation timeout.
	 *
	 * @return the maximum number of seconds to wait for the command to finish,
	 *         or to connect to the server and again for its response, or
	 *         {@code 0} to wait forever
	 */
	public final int getCommandTimeoutSeconds() {
		return commandTimeoutSeconds;
	}

	/**
	 * Set the calculation timeout.
	 *
	 * @param commandTimeoutSeconds
	 *        the maximum number of seconds to wait for the command to finish,
	 *        or to connect to the server and again for its response, or
	 *        {@code 0} to wait forever; a negative value is treated as
	 *        {@code 0}
	 */
	public final void setCommandTimeoutSeconds(int commandTimeoutSeconds) {
		this.commandTimeoutSeconds = Math.max(0, commandTimeoutSeconds);
	}

	/**
	 * Get the expression configurations.
	 *
	 * @return the expression configurations
	 */
	public ExpressionConfig @Nullable [] getExpressionConfigs() {
		return expressionConfigs;
	}

	/**
	 * Set the expression configurations to use.
	 *
	 * @param expressionConfigs
	 *        the configs to use
	 */
	public void setExpressionConfigs(ExpressionConfig @Nullable [] expressionConfigs) {
		this.expressionConfigs = expressionConfigs;
	}

	/**
	 * Get the number of configured {@code expressionConfigs} elements.
	 *
	 * @return the number of {@code expressionConfigs} elements
	 */
	public int getExpressionConfigsCount() {
		ExpressionConfig[] confs = this.expressionConfigs;
		return (confs == null ? 0 : confs.length);
	}

	/**
	 * Adjust the number of configured {@code ExpressionTransformConfig}
	 * elements.
	 *
	 * <p>
	 * Any newly added element values will be set to new
	 * {@link ExpressionConfig} instances.
	 * </p>
	 *
	 * @param count
	 *        The desired number of {@code expressionConfigs} elements.
	 */
	public void setExpressionConfigsCount(int count) {
		this.expressionConfigs = ArrayUtils.arrayWithLength(this.expressionConfigs, count,
				ExpressionConfig.class, null);
	}

	/**
	 * Get the transposition model.
	 *
	 * @return the model, never {@code null}
	 */
	public final TranspositionModel getTranspositionModel() {
		return transpositionModel;
	}

	/**
	 * Set the transposition model.
	 *
	 * @param transpositionModel
	 *        the model to set; if {@code null} then
	 *        {@link #DEFAULT_TRANSPOSITION_MODEL} will be set
	 */
	public final void setTranspositionModel(@Nullable TranspositionModel transpositionModel) {
		this.transpositionModel = (transpositionModel != null ? transpositionModel
				: DEFAULT_TRANSPOSITION_MODEL);
	}

	/**
	 * Get the transposition model as a key name.
	 *
	 * @return the model, never {@code null}
	 */
	public final String getTranspositionModelName() {
		return getTranspositionModel().getKey();
	}

	/**
	 * Set the transposition model as a key name.
	 *
	 * @param transpositionModel
	 *        the model to set; if {@code null} then
	 *        {@link #DEFAULT_TRANSPOSITION_MODEL} will be set
	 */
	public final void setTranspositionModelName(@Nullable String transpositionModel) {
		TranspositionModel model = null;
		try {
			model = TranspositionModel.forKey(transpositionModel);
		} catch ( IllegalArgumentException e ) {
			// ignore, use default
		}
		setTranspositionModel(model);
	}

	/**
	 * Get the single-axis tracker mode.
	 *
	 * @return {@code true} to model a single-axis tracker, in which case the
	 *         array tilt and azimuth are ignored
	 */
	public final boolean isTracking() {
		return tracking;
	}

	/**
	 * Set the single-axis tracker mode.
	 *
	 * @param tracking
	 *        {@code true} to model a single-axis tracker, in which case the
	 *        array tilt and azimuth are ignored
	 */
	public final void setTracking(boolean tracking) {
		this.tracking = tracking;
	}

	/**
	 * Get the tracker axis tilt.
	 *
	 * @return the tilt of the tracker axis in degrees from horizontal, or
	 *         {@code null} for the command default
	 */
	public final @Nullable BigDecimal getAxisTilt() {
		return axisTilt;
	}

	/**
	 * Set the tracker axis tilt.
	 *
	 * @param axisTilt
	 *        the tilt of the tracker axis in degrees from horizontal to set, or
	 *        {@code null} for the command default
	 */
	public final void setAxisTilt(@Nullable BigDecimal axisTilt) {
		this.axisTilt = axisTilt;
	}

	/**
	 * Get the tracker axis azimuth.
	 *
	 * @return the angle of the tracker axis in degrees clockwise from north, or
	 *         {@code null} for the command default
	 */
	public final @Nullable BigDecimal getAxisAzimuth() {
		return axisAzimuth;
	}

	/**
	 * Set the tracker axis azimuth.
	 *
	 * @param axisAzimuth
	 *        the angle of the tracker axis in degrees clockwise from north to
	 *        set, or {@code null} for the command default
	 */
	public final void setAxisAzimuth(@Nullable BigDecimal axisAzimuth) {
		this.axisAzimuth = axisAzimuth;
	}

	/**
	 * Get the maximum tracker rotation angle.
	 *
	 * @return the maximum rotation angle in degrees from horizontal, or
	 *         {@code null} for the command default
	 */
	public final @Nullable BigDecimal getMaxAngle() {
		return maxAngle;
	}

	/**
	 * Set the maximum tracker rotation angle.
	 *
	 * @param maxAngle
	 *        the maximum rotation angle in degrees from horizontal to set, or
	 *        {@code null} for the command default
	 */
	public final void setMaxAngle(@Nullable BigDecimal maxAngle) {
		this.maxAngle = maxAngle;
	}

	/**
	 * Get the tracker backtracking mode.
	 *
	 * @return {@code true} to apply backtracking to avoid row-to-row shading,
	 *         using the ground coverage ratio
	 */
	public final boolean isBacktrack() {
		return backtrack;
	}

	/**
	 * Set the tracker backtracking mode.
	 *
	 * @param backtrack
	 *        {@code true} to apply backtracking to avoid row-to-row shading,
	 *        using the ground coverage ratio
	 */
	public final void setBacktrack(boolean backtrack) {
		this.backtrack = backtrack;
	}

	/**
	 * Get the ground coverage ratio.
	 *
	 * @return the ratio of PV row width to row spacing, used for backtracking
	 *         and bifacial mode, or {@code null} for the command default
	 */
	public final @Nullable BigDecimal getGcr() {
		return gcr;
	}

	/**
	 * Set the ground coverage ratio.
	 *
	 * @param gcr
	 *        the ratio of PV row width to row spacing, used for backtracking
	 *        and bifacial mode, to set, or {@code null} for the command default
	 */
	public final void setGcr(@Nullable BigDecimal gcr) {
		this.gcr = gcr;
	}

	/**
	 * Get the bifacial mode.
	 *
	 * @return {@code true} to model bifacial modules, in which case the POA
	 *         irradiance includes the rear-side irradiance
	 */
	public final boolean isBifacial() {
		return bifacial;
	}

	/**
	 * Set the bifacial mode.
	 *
	 * @param bifacial
	 *        {@code true} to model bifacial modules, in which case the POA
	 *        irradiance includes the rear-side irradiance
	 */
	public final void setBifacial(boolean bifacial) {
		this.bifacial = bifacial;
	}

	/**
	 * Get the bifaciality factor.
	 *
	 * @return the ratio of rear to front module efficiency, from {@code 0} to
	 *         {@code 1}, or {@code null} for the command default
	 */
	public final @Nullable BigDecimal getBifaciality() {
		return bifaciality;
	}

	/**
	 * Set the bifaciality factor.
	 *
	 * @param bifaciality
	 *        the ratio of rear to front module efficiency, from {@code 0} to
	 *        {@code 1}, to set, or {@code null} for the command default
	 */
	public final void setBifaciality(@Nullable BigDecimal bifaciality) {
		this.bifaciality = bifaciality;
	}

	/**
	 * Get the ground albedo.
	 *
	 * @return the fraction of irradiance reflected by the ground, from
	 *         {@code 0} to {@code 1}, or {@code null} for the command default
	 */
	public final @Nullable BigDecimal getAlbedo() {
		return albedo;
	}

	/**
	 * Set the ground albedo.
	 *
	 * @param albedo
	 *        the fraction of irradiance reflected by the ground, from {@code 0}
	 *        to {@code 1}, to set, or {@code null} for the command default
	 */
	public final void setAlbedo(@Nullable BigDecimal albedo) {
		this.albedo = albedo;
	}

	/**
	 * Get the PV row height.
	 *
	 * @return the height of the PV row center above the ground, in the same
	 *         units as the row pitch, or {@code null} for the command default
	 */
	public final @Nullable BigDecimal getRowHeight() {
		return rowHeight;
	}

	/**
	 * Set the PV row height.
	 *
	 * @param rowHeight
	 *        the height of the PV row center above the ground, in the same
	 *        units as the row pitch, to set, or {@code null} for the command
	 *        default
	 */
	public final void setRowHeight(@Nullable BigDecimal rowHeight) {
		this.rowHeight = rowHeight;
	}

	/**
	 * Get the PV row pitch.
	 *
	 * @return the distance between adjacent PV rows, in the same units as the
	 *         row height, or {@code null} for the command default
	 */
	public final @Nullable BigDecimal getRowPitch() {
		return rowPitch;
	}

	/**
	 * Set the PV row pitch.
	 *
	 * @param rowPitch
	 *        the distance between adjacent PV rows, in the same units as the
	 *        row height, to set, or {@code null} for the command default
	 */
	public final void setRowPitch(@Nullable BigDecimal rowPitch) {
		this.rowPitch = rowPitch;
	}

	/**
	 * Get the rear-side shade loss factor.
	 *
	 * @return the fractional rear-side irradiance loss from shading, from
	 *         {@code -1} to {@code 0}, or {@code null} for the command default
	 */
	public final @Nullable BigDecimal getShadeFactor() {
		return shadeFactor;
	}

	/**
	 * Set the rear-side shade loss factor.
	 *
	 * @param shadeFactor
	 *        the fractional rear-side irradiance loss from shading, from
	 *        {@code -1} to {@code 0}, to set, or {@code null} for the command
	 *        default
	 */
	public final void setShadeFactor(@Nullable BigDecimal shadeFactor) {
		this.shadeFactor = shadeFactor;
	}

	/**
	 * Get the rear-side transmission loss factor.
	 *
	 * @return the fractional rear-side irradiance loss from transmission
	 *         through the module, from {@code -1} to {@code 0}, or {@code null}
	 *         for the command default
	 */
	public final @Nullable BigDecimal getTransmissionFactor() {
		return transmissionFactor;
	}

	/**
	 * Set the rear-side transmission loss factor.
	 *
	 * @param transmissionFactor
	 *        the fractional rear-side irradiance loss from transmission through
	 *        the module, from {@code -1} to {@code 0}, to set, or {@code null}
	 *        for the command default
	 */
	public final void setTransmissionFactor(@Nullable BigDecimal transmissionFactor) {
		this.transmissionFactor = transmissionFactor;
	}

}
