/* ==================================================================
 * CommandOptions.java - 16/11/2024 6:22:01 pm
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

import org.jspecify.annotations.Nullable;

/**
 * Enumeration of command options with associated metadata keys.
 *
 * <p>
 * The expected power calculation accepts all of these options, and the GHI to
 * POA irradiance calculation all but those added in version 1.4.
 * </p>
 *
 * @author matt
 * @author elijah
 * @version 1.4
 */
public enum CommandOptions {

	/** A decimal latitude value. */
	Latitude("--latitude", "lat"),

	/** a decimal longitude value. */
	Lonitude("--longitude", "lon"),

	/** A decimal altitude value, in meters above sea level. */
	Altitude("--altitude", "alt"),

	/** A time zone identifier, for example {@literal Pacific/Auckland}. */
	TimeZone("--zone", "zone"),

	/** A PV tilt angle value, in degrees from horizontal. */
	Tilt("--array-tilt", "pvArrayTilt"),

	/** A PV array angle value, in degrees clockwise from north. */
	Azimuth("--array-azimuth", "pvArrayAzimuth"),

	/**
	 * A minimum value of {@code cos(zenith)} to allow when calculating global
	 * clearness index.
	 */
	MinCosZenith("--min-cos-zenith", "minCosZenith"),

	/** A maximum zenith value to allow in DNI calculation. */
	MaxZenith("--max-zenith", "maxZenith"),

	/** The timestamp. */
	Date("--date", null),

	/** The GHI irradiance value. */
	Ghi("--irradiance", null),

	/**
	 * The transposition model to use; see {@link TranspositionModel} for
	 * supported values.
	 */
	TranspositionModel("--transpose", "transpositionModel"),

	/**
	 * A single-axis tracker mode flag, as {@code true} or {@code false}.
	 *
	 * @since 1.2
	 */
	Tracking("--tracking", "tracking"),

	/**
	 * A tracker axis tilt angle value, in degrees from horizontal.
	 *
	 * @since 1.2
	 */
	AxisTilt("--axis-tilt", "pvAxisTilt"),

	/**
	 * A tracker axis angle value, in degrees clockwise from north.
	 *
	 * @since 1.2
	 */
	AxisAzimuth("--axis-azimuth", "pvAxisAzimuth"),

	/**
	 * A maximum tracker rotation angle value, in degrees from horizontal.
	 *
	 * @since 1.2
	 */
	MaxAngle("--max-angle", "maxAngle"),

	/**
	 * A tracker backtracking flag, as {@code true} or {@code false}.
	 *
	 * @since 1.2
	 */
	Backtrack("--backtrack", "backtrack"),

	/**
	 * A ground coverage ratio value, used for backtracking and bifacial mode.
	 *
	 * @since 1.2
	 */
	Gcr("--gcr", "gcr"),

	/**
	 * A bifacial mode flag, as {@code true} or {@code false}.
	 *
	 * @since 1.3
	 */
	Bifacial("--bifacial", "bifacial"),

	/**
	 * A bifaciality factor value, as the ratio of rear to front module
	 * efficiency, from {@code 0} to {@code 1}.
	 *
	 * @since 1.3
	 */
	Bifaciality("--bifaciality", "bifaciality"),

	/**
	 * A ground albedo value, as the fraction of irradiance reflected by the
	 * ground, from {@code 0} to {@code 1}.
	 *
	 * @since 1.3
	 */
	Albedo("--albedo", "albedo"),

	/**
	 * A PV row center height value above the ground, in the same units as
	 * {@link #RowPitch}.
	 *
	 * @since 1.3
	 */
	RowHeight("--height", "pvRowHeight"),

	/**
	 * A PV row pitch value, as the distance between adjacent rows in the same
	 * units as {@link #RowHeight}.
	 *
	 * @since 1.3
	 */
	RowPitch("--pitch", "pvRowPitch"),

	/**
	 * A rear-side shade loss factor value, from {@code -1} to {@code 0}.
	 *
	 * @since 1.3
	 */
	ShadeFactor("--shade-factor", "shadeFactor"),

	/**
	 * A rear-side transmission loss factor value, from {@code -1} to {@code 0}.
	 *
	 * @since 1.3
	 */
	TransmissionFactor("--transmission-factor", "transmissionFactor"),

