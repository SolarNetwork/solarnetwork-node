/* ==================================================================
 * InverterEfficiencyCurve.java - 14/12/2026 1:06:17 pm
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

import static java.util.stream.Collectors.joining;
import static net.solarnetwork.util.ObjectUtils.requireNonNullArgument;
import static net.solarnetwork.util.StringUtils.commaDelimitedStringToList;
import static net.solarnetwork.util.StringUtils.commaDelimitedStringToMap;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import org.jspecify.annotations.Nullable;
import net.solarnetwork.util.StringUtils;

/**
 * An inverter efficiency curve: the efficiency of an inverter at a set of
 * loads, at its nominal DC voltage, as a datasheet gives it.
 *
 * <p>
 * The expected power calculation fits pvlib's Sandia inverter model to the
 * curve. A curve has at least {@link #MIN_POINTS} points, with no load more
 * than once.
 * </p>
 *
 * <p>
 * The text form of a curve is the "map list" form of
 * {@link StringUtils#commaDelimitedStringToMap(String)}, with a
 * {@code load=efficiency} pair for each point, in percent, like
 * {@literal 10=96.2, 20=97.6, 30=97.9, 50=98.1, 75=98.0, 100=97.8}.
 * </p>
 *
 * @param points
 *        the curve points, in increasing load order
 * @author matt
 * @version 1.0
 * @since 2.5
 */
public record InverterEfficiencyCurve(List<Point> points) {

	/** The fewest points a curve can have. */
	public static final int MIN_POINTS = 3;

	/**
	 * The lowest efficiency a point can have, in percent.
	 *
	 * <p>
	 * No inverter is below this at the loads datasheets give, and it rejects
	 * fractions given for percentages.
	 * </p>
	 */
	public static final BigDecimal MIN_EFFICIENCY = new BigDecimal(50);

	private static final BigDecimal ONE_HUNDRED = new BigDecimal(100);

	/**
	 * A point of an inverter efficiency curve.
	 *
	 * @param loadPercent
	 *        the load, as a percentage of the inverter's AC rating, above
	 *        {@code 0} and up to {@code 100}
	 * @param efficiencyPercent
	 *        the efficiency at the load, as a percentage, from
	 *        {@link InverterEfficiencyCurve#MIN_EFFICIENCY} and below
	 *        {@code 100}
	 */
	public record Point(BigDecimal loadPercent, BigDecimal efficiencyPercent) {

		/**
		 * Constructor.
		 *
		 * @throws IllegalArgumentException
		 *         if either argument is {@code null} or out of range
		 */
		public Point {
			requireNonNullArgument(loadPercent, "loadPercent");
			requireNonNullArgument(efficiencyPercent, "efficiencyPercent");
			if ( loadPercent.signum() <= 0 || loadPercent.compareTo(ONE_HUNDRED) > 0 ) {
				throw new IllegalArgumentException(String.format(
						"Inverter efficiency curve point [%s=%s] load must be above 0 and at most 100.",
						loadPercent.toPlainString(), efficiencyPercent.toPlainString()));
			}
			if ( efficiencyPercent.compareTo(MIN_EFFICIENCY) < 0
					|| efficiencyPercent.compareTo(ONE_HUNDRED) >= 0 ) {
				throw new IllegalArgumentException(String.format(
						"Inverter efficiency curve point [%s=%s] efficiency must be at least %s and below 100.",
						loadPercent.toPlainString(), efficiencyPercent.toPlainString(), MIN_EFFICIENCY));
			}
		}

		/**
		 * Get the text form of the point.
		 *
		 * @return the point, as a {@code load=efficiency} pair
		 */
		@Override
		public String toString() {
			return loadPercent.toPlainString() + "=" + efficiencyPercent.toPlainString();
		}

	}

	/**
	 * Constructor.
	 *
	 * @param points
	 *        the curve points, in any order; they are sorted by load
	 * @throws IllegalArgumentException
	 *         if {@code points} is {@code null} or has a {@code null} point,
	 *         has fewer than {@link #MIN_POINTS} points, or has a load more
	 *         than once
	 */
	public InverterEfficiencyCurve {
		requireNonNullArgument(points, "points");
		if ( points.size() < MIN_POINTS ) {
			throw new IllegalArgumentException(String.format(
					"Inverter efficiency curve needs at least %d load=efficiency points, not %d.",
					MIN_POINTS, points.size()));
		}
		final List<Point> sorted = new ArrayList<>(points.size());
		for ( Point p : points ) {
			sorted.add(requireNonNullArgument(p, "point"));
		}
		sorted.sort(Comparator.comparing(Point::loadPercent));
		for ( int i = 1; i < sorted.size(); i++ ) {
			final BigDecimal load = sorted.get(i).loadPercent();
			if ( load.compareTo(sorted.get(i - 1).loadPercent()) == 0 ) {
				throw new IllegalArgumentException(
						String.format("Inverter efficiency curve load [%s] is given more than once.",
								load.toPlainString()));
			}
		}
		points = List.copyOf(sorted);
	}

	/**
	 * Parse a curve from its text form.
	 *
	 * @param value
	 *        the text, as {@code load=efficiency} pairs in the form of
	 *        {@link StringUtils#commaDelimitedStringToMap(String)}
	 * @return the curve
	 * @throws IllegalArgumentException
	 *         if {@code value} is not a valid curve
	 */
	public static InverterEfficiencyCurve parse(String value) {
		final Map<String, String> pairs = commaDelimitedStringToMap(value);
		final List<Point> points = new ArrayList<>(pairs != null ? pairs.size() : 0);
		if ( pairs != null ) {
			for ( Entry<String, String> pair : pairs.entrySet() ) {
				points.add(point(pair.getKey(), pair.getValue()));
			}
		}

		// the map leaves out any item that is not a pair, and all but the last
		// of a load given more than once, so it must have every item
		final List<String> items = commaDelimitedStringToList(value);
		if ( items != null ) {
			int count = 0;
			for ( String item : items ) {
				if ( item.isEmpty() ) {
					continue;
				}
				if ( item.indexOf('=') < 0 ) {
					throw new IllegalArgumentException(String.format(
							"Inverter efficiency curve item [%s] is not a load=efficiency pair.", item));
				}
				count++;
			}
			if ( count > points.size() ) {
				throw new IllegalArgumentException(
						"Inverter efficiency curve has a load given more than once.");
			}
		}
		return new InverterEfficiencyCurve(points);
	}

	/**
	 * Get a curve from a value.
	 *
	 * @param value
	 *        the value: a curve, a map of loads to efficiencies, such as a JSON
	 *        object in metadata, or the text form of a curve, as
	 *        {@link #parse(String)} takes it
	 * @return the curve
	 * @throws IllegalArgumentException
	 *         if {@code value} is {@code null} or not a valid curve
	 */
	public static InverterEfficiencyCurve from(Object value) {
		if ( value instanceof InverterEfficiencyCurve curve ) {
			return curve;
		}
		if ( value instanceof Map<?, ?> map ) {
			final List<Point> points = new ArrayList<>(map.size());
			for ( Entry<?, ?> pair : map.entrySet() ) {
				points.add(point(pair.getKey(), pair.getValue()));
			}
			return new InverterEfficiencyCurve(points);
		}
		return parse(requireNonNullArgument(value, "value").toString());
	}

	private static Point point(@Nullable Object load, @Nullable Object efficiency) {
		return new Point(decimalValue("load", load), decimalValue("efficiency", efficiency));
	}

	private static BigDecimal decimalValue(String name, @Nullable Object value) {
		if ( value instanceof BigDecimal d ) {
			return d;
		}
		if ( value != null ) {
			try {
				return new BigDecimal(value.toString().trim());
			} catch ( NumberFormatException e ) {
				// not a number
			}
		}
		throw new IllegalArgumentException(
				String.format("Inverter efficiency curve %s [%s] is not a number.", name, value));
	}

	/**
	 * Get the text form of the curve.
	 *
	 * @return the curve, as {@code load=efficiency} pairs in increasing load
	 *         order, like {@literal 10=96.2,20=97.6,100=97.8}
	 */
	@Override
	public String toString() {
		return points.stream().map(Point::toString).collect(joining(","));
	}

}