	/**
	 * The POA irradiance value.
	 *
	 * @since 1.4
	 */
	Poa("--poa", null),

	/**
	 * The rear POA irradiance value of a bifacial array.
	 *
	 * @since 1.4
	 */
	PoaBack("--poa-back", null),

	/**
	 * An air temperature value, in degrees Celsius.
	 *
	 * @since 1.4
	 */
	TempAir("--temp-air", null),

	/**
	 * A wind speed value, in meters per second.
	 *
	 * @since 1.4
	 */
	WindSpeed("--wind-speed", null),

	/**
	 * A module back-surface temperature value, in degrees Celsius.
	 *
	 * @since 1.4
	 */
	TempModule("--temp-module", null),

	/**
	 * A POA irradiance sensor tilt angle value, in degrees from horizontal,
	 * from {@code -90} to {@code 90}, for a sensor that is not in the array
	 * plane.
	 *
	 * @since 1.4
	 */
	PoaSensorTilt("--poa-sensor-tilt", "poaSensorTilt"),

	/**
	 * A POA irradiance sensor angle value, in degrees clockwise from north, for
	 * a sensor that is not in the array plane.
	 *
	 * @since 1.4
	 */
	PoaSensorAzimuth("--poa-sensor-azimuth", "poaSensorAzimuth"),

	/**
	 * A PV array DC nameplate rating value, in watts.
	 *
	 * @since 1.4
	 */
	Pdc0("--pdc0", "pdc0"),

	/**
	 * A power temperature coefficient value, as a fraction per degree Celsius,
	 * from {@code -0.02} to {@code 0}.
	 *
	 * @since 1.4
	 */
	GammaPdc("--gamma-pdc", "gammaPdc"),

	/**
	 * The racking type, for the cell temperature model; see {@link Racking} for
	 * supported values.
	 *
	 * @since 1.4
	 */
	Racking("--racking", "racking"),

	/**
	 * A PV array install date value, as {@code YYYY-MM-DD}.
	 *
	 * @since 1.4
	 */
	InstallDate("--install-date", "installDate"),

	/**
	 * An annual DC rating degradation value, as a fraction from {@code 0} to
	 * {@code 0.1}.
	 *
	 * @since 1.4
	 */
	DegradationRate("--degradation-rate", "degradationRate"),

	/**
	 * A total DC loss value, in percent, from {@code 0} to {@code 100}.
	 *
	 * @since 1.4
	 */
	LossPercent("--loss-percent", "lossPercent"),

	/**
	 * A low-light loss value: how much lower the module efficiency is at 200
	 * W/m<sup>2</sup> than at 1000 W/m<sup>2</sup>, in percent, from {@code 0}
	 * to {@code 20}.
	 *
	 * @since 1.4
	 */
	LossLowLightPercent("--loss-low-light-percent", "lossLowLightPercent"),

	/**
	 * A DC wiring loss value at the DC rating, in percent, from {@code 0} to
	 * {@code 20}.
	 *
	 * @since 1.4
	 */
	LossWiringPercent("--loss-wiring-percent", "lossWiringPercent"),

	/**
	 * An inverter AC rating value, in watts.
	 *
	 * @since 1.4
	 */
	AcRating("--ac-rating", "acRating"),

	/**
	 * A nominal inverter efficiency value, from {@code 0} (exclusive) to
	 * {@code 1}.
	 *
	 * @since 1.4
	 */
	InverterEfficiency("--inverter-efficiency", "inverterEfficiency"),

	/**
	 * An inverter efficiency curve value, in the text form of
	 * {@link InverterEfficiencyCurve}, used in place of
	 * {@link #InverterEfficiency}.
	 *
	 * @since 1.4
	 */
	InverterEfficiencyCurve("--inverter-efficiency-curve", "inverterEfficiencyCurve"),

	;

	private final String option;
	private final @Nullable String metadataKey;

	private CommandOptions(String option, @Nullable String metadataKey) {
		this.option = option;
		this.metadataKey = metadataKey;
	}

	/**
	 * Get the command option.
	 *
	 * @return the command option
	 */
	public final String getOption() {
		return option;
	}

	/**
	 * Get the meadata key.
	 *
	 * @return the metadata key, or {@code null} if not supported
	 */
	public final @Nullable String getMetadataKey() {
		return metadataKey;
	}

}
